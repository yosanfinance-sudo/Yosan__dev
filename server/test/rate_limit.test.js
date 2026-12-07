// A low per-identifier limit for this process only (each test file runs in its own process)
process.env.TEST_AUTH_ID_LIMIT = '3';
const { test, before, after } = require('node:test');
const assert = require('node:assert/strict');
const app = require('../src/index');

let server, base;
before(async () => {
  await new Promise(resolve => { server = app.listen(0, '127.0.0.1', resolve); });
  base = `http://127.0.0.1:${server.address().port}`;
});
after(() => server.close());

async function verify(email) {
  const res = await fetch(`${base}/api/auth/verify-otp`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email, otp: '000000' })
  });
  return res.status;
}

test('auth attempts are limited per client and account identifier', async () => {
  const target = `limited.${Date.now()}@example.com`;
  const statuses = [];
  for (let i = 0; i < 4; i++) statuses.push(await verify(target));
  assert.deepEqual(statuses.slice(0, 3).map(s => s === 429), [false, false, false]);
  assert.equal(statuses[3], 429);

  // Another account from the same client still has its own allowance
  assert.notEqual(await verify(`other.${Date.now()}@example.com`), 429);
});
