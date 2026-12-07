const crypto = require('crypto');
const db = require('../db');
const config = require('../config');
const emailService = require('./emailService');
const { safeEqual } = require('../security');

const COOLDOWN_MS = 60 * 1000; // 60 seconds cooldown
const EXPIRES_IN_MS = 10 * 60 * 1000; // 10 minutes expiry
const MAX_ATTEMPTS = 5;
const HOURLY_CAP = 5; // codes per email address per hour, across purposes
const HOUR_MS = 60 * 60 * 1000;

// Row states in email_verifications.verified
const STATE_ACTIVE = 0;
const STATE_USED = 1;
const STATE_REPLACED = 2;
const STATE_LOCKED = 3;

/** HMAC bound to the address and purpose, so a code is useless for any other request. */
function hashOtp(otp, email, purpose) {
  return crypto.createHmac('sha256', config.OTP_SECRET).update(`${purpose}:${email}:${otp}`).digest('hex');
}

function isValidEmail(email) {
  if (!email || typeof email !== 'string') return false;
  const regex = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
  return regex.test(email.trim());
}

class OtpService {
  async generateAndSendOtp(email, purpose = 'LOGIN', userId = null) {
    const cleanEmail = (email || '').trim().toLowerCase();
    if (!isValidEmail(cleanEmail)) {
      throw new Error('INVALID_EMAIL_FORMAT: Please provide a valid email address.');
    }

    const now = Date.now();

    // Check cooldown
    const latest = db.prepare(`
      SELECT created_at FROM email_verifications
      WHERE lower(email) = ? AND purpose = ?
      ORDER BY id DESC LIMIT 1
    `).get(cleanEmail, purpose);

    if (latest && (now - latest.created_at) < COOLDOWN_MS) {
      const remainingSeconds = Math.ceil((COOLDOWN_MS - (now - latest.created_at)) / 1000);
      throw new Error(`COOLDOWN_ACTIVE: Please wait ${remainingSeconds} seconds before requesting a new code.`);
    }

    const sentThisHour = db.prepare(`
      SELECT COUNT(*) AS c FROM email_verifications WHERE lower(email) = ? AND created_at > ?
    `).get(cleanEmail, now - HOUR_MS).c;
    if (sentThisHour >= HOURLY_CAP) {
      throw new Error('HOURLY_LIMIT: Too many codes were requested for this address. Please try again later.');
    }

    // Invalidate existing active OTPs for this email and purpose
    db.prepare(`
      UPDATE email_verifications SET verified = ${STATE_REPLACED}
      WHERE lower(email) = ? AND purpose = ? AND verified = ${STATE_ACTIVE}
    `).run(cleanEmail, purpose);

    // Generate 6-digit numeric OTP
    const otp = crypto.randomInt(100000, 1000000).toString();
    const otpHash = hashOtp(otp, cleanEmail, purpose);
    const expiresAt = now + EXPIRES_IN_MS;

    const inserted = db.prepare(`
      INSERT INTO email_verifications (email, otp_hash, purpose, user_id, attempts, expires_at, verified, created_at)
      VALUES (?, ?, ?, ?, 0, ?, 0, ?)
    `).run(cleanEmail, otpHash, purpose, userId, expiresAt, now);

    // Report success only when the mail left; otherwise drop the code so the cooldown cannot lock the user out
    const isTest = config.NODE_ENV === 'test';
    let delivery = null;
    try {
      delivery = await emailService.sendOtpEmail(cleanEmail, otp, purpose);
    } catch (err) {
      console.error('[OTP_SERVICE] Email delivery failed:', err && err.message ? err.message : err);
    }
    if (!isTest && !(delivery && delivery.delivered)) {
      db.prepare('DELETE FROM email_verifications WHERE id = ?').run(inserted.lastInsertRowid);
      throw new Error('OTP_DELIVERY_FAILED');
    }

    return {
      success: true,
      message: 'If this address can receive email, a verification code is on its way.',
      cooldownSeconds: 60,
      expiresInSeconds: 600,
      ...(config.NODE_ENV === 'test' && config.ALLOW_TEST_OTP_RESPONSE ? { devOtp: otp } : {})
    };
  }

  verifyOtp(email, otp, purpose = 'LOGIN', userId = null) {
    const cleanEmail = (email || '').trim().toLowerCase();
    const cleanOtp = (otp || '').trim();

    if (!isValidEmail(cleanEmail)) {
      throw new Error('INVALID_EMAIL_FORMAT: Please provide a valid email address.');
    }

    if (!cleanOtp || cleanOtp.length !== 6 || !/^\d{6}$/.test(cleanOtp)) {
      throw new Error('INVALID_OTP_FORMAT: Verification code must be exactly 6 digits.');
    }

    const now = Date.now();

    const record = db.prepare(`
      SELECT * FROM email_verifications
      WHERE lower(email) = ? AND purpose = ? AND verified = ${STATE_ACTIVE}
      ORDER BY id DESC LIMIT 1
    `).get(cleanEmail, purpose);

    // One message for "no code", "expired" and "used up", so a caller learns nothing about the address
    if (!record) {
      throw new Error('OTP_NOT_FOUND: This code is invalid or has expired. Please request a new code.');
    }

    if (record.expires_at < now) {
      throw new Error('OTP_EXPIRED: This code is invalid or has expired. Please request a new code.');
    }

    if (record.attempts >= MAX_ATTEMPTS) {
      db.prepare(`UPDATE email_verifications SET verified = ${STATE_LOCKED} WHERE id = ?`).run(record.id);
      throw new Error('MAX_ATTEMPTS_EXCEEDED: Too many incorrect attempts. Please request a new code.');
    }

    if (userId && record.user_id && record.user_id !== userId) {
      throw new Error('UNAUTHORIZED_USER: Verification code does not match this user session.');
    }

    const inputHash = hashOtp(cleanOtp, cleanEmail, purpose);
    if (!safeEqual(inputHash, record.otp_hash)) {
      // Count the attempt atomically; the last allowed miss locks the code for good
      db.prepare(`
        UPDATE email_verifications
        SET attempts = attempts + 1,
            verified = CASE WHEN attempts + 1 >= ? THEN ${STATE_LOCKED} ELSE verified END
        WHERE id = ?
      `).run(MAX_ATTEMPTS, record.id);
      const remainingAttempts = Math.max(0, MAX_ATTEMPTS - (record.attempts + 1));
      if (remainingAttempts === 0) {
        throw new Error('MAX_ATTEMPTS_EXCEEDED: Too many incorrect attempts. Please request a new code.');
      }
      throw new Error(`INVALID_OTP: Incorrect code. ${remainingAttempts} attempts remaining.`);
    }

    // Single use: only the request that flips the row from active to used succeeds
    const consumed = db.prepare(`
      UPDATE email_verifications SET verified = ${STATE_USED} WHERE id = ? AND verified = ${STATE_ACTIVE}
    `).run(record.id);
    if (consumed.changes !== 1) {
      throw new Error('OTP_NOT_FOUND: This code is invalid or has expired. Please request a new code.');
    }

    return {
      success: true,
      email: cleanEmail,
      purpose
    };
  }
}

module.exports = new OtpService();
