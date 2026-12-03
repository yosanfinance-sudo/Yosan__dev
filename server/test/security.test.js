process.env.ALLOW_MOCK_AUTH = 'true';
const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const app = require('../src/index');
const db = require('../src/db');
const userRepository = require('../src/repositories/userRepository');
const driveRepository = require('../src/repositories/driveRepository');
const googleAuthService = require('../src/services/googleAuthService');
const driveBackupService = require('../src/services/driveBackupService');
const emailService = require('../src/services/emailService');
const otpService = require('../src/services/otpService');
const config = require('../src/config');

let server, base, victim, attacker;

function newUser(prefix) {
  const now = Date.now();
  const id = Number(userRepository.createUserWithEmail(`${prefix}_${now}_${Math.random()}@example.com`, prefix, now).lastInsertRowid);
  userRepository.createUserProfile(id, now);
  return userRepository.getUserById(id);
}

before(async () => {
  await new Promise(resolve => { server = app.listen(0, '127.0.0.1', resolve); });
  base = `http://127.0.0.1:${server.address().port}`;
  victim = newUser('victim');
  attacker = newUser('attacker');
});
after(() => server.close());

const ROUTES = [
  ['POST', '/api/drive/connect'], ['GET', '/api/drive/status'], ['POST', '/api/drive/disconnect'],
  ['POST', '/api/drive/backup/now'], ['GET', '/api/drive/backup/list'], ['GET', '/api/drive/backups'],
  ['GET', '/api/drive/backup/latest'], ['GET', '/api/drive/backup/version/1'],
  ['POST', '/api/drive/backup/restore'], ['POST', '/api/drive/backup/restore-version']
];

for (const [method, route] of ROUTES) {
  test(`${method} ${route} rejects an email-only caller and a bad token`, async () => {
    for (const extra of [{}, { Authorization: 'Bearer garbage' }]) {
      const res = await fetch(`${base}${route}?email=${encodeURIComponent(victim.email)}`, {
        method,
        headers: { 'Content-Type': 'application/json', 'X-User-Email': victim.email, ...extra },
        body: method === 'POST' ? JSON.stringify({ driveEmail: victim.email, confirm: true, authCode: 'mock_code', backupData: { version: 1 } }) : undefined
      });
      assert.equal(res.status, 401);
    }
  });
}

test('an email in the request never selects or creates another account', async () => {
  const before = db.prepare('SELECT COUNT(*) c FROM users').get().c;
  driveRepository.insertDriveConnection(victim.id, 'sub', '', 'x', victim.email, Date.now());
  const { accessToken } = googleAuthService.generateTokens(attacker);
  const res = await fetch(`${base}/api/drive/status?email=${encodeURIComponent(victim.email)}`, {
    headers: { Authorization: `Bearer ${accessToken}`, 'X-User-Email': victim.email }
  });
  assert.equal((await res.json()).isConnected, false);
  assert.equal(db.prepare('SELECT COUNT(*) c FROM users').get().c, before);
});

test('restore cannot overwrite or reference rows of another user', () => {
  const now = Date.now();
  const acc = Number(db.prepare("INSERT INTO accounts (user_id, account_name, bank_name, account_number_masked, account_type, opening_balance, current_balance, is_default, created_at, updated_at) VALUES (?, 'V', '', '', 'BANK', 1, 1, 1, ?, ?)").run(victim.id, now, now).lastInsertRowid);
  const cat = Number(db.prepare("INSERT INTO categories (user_id, name, type, icon, color, is_default, created_at) VALUES (?, 'V', 'EXPENSE', '', '', 0, ?)").run(victim.id, now).lastInsertRowid);
  const loan = Number(db.prepare("INSERT INTO loans (user_id, borrower_lender_name, loan_type, amount, total_repaid, remaining_amount, interest_rate, due_date, notes, status, created_at, updated_at) VALUES (?, 'V', 'GIVEN', 1, 0, 1, 0, '', '', 'ACTIVE', ?, ?)").run(victim.id, now, now).lastInsertRowid);

  driveBackupService.restoreBackupData(attacker.id, {
    version: 1,
    accounts: [{ id: acc, accountName: 'A' }],
    categories: [{ id: cat, name: 'A', type: 'EXPENSE' }],
    loans: [{ id: loan, borrowerLenderName: 'A', amount: 5 }],
    loanRepayments: [{ id: 1, loanId: loan, amount: 2 }, { id: 2, loanId: 987654, amount: 9 }],
    transactions: [{ accountId: acc, categoryId: cat, amount: 3, debitAmount: 3 }]
  });

  assert.equal(db.prepare('SELECT user_id u FROM accounts WHERE id = ?').get(acc).u, victim.id);
  assert.equal(db.prepare('SELECT user_id u FROM categories WHERE id = ?').get(cat).u, victim.id);
  assert.equal(db.prepare('SELECT user_id u FROM loans WHERE id = ?').get(loan).u, victim.id);
  const tx = db.prepare('SELECT t.*, a.user_id au, c.user_id cu FROM transactions t JOIN accounts a ON a.id = t.account_id JOIN categories c ON c.id = t.category_id WHERE t.user_id = ?').get(attacker.id);
  assert.equal(tx.au, attacker.id);
  assert.equal(tx.cu, attacker.id);
  const reps = db.prepare('SELECT r.amount, l.user_id lu FROM loan_repayments r JOIN loans l ON l.id = r.loan_id WHERE r.user_id = ?').all(attacker.id);
  assert.deepEqual(reps.map(r => [r.amount, r.lu]), [[2, attacker.id]]);

  // Without accounts in the payload, a foreign account id must fall back to an own account
  driveBackupService.restoreBackupData(attacker.id, { version: 1, transactions: [{ accountId: acc, amount: 4 }] });
  assert.equal(db.prepare('SELECT a.user_id u FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.user_id = ?').get(attacker.id).u, attacker.id);
});

test('linking a Google identity drops earlier sessions and the Drive target', () => {
  const planted = newUser('planted');
  driveRepository.insertDriveConnection(planted.id, 'sub', '', 'x', planted.email, Date.now());
  userRepository.insertRefreshToken(`rt_${planted.id}`, planted.id, Date.now() + 1e6);
  googleAuthService.findOrLinkGoogleUser({ sub: `g_${planted.id}`, email: planted.email, emailVerified: true, picture: '' }, Date.now());
  assert.equal(driveRepository.getDriveConnection(planted.id), undefined);
  assert.equal(userRepository.getRefreshToken(`rt_${planted.id}`), undefined);
});

test('chat without a session sees no account data', async () => {
  const aiChatService = require('../src/services/aiChatService');
  const original = aiChatService.processChat;
  let seen;
  aiChatService.processChat = async (userId) => { seen = userId; return { reply: '', source: 'test' }; };
  try {
    await fetch(`${base}/api/chat`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ message: 'balance' }) });
  } finally { aiChatService.processChat = original; }
  assert.equal(seen, null);
  const real = await fetch(`${base}/api/chat`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ message: 'Show me my account balances' }) });
  assert.equal(real.status, 200);
});

test('verify-email-change returns a refresh token that works', async () => {
  const user = newUser('mover');
  const { accessToken } = googleAuthService.generateTokens(user);
  const call = async (path, body) => (await fetch(base + path, { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${accessToken}` }, body: JSON.stringify(body) })).json();
  const newEmail = `moved_${Date.now()}@example.com`;
  const sent = await call('/api/auth/request-email-change', { newEmail });
  const done = await call('/api/auth/verify-email-change', { newEmail, otp: sent.devOtp });
  assert.ok((await call('/api/auth/refresh', { refreshToken: done.refreshToken })).accessToken);
});

test('an undelivered login code is reported and does not start the cooldown', async () => {
  const env = config.NODE_ENV;
  const send = emailService.sendOtpEmail;
  const email = `nomail_${Date.now()}@example.com`;
  config.NODE_ENV = 'development';
  emailService.sendOtpEmail = async () => ({ success: true, delivered: false });
  try {
    await assert.rejects(otpService.generateAndSendOtp(email), /OTP_DELIVERY_FAILED/);
    const res = await fetch(`${base}/api/auth/send-otp`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email }) });
    assert.equal(res.status, 503);
  } finally {
    config.NODE_ENV = env;
    emailService.sendOtpEmail = send;
  }
});
