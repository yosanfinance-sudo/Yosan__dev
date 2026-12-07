const crypto = require('crypto');
const db = require('../db');
const { hashToken } = require('../security');

const normalizeEmail = (email) => (email || '').trim().toLowerCase();

class UserRepository {
  getUserByGoogleSub(sub) {
    return db.prepare('SELECT * FROM users WHERE google_sub = ?').get(sub);
  }

  getUserByEmail(email) {
    return db.prepare('SELECT * FROM users WHERE lower(email) = ? ORDER BY id').get(normalizeEmail(email));
  }

  getUsersByEmail(email) {
    return db.prepare('SELECT * FROM users WHERE lower(email) = ? ORDER BY id').all(normalizeEmail(email));
  }

  linkGoogleIdentity(userId, googleSub, picture, now) {
    return db.prepare(`
      UPDATE users
      SET google_sub = ?, email_verified = 1, updated_at = ?,
          profile_picture_url = CASE WHEN COALESCE(profile_picture_url, '') = '' THEN ? ELSE profile_picture_url END
      WHERE id = ? AND substr(google_sub, 1, 6) = 'email_'
    `).run(googleSub, now, picture || '', userId);
  }

  getUserById(id) {
    return db.prepare('SELECT * FROM users WHERE id = ?').get(id);
  }

  updateUserEmail(userId, newEmail, now) {
    return db.prepare('UPDATE users SET email = ?, email_verified = 1, updated_at = ? WHERE id = ?').run(normalizeEmail(newEmail), now, userId);
  }

  getActiveUserById(id) {
    return db.prepare('SELECT * FROM users WHERE id = ? AND is_active = 1').get(id);
  }

  createUser(googleSub, email, name, picture, emailVerified, now) {
    return db.prepare(`
      INSERT INTO users (google_sub, email, name, profile_picture_url, email_verified, created_at, updated_at, last_login_at, is_active)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)
    `).run(googleSub, normalizeEmail(email), name, picture, emailVerified ? 1 : 0, now, now, now);
  }

  createUserWithEmail(email, name, now) {
    const emailSub = 'email_' + crypto.randomBytes(12).toString('hex');
    return db.prepare(`
      INSERT INTO users (google_sub, email, name, profile_picture_url, email_verified, created_at, updated_at, last_login_at, is_active)
      VALUES (?, ?, ?, '', 1, ?, ?, ?, 1)
    `).run(emailSub, normalizeEmail(email), name || (email ? email.split('@')[0].replace(/[._]/g, ' ').replace(/\b\w/g, c => c.toUpperCase()) : 'User'), now, now, now);
  }

  updateLastLogin(userId, now) {
    db.prepare('UPDATE users SET last_login_at = ?, updated_at = ? WHERE id = ?').run(now, now, userId);
  }

  deleteUser(userId) {
    db.prepare('DELETE FROM users WHERE id = ?').run(userId);
  }

  getUserProfile(userId) {
    return db.prepare('SELECT * FROM user_profiles WHERE user_id = ?').get(userId);
  }

  createUserProfile(userId, now) {
    db.prepare(`
      INSERT INTO user_profiles (user_id, currency_symbol, timezone, theme, created_at, updated_at)
      VALUES (?, '₹', 'Asia/Kolkata', 'SYSTEM', ?, ?)
    `).run(userId, now, now);
  }

  // Refresh tokens are looked up and stored by SHA-256 hash only

  getRefreshToken(token) {
    return db.prepare('SELECT * FROM refresh_tokens WHERE token = ? AND revoked = 0').get(hashToken(token));
  }

  /** The stored row for a token whether or not it was revoked (reuse detection needs both). */
  findRefreshToken(token) {
    return db.prepare('SELECT * FROM refresh_tokens WHERE token = ?').get(hashToken(token));
  }

  insertRefreshToken(token, userId, expiresAt, familyId = null) {
    db.prepare(`
      INSERT INTO refresh_tokens (token, user_id, expires_at, revoked, family_id)
      VALUES (?, ?, ?, 0, ?)
      ON CONFLICT(token) DO UPDATE SET expires_at = excluded.expires_at, revoked = 0
    `).run(hashToken(token), userId, expiresAt, familyId || crypto.randomUUID());
  }

  /** Marks the token used; returns true only for the one caller that actually revoked it. */
  revokeRefreshToken(token) {
    return db.prepare('UPDATE refresh_tokens SET revoked = 1 WHERE token = ? AND revoked = 0').run(hashToken(token)).changes === 1;
  }

  revokeRefreshTokenFamily(familyId) {
    if (!familyId) return 0;
    return db.prepare('UPDATE refresh_tokens SET revoked = 1 WHERE family_id = ?').run(familyId).changes;
  }

  revokeAllRefreshTokensForUser(userId) {
    return db.prepare('UPDATE refresh_tokens SET revoked = 1 WHERE user_id = ?').run(userId).changes;
  }

  deleteRefreshTokensByUserId(userId) {
    db.prepare('DELETE FROM refresh_tokens WHERE user_id = ?').run(userId);
  }
}

module.exports = new UserRepository();
