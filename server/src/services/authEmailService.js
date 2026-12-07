const db = require('../db');
const emailService = require('./emailService');

// The exact warning every new-sign-in email carries
const SIGN_IN_WARNING = "If this wasn't you, please secure your Google account.";
const DEFAULT_TIMEZONE = 'Asia/Kolkata';
const MAX_FIELD = 80;

function escapeHtml(value) {
  return String(value)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

/** A short single-line string from untrusted client input, or '' */
function cleanField(value) {
  if (typeof value !== 'string') return '';
  return value.replace(/[\u0000-\u001f\u007f<>]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, MAX_FIELD);
}

function validTimezone(tz) {
  const clean = cleanField(tz);
  if (!clean) return DEFAULT_TIMEZONE;
  try {
    new Intl.DateTimeFormat('en-IN', { timeZone: clean });
    return clean;
  } catch (_) {
    return DEFAULT_TIMEZONE;
  }
}

/** Device details the app may send with a sign-in; everything is optional and sanitized. */
function normalizeDevice(device) {
  const d = device && typeof device === 'object' ? device : {};
  return {
    model: cleanField(d.model),
    os: cleanField(d.os),
    appVersion: cleanField(d.appVersion),
    timezone: validTimezone(d.timezone)
  };
}

function formatWhen(date, timezone) {
  const text = new Intl.DateTimeFormat('en-IN', {
    timeZone: timezone,
    dateStyle: 'medium',
    timeStyle: 'short'
  }).format(date);
  return `${text} (${timezone})`;
}

function layout(title, bodyHtml) {
  return `<!DOCTYPE html>
<html>
<head>
  <meta charset="utf-8">
  <style>
    body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif; background-color: #f8fafc; margin: 0; padding: 24px; }
    .container { max-width: 520px; margin: 0 auto; background: #ffffff; border-radius: 16px; padding: 32px; border: 1px solid #e2e8f0; }
    .logo { font-size: 24px; font-weight: 800; color: #10b981; margin-bottom: 20px; }
    .title { font-size: 20px; font-weight: 700; color: #0f172a; margin-bottom: 12px; }
    .desc { font-size: 15px; color: #475569; line-height: 1.5; margin-bottom: 16px; }
    .details { font-size: 14px; color: #334155; background: #f1f5f9; border-radius: 12px; padding: 16px; margin-bottom: 16px; }
    .warning { font-size: 14px; color: #b45309; font-weight: 600; border-top: 1px solid #e2e8f0; padding-top: 16px; }
  </style>
</head>
<body>
  <div class="container">
    <div class="logo">Yosan Finance</div>
    <div class="title">${escapeHtml(title)}</div>
    ${bodyHtml}
  </div>
</body>
</html>`;
}

function detailLines(lines) {
  return lines.filter(([, v]) => v).map(([k, v]) => `<div><strong>${escapeHtml(k)}:</strong> ${escapeHtml(v)}</div>`).join('\n');
}

function buildWelcomeEmail({ name, email, when }) {
  const greetingName = cleanField(name) || 'there';
  const subject = 'Welcome to Yosan';
  const text = [
    `Hi ${greetingName},`,
    '',
    'Welcome to Yosan. Your account was created with Google sign-in.',
    '',
    `Account: ${email}`,
    `Signed up: ${when}`,
    '',
    'Security tips:',
    '- Yosan never asks for your Google password, OTPs or bank PINs by email or phone.',
    '- Turn on the app lock (fingerprint or PIN) in Settings to protect your data on this phone.',
    '- Your financial data stays on your phone unless you choose a Google Drive backup.',
    '',
    SIGN_IN_WARNING
  ].join('\n');
  const html = layout('Welcome to Yosan', `
    <div class="desc">Hi ${escapeHtml(greetingName)}, welcome to Yosan. Your account was created with Google sign-in.</div>
    <div class="details">${detailLines([['Account', email], ['Signed up', when]])}</div>
    <div class="desc">
      Yosan never asks for your Google password, OTPs or bank PINs by email or phone.<br>
      Turn on the app lock (fingerprint or PIN) in Settings to protect your data on this phone.<br>
      Your financial data stays on your phone unless you choose a Google Drive backup.
    </div>
    <div class="warning">${escapeHtml(SIGN_IN_WARNING)}</div>`);
  return { subject, text, html };
}

function buildNewSignInEmail({ email, when, device }) {
  const subject = 'New sign-in to your Yosan account';
  const deviceText = [device.model, device.os].filter(Boolean).join(', ');
  const lines = [
    ['Account', email],
    ['Date and time', when],
    ['Device', deviceText],
    ['App version', device.appVersion]
  ];
  const text = [
    'Your Yosan account was just signed in to with Google.',
    '',
    ...lines.filter(([, v]) => v).map(([k, v]) => `${k}: ${v}`),
    '',
    SIGN_IN_WARNING
  ].join('\n');
  const html = layout('New sign-in to your Yosan account', `
    <div class="desc">Your Yosan account was just signed in to with Google.</div>
    <div class="details">${detailLines(lines)}</div>
    <div class="warning">${escapeHtml(SIGN_IN_WARNING)}</div>`);
  return { subject, text, html };
}

function buildAccountProtectedEmail({ email, when, device }) {
  const subject = 'Your Yosan account is now protected';
  const deviceText = [device.model, device.os].filter(Boolean).join(', ');
  const lines = [
    ['Account', email],
    ['Date and time', when],
    ['Device', deviceText],
    ['App version', device.appVersion]
  ];
  const text = [
    'Your Yosan account is now verified with Google and protected by a secure sign-in.',
    'Nothing changes in how you use the app, and the data on your phone was not touched.',
    '',
    ...lines.filter(([, v]) => v).map(([k, v]) => `${k}: ${v}`),
    '',
    SIGN_IN_WARNING
  ].join('\n');
  const html = layout('Your Yosan account is now protected', `
    <div class="desc">Your Yosan account is now verified with Google and protected by a secure sign-in.
    Nothing changes in how you use the app, and the data on your phone was not touched.</div>
    <div class="details">${detailLines(lines)}</div>
    <div class="warning">${escapeHtml(SIGN_IN_WARNING)}</div>`);
  return { subject, text, html };
}

/**
 * Records the event once. Returns false when it was already recorded (a retried request),
 * so the same email is never sent twice.
 */
function claimEvent(userId, event, dedupeKey, now = Date.now()) {
  const result = db.prepare(`
    INSERT OR IGNORE INTO auth_email_events (user_id, event, dedupe_key, created_at)
    VALUES (?, ?, ?, ?)
  `).run(userId, event, dedupeKey, now);
  return result.changes === 1;
}

/**
 * Sends the welcome (first Google sign-in) or new-sign-in email for a successful POST /api/auth/google.
 * Returns a promise for tests; callers do not await it. Never throws, never logs addresses or tokens.
 */
function notifyGoogleSignIn({ user, isNewUser, dedupeKey, device, reason, now = new Date() }) {
  return new Promise(resolve => setImmediate(resolve)).then(async () => {
    try {
      if (!user || !user.id || !user.email || !dedupeKey) return { sent: false, reason: 'skipped' };
      const info = normalizeDevice(device);
      const when = formatWhen(now, info.timezone);

      // An app user who was already signed in before server sign-in existed gets one "now protected" email,
      // once ever per account, instead of a welcome (they are not new to Yosan) or a sign-in alert.
      let event = null;
      let message = null;
      if (reason === 'account_upgrade' && claimEvent(user.id, 'ACCOUNT_PROTECTED', 'once', now.getTime())) {
        // This email covers this sign-in: a retry of the same request gets no welcome or alert either
        if (isNewUser) claimEvent(user.id, 'WELCOME', 'once', now.getTime());
        claimEvent(user.id, 'NEW_SIGN_IN', dedupeKey, now.getTime());
        event = 'ACCOUNT_PROTECTED';
        message = buildAccountProtectedEmail({ email: user.email, when, device: info });
      } else {
        // A brand-new account gets one welcome (which covers this sign-in); later sign-ins get an alert each
        event = isNewUser ? 'WELCOME' : 'NEW_SIGN_IN';
        const key = isNewUser ? 'once' : dedupeKey;
        if (!claimEvent(user.id, event, key, now.getTime())) return { sent: false, reason: 'duplicate' };
        message = isNewUser
          ? buildWelcomeEmail({ name: user.name, email: user.email, when })
          : buildNewSignInEmail({ email: user.email, when, device: info });
      }
      const delivery = await emailService.sendMail({ to: user.email, ...message });
      if (!delivery || !delivery.delivered) {
        console.warn(`[AUTH_EMAIL] ${event} email was not delivered`);
        return { sent: false, reason: 'undelivered', event };
      }
      return { sent: true, event };
    } catch (err) {
      console.error('[AUTH_EMAIL] Sign-in email failed:', err && err.name ? err.name : 'Error');
      return { sent: false, reason: 'error' };
    }
  });
}

module.exports = {
  notifyGoogleSignIn,
  buildWelcomeEmail,
  buildNewSignInEmail,
  buildAccountProtectedEmail,
  normalizeDevice,
  SIGN_IN_WARNING
};
