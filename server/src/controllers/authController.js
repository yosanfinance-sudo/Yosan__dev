const googleAuthService = require('../services/googleAuthService');
const driveBackupService = require('../services/driveBackupService');
const userRepository = require('../repositories/userRepository');
const driveRepository = require('../repositories/driveRepository');
const otpService = require('../services/otpService');
const authEmailService = require('../services/authEmailService');
const jwt = require('jsonwebtoken');
const config = require('../config');
const db = require('../db');
const { hashToken } = require('../security');

class AuthController {
  async sendOtp(req, res) {
    try {
      const { email, purpose } = req.body || {};
      if (!email || typeof email !== 'string') {
        return res.status(400).json({ error: 'MISSING_EMAIL', message: 'Email address is required' });
      }
      const cleanPurpose = purpose || 'LOGIN';
      if (!['LOGIN', 'REGISTER'].includes(cleanPurpose)) {
        return res.status(400).json({ error: 'INVALID_PURPOSE', message: 'Unsupported verification purpose' });
      }
      const result = await otpService.generateAndSendOtp(email, cleanPurpose);
      return res.status(200).json(result);
    } catch (err) {
      if (err.message.startsWith('COOLDOWN_ACTIVE') || err.message.startsWith('HOURLY_LIMIT')) {
        return res.status(429).json({ error: err.message.split(':')[0], message: err.message.split(': ').slice(1).join(': ') });
      }
      const isExpected = err.message.startsWith('INVALID_EMAIL');
      if (err.message.startsWith('OTP_DELIVERY_FAILED')) {
        return res.status(503).json({ error: 'OTP_DELIVERY_FAILED', message: 'The verification email could not be sent. Please try again later.' });
      }
      const status = isExpected ? 400 : 500;
      return res.status(status).json({
        error: isExpected ? err.message.split(':')[0] : 'SEND_OTP_FAILED',
        message: isExpected ? err.message : 'Something went wrong. Please try again.'
      });
    }
  }

  async verifyOtp(req, res) {
    try {
      const { email, otp, purpose, name } = req.body || {};
      if (!email || !otp || typeof email !== 'string' || typeof otp !== 'string') {
        return res.status(400).json({ error: 'MISSING_CREDENTIALS', message: 'Both email and otp are required' });
      }

      const cleanPurpose = purpose || 'LOGIN';
      if (!['LOGIN', 'REGISTER'].includes(cleanPurpose)) {
        return res.status(400).json({ error: 'INVALID_PURPOSE', message: 'Unsupported verification purpose' });
      }
      otpService.verifyOtp(email, otp, cleanPurpose);

      const now = Date.now();
      let user = userRepository.getUserByEmail(email);
      let isNewUser = false;

      if (user) {
        userRepository.updateLastLogin(user.id, now);
        user = userRepository.getUserById(user.id);
      } else {
        isNewUser = true;
        const result = userRepository.createUserWithEmail(email, typeof name === 'string' ? name.trim().slice(0, 100) : '', now);
        const userId = result.lastInsertRowid;
        user = userRepository.getUserById(userId);

        userRepository.createUserProfile(userId, now);
        googleAuthService.seedDefaultCategories(userId, now);
      }

      const tokens = googleAuthService.issueSession(user);

      const profile = userRepository.getUserProfile(user.id);
      const driveConn = driveRepository.getDriveConnection(user.id);

      return res.status(200).json({
        isNewUser,
        user: {
          id: user.id,
          googleSub: user.google_sub,
          email: user.email,
          name: user.name,
          profilePictureUrl: user.profile_picture_url,
          emailVerified: Boolean(user.email_verified),
          lastLoginAt: user.last_login_at,
          currencySymbol: profile?.currency_symbol || '₹',
          timezone: profile?.timezone || 'Asia/Kolkata',
          theme: profile?.theme || 'SYSTEM',
          isDriveConnected: Boolean(driveConn),
          lastBackupAt: driveConn?.last_backup_at || null
        },
        accessToken: tokens.accessToken,
        refreshToken: tokens.refreshToken,
        expiresIn: tokens.expiresIn
      });
    } catch (err) {
      const isExpected = err.message.startsWith('INVALID_OTP') ||
                         err.message.startsWith('OTP_EXPIRED') ||
                         err.message.startsWith('OTP_NOT_FOUND') ||
                         err.message.startsWith('MAX_ATTEMPTS');
      const status = isExpected ? 400 : 500;
      return res.status(status).json({
        error: isExpected ? err.message.split(':')[0] : 'VERIFY_OTP_FAILED',
        message: isExpected ? err.message : 'Something went wrong. Please try again.'
      });
    }
  }

  async requestEmailChange(req, res) {
    try {
      const { newEmail } = req.body || {};
      if (!newEmail || typeof newEmail !== 'string') {
        return res.status(400).json({ error: 'MISSING_NEW_EMAIL', message: 'newEmail parameter is required' });
      }

      const cleanNewEmail = newEmail.trim().toLowerCase();
      const currentUserId = req.user ? req.user.id : null;
      const currentUser = currentUserId ? userRepository.getUserById(currentUserId) : null;

      if (currentUser && currentUser.email && currentUser.email.toLowerCase() === cleanNewEmail) {
        return res.status(400).json({ error: 'SAME_EMAIL', message: 'New email cannot be identical to current email' });
      }

      // Whether the address is taken is only revealed after its inbox proved ownership (verify step)
      const result = await otpService.generateAndSendOtp(cleanNewEmail, 'CHANGE_EMAIL', currentUserId);
      return res.status(200).json(result);
    } catch (err) {
      if (err.message.startsWith('COOLDOWN_ACTIVE') || err.message.startsWith('HOURLY_LIMIT')) {
        return res.status(429).json({ error: err.message.split(':')[0], message: err.message.split(': ').slice(1).join(': ') });
      }
      const isExpected = err.message.startsWith('INVALID_EMAIL');
      if (err.message.startsWith('OTP_DELIVERY_FAILED')) {
        return res.status(503).json({ error: 'OTP_DELIVERY_FAILED', message: 'The verification email could not be sent. Please try again later.' });
      }
      const status = isExpected ? 400 : 500;
      return res.status(status).json({
        error: isExpected ? err.message.split(':')[0] : 'REQUEST_EMAIL_CHANGE_FAILED',
        message: isExpected ? err.message : 'Something went wrong. Please try again.'
      });
    }
  }

  async verifyEmailChange(req, res) {
    try {
      const { newEmail, otp } = req.body || {};
      if (!newEmail || !otp || typeof newEmail !== 'string' || typeof otp !== 'string') {
        return res.status(400).json({ error: 'MISSING_CREDENTIALS', message: 'Both newEmail and otp are required' });
      }

      const cleanNewEmail = newEmail.trim().toLowerCase();
      const currentUserId = req.user ? req.user.id : null;

      // Verify OTP strictly for CHANGE_EMAIL purpose
      otpService.verifyOtp(cleanNewEmail, otp, 'CHANGE_EMAIL', currentUserId);

      const existing = userRepository.getUserByEmail(cleanNewEmail);
      if (existing && currentUserId && existing.id !== currentUserId) {
        return res.status(409).json({ error: 'EMAIL_ALREADY_IN_USE', message: 'This email is already associated with another account' });
      }

      const now = Date.now();
      let updatedUser;
      if (currentUserId) {
        userRepository.updateUserEmail(currentUserId, cleanNewEmail, now);
        updatedUser = userRepository.getUserById(currentUserId);
      } else {
        let user = userRepository.getUserByEmail(cleanNewEmail);
        if (!user) {
          const result = userRepository.createUserWithEmail(cleanNewEmail, '', now);
          user = userRepository.getUserById(result.lastInsertRowid);
          userRepository.createUserProfile(user.id, now);
        }
        updatedUser = user;
      }

      const tokens = googleAuthService.issueSession(updatedUser);
      return res.status(200).json({
        success: true,
        message: 'Email successfully verified and updated',
        email: updatedUser.email,
        accessToken: tokens.accessToken,
        refreshToken: tokens.refreshToken
      });
    } catch (err) {
      const isExpected = err.message.startsWith('INVALID_OTP') ||
                         err.message.startsWith('OTP_EXPIRED') ||
                         err.message.startsWith('OTP_NOT_FOUND') ||
                         err.message.startsWith('MAX_ATTEMPTS') ||
                         err.message.startsWith('UNAUTHORIZED');
      const status = isExpected ? 400 : 500;
      return res.status(status).json({
        error: isExpected ? err.message.split(':')[0] : 'VERIFY_EMAIL_CHANGE_FAILED',
        message: isExpected ? err.message : 'Something went wrong. Please try again.'
      });
    }
  }

  async loginGoogle(req, res) {
    try {
      const { idToken, nonce, reason } = req.body || {};
      if (!idToken || typeof idToken !== 'string') {
        return res.status(400).json({ error: 'MISSING_ID_TOKEN', message: 'idToken parameter is required' });
      }
      if (nonce !== undefined && (typeof nonce !== 'string' || nonce.length > 256)) {
        return res.status(400).json({ error: 'INVALID_NONCE', message: 'nonce must be a string' });
      }

      const authResult = await googleAuthService.handleGoogleAuth(idToken, { nonce });

      // Fire-and-forget: a mail problem must never delay or fail the sign-in
      authEmailService.notifyGoogleSignIn({
        user: authResult.user,
        isNewUser: authResult.isNewUser,
        dedupeKey: hashToken(idToken),
        device: req.body.device,
        // Only a known value changes which email is sent; anything else is a normal sign-in
        reason: reason === 'account_upgrade' ? 'account_upgrade' : undefined
      });

      return res.status(200).json(authResult);
    } catch (err) {
      if (err.message === 'INVALID_GOOGLE_TOKEN' || err.message === 'INVALID_GOOGLE_PAYLOAD') {
        return res.status(401).json({ error: 'INVALID_GOOGLE_TOKEN', message: 'Google could not verify this sign-in. Please try again.' });
      }
      if (err.message === 'GOOGLE_EMAIL_NOT_VERIFIED') {
        return res.status(401).json({ error: 'GOOGLE_EMAIL_NOT_VERIFIED', message: 'This Google account has no verified email address.' });
      }
      if (err.message === 'EMAIL_LINKED_TO_ANOTHER_ACCOUNT') {
        return res.status(409).json({ error: err.message, message: 'This email is already associated with another account' });
      }
      if (err.message === 'GOOGLE_NOT_CONFIGURED') {
        console.error('[AUTH] Google sign-in rejected: no Google client IDs configured');
        return res.status(503).json({ error: 'GOOGLE_NOT_CONFIGURED', message: 'Google sign-in is not available right now.' });
      }
      console.error('[AUTH] Google sign-in failed:', err && err.name ? err.name : 'Error');
      return res.status(500).json({ error: 'AUTH_FAILED', message: 'Internal server error during authentication' });
    }
  }

  async refreshToken(req, res) {
    const { refreshToken } = req.body || {};
    if (!refreshToken || typeof refreshToken !== 'string') {
      return res.status(400).json({ error: 'MISSING_REFRESH_TOKEN', message: 'refreshToken parameter is required' });
    }

    try {
      let decoded;
      try {
        decoded = jwt.verify(refreshToken, config.JWT_REFRESH_SECRET, { algorithms: ['HS256'] });
      } catch (_) {
        return res.status(401).json({ error: 'INVALID_REFRESH_TOKEN', message: 'Refresh token is expired or revoked' });
      }
      // Older refresh tokens carry no type; an access token is never accepted here
      if (!decoded || !decoded.userId || (decoded.typ && decoded.typ !== 'refresh')) {
        return res.status(401).json({ error: 'INVALID_REFRESH_TOKEN', message: 'Refresh token is expired or revoked' });
      }

      const stored = userRepository.findRefreshToken(refreshToken);
      if (!stored || stored.user_id !== decoded.userId) {
        return res.status(401).json({ error: 'INVALID_REFRESH_TOKEN', message: 'Refresh token is expired or revoked' });
      }
      if (stored.revoked) {
        // A rotated token came back: someone holds a copy. End every session of this rotation family.
        if (stored.family_id) {
          userRepository.revokeRefreshTokenFamily(stored.family_id);
        } else {
          userRepository.revokeAllRefreshTokensForUser(stored.user_id);
        }
        console.warn('[AUTH] Refresh token reuse detected; session family revoked');
        return res.status(401).json({ error: 'REFRESH_TOKEN_REUSED', message: 'This session has ended. Please sign in again.' });
      }
      if (stored.expires_at < Date.now()) {
        return res.status(401).json({ error: 'INVALID_REFRESH_TOKEN', message: 'Refresh token is expired or revoked' });
      }

      const user = userRepository.getActiveUserById(decoded.userId);
      if (!user) {
        return res.status(401).json({ error: 'USER_NOT_FOUND', message: 'Associated user account not found or inactive' });
      }

      // Rotate atomically: only the request that revokes the old token gets a new one
      const familyId = stored.family_id || decoded.fam;
      const rotated = db.transaction(() => {
        if (!userRepository.revokeRefreshToken(refreshToken)) return null;
        return googleAuthService.issueSession(user, familyId);
      })();
      if (!rotated) {
        userRepository.revokeRefreshTokenFamily(familyId);
        return res.status(401).json({ error: 'REFRESH_TOKEN_REUSED', message: 'This session has ended. Please sign in again.' });
      }

      return res.status(200).json({
        accessToken: rotated.accessToken,
        refreshToken: rotated.refreshToken,
        expiresIn: rotated.expiresIn
      });
    } catch (err) {
      return res.status(401).json({ error: 'INVALID_REFRESH_TOKEN', message: 'Refresh token verification failed' });
    }
  }

  async logout(req, res) {
    const { refreshToken } = req.body || {};
    if (refreshToken && typeof refreshToken === 'string') {
      // Signing out ends this device's whole rotation family, not just the latest token
      const stored = userRepository.findRefreshToken(refreshToken);
      if (stored && stored.family_id) {
        userRepository.revokeRefreshTokenFamily(stored.family_id);
      } else if (stored) {
        userRepository.revokeRefreshToken(refreshToken);
      }
    }
    return res.status(200).json({ success: true, message: 'Successfully logged out' });
  }

  async getMe(req, res) {
    try {
      const user = userRepository.getUserById(req.user.id);
      const profile = userRepository.getUserProfile(req.user.id);
      const driveConn = driveRepository.getDriveConnection(req.user.id);

      return res.status(200).json({
        user: {
          id: user.id,
          googleSub: user.google_sub,
          email: user.email,
          name: user.name,
          profilePictureUrl: user.profile_picture_url,
          emailVerified: Boolean(user.email_verified),
          createdAt: user.created_at,
          lastLoginAt: user.last_login_at,
          currencySymbol: profile?.currency_symbol || '₹',
          timezone: profile?.timezone || 'Asia/Kolkata',
          theme: profile?.theme || 'SYSTEM',
          isDriveConnected: Boolean(driveConn),
          lastBackupAt: driveConn?.last_backup_at || null
        }
      });
    } catch (err) {
      return res.status(500).json({ error: 'GET_ME_FAILED', message: 'Something went wrong. Please try again.' });
    }
  }

  async deleteAccount(req, res) {
    const userId = req.user.id;
    try {
      await driveBackupService.disconnectDrive(userId);
      userRepository.deleteRefreshTokensByUserId(userId);
      userRepository.deleteUser(userId);
      return res.status(200).json({ success: true, message: 'Account deleted successfully' });
    } catch (err) {
      return res.status(500).json({ error: 'DELETE_ACCOUNT_FAILED', message: 'Something went wrong. Please try again.' });
    }
  }
}

module.exports = new AuthController();
