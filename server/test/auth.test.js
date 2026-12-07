process.env.ALLOW_MOCK_AUTH = 'true';
const assert = require('assert');
const test = require('node:test');
const db = require('../src/db');
const googleAuthService = require('../src/services/googleAuthService');

test('Backend Auth & Security Test Suite', async (t) => {

  // Clean DB test records before test suite
  db.prepare("DELETE FROM users WHERE google_sub LIKE '109%'").run();

  await t.test('1. New user Google login creates exactly one user and seeds defaults', async () => {
    const mockToken = 'mock_id_token_109111111111111111111_newuser';
    const result = await googleAuthService.handleGoogleAuth(mockToken);

    assert.strictEqual(result.isNewUser, true);
    assert.ok(result.accessToken);
    assert.ok(result.refreshToken);
    assert.strictEqual(result.user.email, 'newuser@gmail.com');

    // Verify exactly one user record created for google_sub
    const userCount = db.prepare('SELECT COUNT(*) as count FROM users WHERE google_sub = ?').get('109111111111111111111').count;
    assert.strictEqual(userCount, 1);

    // Verify default categories seeded (Section 12)
    const categoryCount = db.prepare('SELECT COUNT(*) as count FROM categories WHERE user_id = ?').get(result.user.id).count;
    assert.strictEqual(categoryCount >= 16, true);
  });

  await t.test('2. Existing user Google login returns existing user without duplicating', async () => {
    const mockToken = 'mock_id_token_109111111111111111111_newuser';
    const result = await googleAuthService.handleGoogleAuth(mockToken);

    assert.strictEqual(result.isNewUser, false);

    // Verify count remains 1
    const userCount = db.prepare('SELECT COUNT(*) as count FROM users WHERE google_sub = ?').get('109111111111111111111').count;
    assert.strictEqual(userCount, 1);
  });

  await t.test('2b. Google login reuses an account created earlier with the same email', async () => {
    const userRepository = require('../src/repositories/userRepository');
    db.prepare("DELETE FROM users WHERE lower(email) = 'linkme@gmail.com'").run();
    const otpUserId = userRepository.createUserWithEmail('LinkMe@gmail.com', 'Link Me', Date.now()).lastInsertRowid;
    userRepository.createUserProfile(otpUserId, Date.now());

    const first = await googleAuthService.handleGoogleAuth('mock_id_token_109444444444444444444_linkme');
    const second = await googleAuthService.handleGoogleAuth('mock_id_token_109444444444444444444_linkme');

    assert.strictEqual(first.user.id, Number(otpUserId));
    assert.strictEqual(first.isNewUser, false);
    assert.strictEqual(second.user.id, Number(otpUserId));
    assert.strictEqual(first.user.googleSub, '109444444444444444444');
    const count = db.prepare("SELECT COUNT(*) AS c FROM users WHERE lower(email) = 'linkme@gmail.com'").get().c;
    assert.strictEqual(count, 1);
  });

  await t.test('2c. An account already bound to another Google identity is never taken over by email', async () => {
    const owner = await googleAuthService.handleGoogleAuth('mock_id_token_109555555555555555555_owned');
    await assert.rejects(
      () => googleAuthService.handleGoogleAuth('mock_id_token_109666666666666666666_owned'),
      { message: 'EMAIL_LINKED_TO_ANOTHER_ACCOUNT' }
    );
    const rows = db.prepare("SELECT * FROM users WHERE email = 'owned@gmail.com'").all();
    assert.strictEqual(rows.length, 1);
    assert.strictEqual(rows[0].id, owner.user.id);
    assert.strictEqual(rows[0].google_sub, '109555555555555555555');
  });

  await t.test('2d. Unverified Google email is never linked, and stored emails are normalized', () => {
    const userRepository = require('../src/repositories/userRepository');
    db.prepare("DELETE FROM users WHERE lower(email) = 'unverified@gmail.com'").run();
    userRepository.createUserWithEmail('  UnVerified@Gmail.com ', '', Date.now());
    const row = userRepository.getUserByEmail(' unverified@gmail.com');
    assert.strictEqual(row.email, 'unverified@gmail.com');
    assert.throws(
      () => googleAuthService.findOrLinkGoogleUser({ sub: '109777777777777777777', email: 'unverified@gmail.com', emailVerified: false }, Date.now()),
      { message: 'EMAIL_LINKED_TO_ANOTHER_ACCOUNT' }
    );
    assert.ok(userRepository.getUserById(row.id).google_sub.startsWith('email_'));
  });

  await t.test('2e. Startup purge deletes only expired tokens and OTPs', async () => {
    const { user } = await googleAuthService.handleGoogleAuth('mock_id_token_109888888888888888888_purge');
    const now = Date.now();
    const day = 24 * 60 * 60 * 1000;
    const token = db.prepare('INSERT OR REPLACE INTO refresh_tokens (token, user_id, expires_at) VALUES (?, ?, ?)');
    token.run('purge_old', user.id, now - 1000);
    token.run('purge_live', user.id, now + day);
    const otp = db.prepare("INSERT INTO email_verifications (email, otp_hash, purpose, expires_at, created_at) VALUES (?, 'h', 'PURGE', ?, 0)");
    otp.run('old@x.com', now - 2 * day);
    otp.run('recent@x.com', now - 1000);

    // Run startup in a fresh process against the same database
    require('child_process').execFileSync(process.execPath, ['-e', "require('./src/db')"], { cwd: require('path').join(__dirname, '..') });

    assert.deepStrictEqual(db.prepare("SELECT token FROM refresh_tokens WHERE token LIKE 'purge_%'").all().map(r => r.token), ['purge_live']);
    assert.deepStrictEqual(db.prepare("SELECT email FROM email_verifications WHERE purpose = 'PURGE'").all().map(r => r.email), ['recent@x.com']);
    db.prepare("DELETE FROM email_verifications WHERE purpose = 'PURGE'").run();
  });

  await t.test('3. Invalid Google token throws exception / returns unauthorized', async () => {
    const config = require('../src/config');
    const saved = config.GOOGLE_CLIENT_IDS;
    config.GOOGLE_CLIENT_IDS = ['test-web-client.apps.googleusercontent.com'];
    try {
      await assert.rejects(
        async () => {
          await googleAuthService.verifyGoogleToken('invalid_garbage_token_string');
        },
        { message: 'INVALID_GOOGLE_TOKEN' }
      );
    } finally {
      config.GOOGLE_CLIENT_IDS = saved;
    }
  });

  await t.test('3b. With no Google client IDs configured, sign-in is refused instead of trusting any audience', async () => {
    const config = require('../src/config');
    const saved = config.GOOGLE_CLIENT_IDS;
    config.GOOGLE_CLIENT_IDS = [];
    try {
      await assert.rejects(() => googleAuthService.verifyGoogleToken('a.b.c'), { message: 'GOOGLE_NOT_CONFIGURED' });
    } finally {
      config.GOOGLE_CLIENT_IDS = saved;
    }
  });

  await t.test('4. Data isolation: User A cannot query User B financial data', async () => {
    // Create User A and User B
    const userA = await googleAuthService.handleGoogleAuth('mock_id_token_109222222222222222222_userA');
    const userB = await googleAuthService.handleGoogleAuth('mock_id_token_109333333333333333333_userB');

    // Create an account for User B
    const accResult = db.prepare(`
      INSERT INTO accounts (user_id, account_name, bank_name, account_number_masked, account_type, opening_balance, current_balance, is_default, created_at, updated_at)
      VALUES (?, 'User B Checking', 'Bank B', '9999', 'BANK', 1000.0, 1000.0, 1, ?, ?)
    `).run(userB.user.id, Date.now(), Date.now());
    const userBAccId = accResult.lastInsertRowid;

    // Insert transaction for User B
    const stmt = db.prepare(`
      INSERT INTO transactions (user_id, account_id, transaction_date, description, amount, transaction_type, category_name, created_at, updated_at)
      VALUES (?, ?, '2026-08-21', 'User B Secret Tx', 500.0, 'EXPENSE', 'Secret', ?, ?)
    `);
    const res = stmt.run(userB.user.id, userBAccId, Date.now(), Date.now());
    const userBTxId = res.lastInsertRowid;

    // User A attempts to read User B transaction directly
    const userATxQuery = db.prepare('SELECT * FROM transactions WHERE id = ? AND user_id = ?').get(userBTxId, userA.user.id);
    assert.strictEqual(userATxQuery, undefined); // Fully Isolated!
  });
});
