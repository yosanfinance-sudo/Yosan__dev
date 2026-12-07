process.env.ALLOW_MOCK_AUTH = 'true';
const { test, before, after, beforeEach } = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('crypto');
const jwt = require('jsonwebtoken');
const app = require('../src/index');
const db = require('../src/db');
const config = require('../src/config');
const googleAuthService = require('../src/services/googleAuthService');
const authEmailService = require('../src/services/authEmailService');
const emailService = require('../src/services/emailService');
const otpService = require('../src/services/otpService');
const userRepository = require('../src/repositories/userRepository');

const WEB_CLIENT = 'test-web-client.apps.googleusercontent.com';
let server, base;
let sentMail = [];
let mailBehaviour = 'ok';
const realSendMail = emailService.sendMail;

async function call(path, { method = 'POST', body, token } = {}) {
  const res = await fetch(`${base}${path}`, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  let json = null;
  try { json = await res.json(); } catch (_) {}
  return { status: res.status, body: json };
}

const tick = (ms = 30) => new Promise(r => setTimeout(r, ms));

function googlePayload(overrides = {}) {
  return {
    iss: 'https://accounts.google.com',
    aud: WEB_CLIENT,
    sub: '200000000000000000001',
    email: 'hardening.user@gmail.com',
    email_verified: true,
    name: 'Hardening User',
    exp: Math.floor(Date.now() / 1000) + 600,
    ...overrides
  };
}

before(async () => {
  config.GOOGLE_CLIENT_IDS = [WEB_CLIENT];
  emailService.sendMail = async (msg) => {
    if (mailBehaviour === 'throw') throw new Error('smtp down');
    sentMail.push(msg);
    return { delivered: mailBehaviour !== 'undelivered' };
  };
  await new Promise(resolve => { server = app.listen(0, '127.0.0.1', resolve); });
  base = `http://127.0.0.1:${server.address().port}`;
  db.prepare("DELETE FROM users WHERE google_sub LIKE '2000000000000000000%'").run();
  db.prepare("DELETE FROM users WHERE lower(email) LIKE 'hardening.%'").run();
});

after(() => {
  emailService.sendMail = realSendMail;
  server.close();
});

beforeEach(() => {
  sentMail = [];
  mailBehaviour = 'ok';
});

// ── Google ID token claims ────────────────────────────────────────────────

test('a valid Google payload yields the Google sub as identity', () => {
  const claims = googleAuthService.validateGooglePayload(googlePayload({ nonce: 'n1' }), { audiences: [WEB_CLIENT], nonce: 'n1' });
  assert.equal(claims.sub, '200000000000000000001');
  assert.equal(claims.email, 'hardening.user@gmail.com');
});

test('Google payloads with a wrong issuer, audience, expiry, unverified email or nonce are refused', () => {
  const v = (p, opts = {}) => () => googleAuthService.validateGooglePayload(p, { audiences: [WEB_CLIENT], ...opts });
  assert.throws(v(googlePayload({ iss: 'https://evil.example.com' })), { message: 'INVALID_GOOGLE_TOKEN' });
  assert.throws(v(googlePayload({ aud: 'someone-else.apps.googleusercontent.com' })), { message: 'INVALID_GOOGLE_TOKEN' });
  assert.throws(v(googlePayload({ exp: Math.floor(Date.now() / 1000) - 5 })), { message: 'INVALID_GOOGLE_TOKEN' });
  assert.throws(v(googlePayload({ email_verified: false })), { message: 'GOOGLE_EMAIL_NOT_VERIFIED' });
  assert.throws(v(googlePayload({ nonce: 'other' }), { nonce: 'expected' }), { message: 'INVALID_GOOGLE_TOKEN' });
  assert.throws(v(googlePayload({ sub: '' })), { message: 'INVALID_GOOGLE_PAYLOAD' });
  // Plain issuer form is accepted too
  assert.ok(googleAuthService.validateGooglePayload(googlePayload({ iss: 'accounts.google.com' }), { audiences: [WEB_CLIENT] }));
});

test('POST /api/auth/google: verified token signs in, a rejected one returns 401', async () => {
  googleAuthService.setIdTokenVerifierForTests(async (idToken, audience) => {
    assert.deepEqual(audience, [WEB_CLIENT]);
    if (idToken === 'good.token.1') return googlePayload({ nonce: 'abc' });
    if (idToken === 'unverified.token') return googlePayload({ sub: '200000000000000000009', email: 'hardening.unverified@gmail.com', email_verified: false });
    throw new Error('bad signature');
  });

  const ok = await call('/api/auth/google', { body: { idToken: 'good.token.1', nonce: 'abc' } });
  assert.equal(ok.status, 200);
  assert.equal(ok.body.user.googleSub, '200000000000000000001');
  assert.ok(ok.body.accessToken && ok.body.refreshToken);
  assert.equal(ok.body.expiresIn, 900);

  assert.equal((await call('/api/auth/google', { body: { idToken: 'good.token.1', nonce: 'different' } })).status, 401);
  assert.equal((await call('/api/auth/google', { body: { idToken: 'forged.token.x' } })).status, 401);
  const unverified = await call('/api/auth/google', { body: { idToken: 'unverified.token' } });
  assert.equal(unverified.status, 401);
  assert.equal(unverified.body.error, 'GOOGLE_EMAIL_NOT_VERIFIED');
  assert.equal((await call('/api/auth/google', { body: {} })).status, 400);

  const rows = db.prepare("SELECT COUNT(*) c FROM users WHERE google_sub = '200000000000000000001'").get().c;
  assert.equal(rows, 1);
});

// ── Sessions: refresh rotation, reuse, logout ─────────────────────────────

async function freshSession(suffix) {
  const r = await googleAuthService.handleGoogleAuth(`mock_id_token_20000000000000000002${suffix}_hardening.s${suffix}`);
  return r;
}

test('refresh tokens are stored only as hashes', async () => {
  const s = await freshSession('1');
  assert.equal(db.prepare('SELECT COUNT(*) c FROM refresh_tokens WHERE token = ?').get(s.refreshToken).c, 0);
  const hash = crypto.createHash('sha256').update(s.refreshToken).digest('hex');
  assert.equal(db.prepare('SELECT COUNT(*) c FROM refresh_tokens WHERE token = ?').get(hash).c, 1);
});

test('refresh rotates the token; reusing a rotated token revokes the whole family', async () => {
  const s = await freshSession('2');
  const first = await call('/api/auth/refresh', { body: { refreshToken: s.refreshToken } });
  assert.equal(first.status, 200);
  assert.notEqual(first.body.refreshToken, s.refreshToken);

  const reuse = await call('/api/auth/refresh', { body: { refreshToken: s.refreshToken } });
  assert.equal(reuse.status, 401);
  assert.equal(reuse.body.error, 'REFRESH_TOKEN_REUSED');

  // The token issued by the legitimate rotation is now dead as well
  const after = await call('/api/auth/refresh', { body: { refreshToken: first.body.refreshToken } });
  assert.equal(after.status, 401);
});

test('a new sign-in starts a separate family that a reuse elsewhere does not end', async () => {
  const a = await freshSession('3');
  const b = await freshSession('3');
  await call('/api/auth/refresh', { body: { refreshToken: a.refreshToken } });
  await call('/api/auth/refresh', { body: { refreshToken: a.refreshToken } }); // reuse kills family A
  assert.equal((await call('/api/auth/refresh', { body: { refreshToken: b.refreshToken } })).status, 200);
});

test('logout revokes the session family', async () => {
  const s = await freshSession('4');
  const rotated = await call('/api/auth/refresh', { body: { refreshToken: s.refreshToken } });
  assert.equal((await call('/api/auth/logout', { body: { refreshToken: rotated.body.refreshToken } })).status, 200);
  assert.equal((await call('/api/auth/refresh', { body: { refreshToken: rotated.body.refreshToken } })).status, 401);
});

test('access and refresh tokens cannot stand in for each other; expired access is refused', async () => {
  const s = await freshSession('5');
  assert.equal((await call('/api/auth/me', { method: 'GET', token: s.accessToken })).status, 200);
  assert.equal((await call('/api/auth/me', { method: 'GET', token: s.refreshToken })).status, 401);
  assert.equal((await call('/api/auth/refresh', { body: { refreshToken: s.accessToken } })).status, 401);

  const expired = jwt.sign({ userId: s.user.id, typ: 'access' }, config.JWT_SECRET, { algorithm: 'HS256', expiresIn: -10 });
  const res = await call('/api/auth/me', { method: 'GET', token: expired });
  assert.equal(res.status, 401);
  assert.equal(res.body.error, 'SESSION_EXPIRED');

  const noneAlg = jwt.sign({ userId: s.user.id, typ: 'access' }, '', { algorithm: 'none' });
  assert.equal((await call('/api/auth/me', { method: 'GET', token: noneAlg })).status, 401);
});

test('an expired refresh token is refused', async () => {
  const s = await freshSession('6');
  db.prepare('UPDATE refresh_tokens SET expires_at = ? WHERE token = ?')
    .run(Date.now() - 1000, crypto.createHash('sha256').update(s.refreshToken).digest('hex'));
  assert.equal((await call('/api/auth/refresh', { body: { refreshToken: s.refreshToken } })).status, 401);
});

test('a user cannot reach another user\'s data with their own token', async () => {
  const a = await freshSession('7');
  const b = await googleAuthService.handleGoogleAuth('mock_id_token_200000000000000000080_hardening.other');
  const res = await call('/api/accounts', { method: 'GET', token: a.accessToken });
  assert.equal(res.status, 200);
  const ids = new Set((Array.isArray(res.body) ? res.body : (res.body.accounts || [])).map(r => r.user_id).filter(Boolean));
  assert.ok(!ids.has(b.user.id));
});

// ── Sign-in emails ───────────────────────────────────────────────────────

test('first Google sign-in sends one welcome email; a retry of the same request does not resend', async () => {
  const user = { id: (await freshSession('8')).user.id, email: 'hardening.s8@gmail.com', name: '<b>Eve</b>' };
  const first = await authEmailService.notifyGoogleSignIn({ user, isNewUser: true, dedupeKey: 'tok-1', device: { timezone: 'Asia/Kolkata' } });
  const retry = await authEmailService.notifyGoogleSignIn({ user, isNewUser: true, dedupeKey: 'tok-1' });
  assert.equal(first.sent, true);
  assert.equal(first.event, 'WELCOME');
  assert.equal(retry.sent, false);
  assert.equal(sentMail.length, 1);
  assert.match(sentMail[0].subject, /Welcome/);
  assert.ok(!sentMail[0].html.includes('<b>Eve'), 'markup in names never reaches the email');
  assert.ok(sentMail[0].text.includes('Eve'));
  assert.ok(sentMail[0].text && sentMail[0].html, 'both text and HTML parts');
});

test('each new Google sign-in sends an alert with the exact warning, once per token', async () => {
  const user = { id: (await freshSession('9')).user.id, email: 'hardening.s9@gmail.com', name: 'S9' };
  const device = { model: 'Pixel 8<script>', os: 'Android 15', appVersion: '1.1.61', timezone: 'Not/AZone' };
  await authEmailService.notifyGoogleSignIn({ user, isNewUser: false, dedupeKey: 'tok-a', device });
  await authEmailService.notifyGoogleSignIn({ user, isNewUser: false, dedupeKey: 'tok-a', device });
  await authEmailService.notifyGoogleSignIn({ user, isNewUser: false, dedupeKey: 'tok-b', device });
  assert.equal(sentMail.length, 2);
  const mail = sentMail[0];
  assert.ok(mail.text.includes("If this wasn't you, please secure your Google account."));
  assert.ok(mail.text.includes('hardening.s9@gmail.com'));
  assert.ok(mail.text.includes('(Asia/Kolkata)'), 'invalid timezone falls back');
  assert.ok(!mail.html.includes('<script>'));
  assert.ok(!/₹|balance|transaction/i.test(mail.text), 'no financial information');
});

test('an email failure never blocks or fails the sign-in response', async () => {
  mailBehaviour = 'throw';
  googleAuthService.setIdTokenVerifierForTests(async () => googlePayload({ sub: '200000000000000000031', email: 'hardening.mailfail@gmail.com' }));
  const res = await call('/api/auth/google', { body: { idToken: 'mailfail.token.1' } });
  assert.equal(res.status, 200);
  await tick();
  const r = await authEmailService.notifyGoogleSignIn({ user: { id: res.body.user.id, email: 'hardening.mailfail@gmail.com' }, isNewUser: false, dedupeKey: 'x' });
  assert.equal(r.sent, false);
});

test('sign-in emails go out only for POST /api/auth/google, not for refresh or failures', async () => {
  googleAuthService.setIdTokenVerifierForTests(async (idToken) => {
    if (idToken === 'email.flow.1' || idToken === 'email.flow.2') return googlePayload({ sub: '200000000000000000041', email: 'hardening.flow@gmail.com' });
    throw new Error('bad');
  });
  const first = await call('/api/auth/google', { body: { idToken: 'email.flow.1' } });
  await tick();
  assert.equal(sentMail.length, 1);
  assert.match(sentMail[0].subject, /Welcome/);

  await call('/api/auth/refresh', { body: { refreshToken: first.body.refreshToken } });
  await call('/api/auth/google', { body: { idToken: 'bad.token' } });
  await tick();
  assert.equal(sentMail.length, 1);

  await call('/api/auth/google', { body: { idToken: 'email.flow.2', device: { model: 'Pixel', os: 'Android 14' } } });
  await tick();
  assert.equal(sentMail.length, 2);
  assert.match(sentMail[1].subject, /New sign-in/);
  assert.ok(sentMail[1].text.includes('Pixel, Android 14'));
});

test('an existing app user who upgrades gets one "now protected" email, not a welcome, and only once ever', async () => {
  googleAuthService.setIdTokenVerifierForTests(async () => googlePayload({ sub: '200000000000000000051', email: 'hardening.upgrade@gmail.com' }));
  const device = { model: 'Pixel 7', os: 'Android 14', appVersion: '1.1.61', timezone: 'Asia/Kolkata' };
  const first = await call('/api/auth/google', { body: { idToken: 'upgrade.1', reason: 'account_upgrade', device } });
  assert.equal(first.status, 200);
  assert.equal(first.body.isNewUser, true, 'new to this server');
  await tick();
  assert.equal(sentMail.length, 1);
  assert.match(sentMail[0].subject, /now protected/);
  assert.ok(sentMail[0].text.includes("If this wasn't you, please secure your Google account."));
  assert.ok(sentMail[0].text.includes('hardening.upgrade@gmail.com'));
  assert.ok(sentMail[0].text.includes('Pixel 7, Android 14'));
  assert.ok(!/₹|balance|transaction/i.test(sentMail[0].text), 'no financial information');

  // A retry of the same request sends nothing
  await call('/api/auth/google', { body: { idToken: 'upgrade.1', reason: 'account_upgrade', device } });
  await tick();
  assert.equal(sentMail.length, 1);

  // A second upgrade never repeats the protected email; it is an ordinary sign-in alert, never a welcome
  await call('/api/auth/google', { body: { idToken: 'upgrade.2', reason: 'account_upgrade', device } });
  await tick();
  assert.equal(sentMail.length, 2);
  assert.match(sentMail[1].subject, /New sign-in/);
  const events = db.prepare("SELECT event FROM auth_email_events WHERE user_id = ? AND event = 'ACCOUNT_PROTECTED'").all(first.body.user.id);
  assert.equal(events.length, 1);
});

test('an unknown reason is an ordinary sign-in, and a failed upgrade email does not block sign-in', async () => {
  googleAuthService.setIdTokenVerifierForTests(async () => googlePayload({ sub: '200000000000000000052', email: 'hardening.upgrade2@gmail.com' }));
  const odd = await call('/api/auth/google', { body: { idToken: 'upgrade.odd', reason: 'something_else' } });
  assert.equal(odd.status, 200);
  await tick();
  assert.match(sentMail[0].subject, /Welcome/);

  googleAuthService.setIdTokenVerifierForTests(async () => googlePayload({ sub: '200000000000000000053', email: 'hardening.upgrade3@gmail.com' }));
  mailBehaviour = 'throw';
  const res = await call('/api/auth/google', { body: { idToken: 'upgrade.fail', reason: 'account_upgrade' } });
  assert.equal(res.status, 200);
  assert.ok(res.body.accessToken);
});

// ── OTP ──────────────────────────────────────────────────────────────────

function otpRow(email, purpose = 'LOGIN') {
  return db.prepare('SELECT * FROM email_verifications WHERE lower(email) = ? AND purpose = ? ORDER BY id DESC LIMIT 1').get(email, purpose);
}

test('OTPs are stored as an HMAC, never in clear', async () => {
  const email = `hardening.otp1.${Date.now()}@example.com`;
  const { devOtp } = await otpService.generateAndSendOtp(email);
  const row = otpRow(email);
  assert.notEqual(row.otp_hash, devOtp);
  const expected = crypto.createHmac('sha256', config.OTP_SECRET).update(`LOGIN:${email}:${devOtp}`).digest('hex');
  assert.equal(row.otp_hash, expected);
});

test('an OTP works once only', async () => {
  const email = `hardening.otp2.${Date.now()}@example.com`;
  const { devOtp } = await otpService.generateAndSendOtp(email);
  assert.ok(otpService.verifyOtp(email, devOtp).success);
  assert.throws(() => otpService.verifyOtp(email, devOtp), /OTP_NOT_FOUND/);
});

test('an expired OTP is refused', async () => {
  const email = `hardening.otp3.${Date.now()}@example.com`;
  const { devOtp } = await otpService.generateAndSendOtp(email);
  db.prepare('UPDATE email_verifications SET expires_at = ? WHERE id = ?').run(Date.now() - 1, otpRow(email).id);
  assert.throws(() => otpService.verifyOtp(email, devOtp), /OTP_EXPIRED/);
});

test('five wrong codes lock the OTP, even the right code is refused afterwards', async () => {
  const email = `hardening.otp4.${Date.now()}@example.com`;
  const { devOtp } = await otpService.generateAndSendOtp(email);
  const wrong = devOtp === '111111' ? '222222' : '111111';
  for (let i = 0; i < 4; i++) assert.throws(() => otpService.verifyOtp(email, wrong), /INVALID_OTP/);
  assert.throws(() => otpService.verifyOtp(email, wrong), /MAX_ATTEMPTS_EXCEEDED/);
  assert.throws(() => otpService.verifyOtp(email, devOtp), /OTP_NOT_FOUND/);
});

test('an OTP for one purpose cannot be used for another', async () => {
  const email = `hardening.otp5.${Date.now()}@example.com`;
  const { devOtp } = await otpService.generateAndSendOtp(email, 'LOGIN');
  db.prepare("UPDATE email_verifications SET purpose = 'CHANGE_EMAIL' WHERE id = ?").run(otpRow(email).id);
  assert.throws(() => otpService.verifyOtp(email, devOtp, 'CHANGE_EMAIL'), /INVALID_OTP/);
});

test('resend cooldown and the hourly cap per address', async () => {
  const email = `hardening.otp6.${Date.now()}@example.com`;
  await otpService.generateAndSendOtp(email);
  await assert.rejects(otpService.generateAndSendOtp(email), /COOLDOWN_ACTIVE/);
  // Age the rows past the cooldown but within the hour
  for (let i = 0; i < 4; i++) {
    db.prepare('UPDATE email_verifications SET created_at = created_at - 61000 WHERE lower(email) = ?').run(email);
    await otpService.generateAndSendOtp(email);
  }
  db.prepare('UPDATE email_verifications SET created_at = created_at - 61000 WHERE lower(email) = ?').run(email);
  await assert.rejects(otpService.generateAndSendOtp(email), /HOURLY_LIMIT/);

  const res = await call('/api/auth/send-otp', { body: { email } });
  assert.equal(res.status, 429);
});

test('send-otp answers the same way for known and unknown addresses', async () => {
  const known = `hardening.known.${Date.now()}@example.com`;
  userRepository.createUserWithEmail(known, 'Known', Date.now());
  const unknown = `hardening.nobody.${Date.now()}@example.com`;
  const a = await call('/api/auth/send-otp', { body: { email: known } });
  const b = await call('/api/auth/send-otp', { body: { email: unknown } });
  assert.equal(a.status, 200);
  assert.equal(b.status, 200);
  assert.equal(a.body.message, b.body.message);
});

test('unknown OTP purposes are refused', async () => {
  const res = await call('/api/auth/send-otp', { body: { email: `hardening.p.${Date.now()}@example.com`, purpose: 'ADMIN' } });
  assert.equal(res.status, 400);
});
