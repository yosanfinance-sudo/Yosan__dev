const { test } = require('node:test');
const assert = require('node:assert/strict');
const emailService = require('../src/services/emailService');

const { describeBrevoError } = emailService;

test('Brevo refusal reason gives code and message', () => {
  const body = JSON.stringify({ code: 'unauthorized', message: 'Unable to send email. Your SMTP account is not yet activated.' });
  assert.equal(
    describeBrevoError(body, { apiKey: 'xkeysib-secret', recipient: 'user@example.com' }),
    'unauthorized: Unable to send email. Your SMTP account is not yet activated.'
  );
});

test('Brevo refusal reason never contains the API key or the recipient', () => {
  const body = JSON.stringify({
    code: 'permission_denied',
    message: 'Key xkeysib-secret cannot send to user@example.com'
  });
  const text = describeBrevoError(body, { apiKey: 'xkeysib-secret', recipient: 'user@example.com' });
  assert.ok(!text.includes('xkeysib-secret'));
  assert.ok(!text.includes('user@example.com'));
  assert.ok(text.includes('[redacted]'));
});

test('Brevo refusal reason is cut to 200 characters and ignores non-JSON bodies', () => {
  const long = describeBrevoError(JSON.stringify({ code: 'x', message: 'a'.repeat(500) }));
  assert.equal(long.length, 203);
  assert.ok(long.endsWith('...'));
  assert.equal(describeBrevoError('<html>gateway error</html>'), 'no details');
  assert.equal(describeBrevoError(''), 'no details');
});

test('sendMail logs Brevo\'s reason when Brevo refuses, without key, recipient or body', async () => {
  const saved = { key: process.env.BREVO_API_KEY, user: process.env.SMTP_USER, fetch: global.fetch, error: console.error };
  const transporter = emailService.transporter;
  const logged = [];
  process.env.BREVO_API_KEY = 'xkeysib-test-key';
  process.env.SMTP_USER = 'sender@example.com';
  emailService.transporter = null;
  emailService.initTransporter = () => {};
  global.fetch = async () => new Response(
    JSON.stringify({ code: 'unauthorized', message: 'Sender sender@example.com is not valid' }),
    { status: 403, headers: { 'Content-Type': 'application/json' } }
  );
  console.error = (...args) => logged.push(args.join(' '));
  try {
    const result = await emailService.sendMail({ to: 'person@example.com', subject: 'Hi', text: 'secret body', html: '<p>secret body</p>' });
    assert.equal(result.delivered, false);
    const line = logged.find((l) => l.includes('Brevo API rejected the email'));
    assert.ok(line, 'the refusal is logged');
    assert.ok(line.includes('HTTP 403'));
    assert.ok(line.includes('unauthorized: Sender sender@example.com is not valid'));
    assert.ok(!line.includes('xkeysib-test-key'));
    assert.ok(!line.includes('person@example.com'));
    assert.ok(!line.includes('secret body'));
  } finally {
    if (saved.key === undefined) delete process.env.BREVO_API_KEY; else process.env.BREVO_API_KEY = saved.key;
    if (saved.user === undefined) delete process.env.SMTP_USER; else process.env.SMTP_USER = saved.user;
    global.fetch = saved.fetch;
    console.error = saved.error;
    delete emailService.initTransporter;
    emailService.transporter = transporter;
  }
});
