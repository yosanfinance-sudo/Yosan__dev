const crypto = require('crypto');
const path = require('path');
require('dotenv').config({ path: path.resolve(__dirname, '../../.env') });

function resolveDbPath() {
  if (!process.env.DB_PATH) {
    return path.resolve(__dirname, '../finance_manager.db');
  }
  if (path.isAbsolute(process.env.DB_PATH)) {
    return process.env.DB_PATH;
  }
  const cleanPath = process.env.DB_PATH.replace(/^\.\/server\//, '').replace(/^server\//, '');
  return path.resolve(__dirname, '../', cleanPath);
}

// Generate cryptographically secure transient secrets for local development runs when not configured
const transientJwtSecret = crypto.randomBytes(32).toString('hex');
const transientRefreshSecret = crypto.randomBytes(32).toString('hex');

const NODE_ENV = process.env.NODE_ENV || 'development';
// A hosted deployment (Render sets RENDER=true) must be configured like production even if NODE_ENV is mis-set
const IS_HOSTED = NODE_ENV !== 'test' && (NODE_ENV === 'production' || Boolean(process.env.RENDER));

function requiredSecret(name, devFallback) {
  const value = process.env[name];
  if (value && value.trim()) return value;
  if (IS_HOSTED) {
    throw new Error(`${name} environment variable must be set in production`);
  }
  return devFallback;
}

// Every OAuth client whose ID tokens this server accepts (web client used as serverClientId, Android, iOS)
function resolveGoogleClientIds() {
  const ids = [
    ...(process.env.GOOGLE_CLIENT_IDS || '').split(','),
    process.env.GOOGLE_WEB_CLIENT_ID,
    process.env.GOOGLE_ANDROID_CLIENT_ID,
    process.env.GOOGLE_IOS_CLIENT_ID
  ].map(id => (id || '').trim()).filter(Boolean);
  return [...new Set(ids)];
}

// Number of proxies in front of the app; Render and most PaaS hosts add exactly one
function resolveTrustProxy() {
  const raw = (process.env.TRUST_PROXY || '').trim().toLowerCase();
  if (raw === 'false' || raw === '0') return false;
  if (raw === 'true') return 1;
  if (/^\d+$/.test(raw)) return parseInt(raw, 10);
  return IS_HOSTED ? 1 : false;
}

module.exports = {
  PORT: process.env.PORT || 3000,
  NODE_ENV,
  IS_HOSTED,
  TRUST_PROXY: resolveTrustProxy(),
  DATABASE_URL: process.env.DATABASE_URL || '',
  GOOGLE_WEB_CLIENT_ID: process.env.GOOGLE_WEB_CLIENT_ID || '',
  GOOGLE_ANDROID_CLIENT_ID: process.env.GOOGLE_ANDROID_CLIENT_ID || '',
  GOOGLE_IOS_CLIENT_ID: process.env.GOOGLE_IOS_CLIENT_ID || '',
  GOOGLE_CLIENT_SECRET: process.env.GOOGLE_CLIENT_SECRET || '',
  GOOGLE_CLIENT_IDS: resolveGoogleClientIds(),
  ALLOW_MOCK_AUTH: (process.env.NODE_ENV === 'test' && process.env.ALLOW_MOCK_AUTH === 'true'),
  ALLOW_TEST_OTP_RESPONSE: (process.env.NODE_ENV === 'test' && process.env.ALLOW_TEST_OTP_RESPONSE === 'true'),
  ENABLE_EXTERNAL_AI: process.env.ENABLE_EXTERNAL_AI !== 'false',
  // Dedicated persistent secret for local development so restarts don't invalidate pending OTPs
  OTP_SECRET: requiredSecret('OTP_SECRET', 'yosan_dev_persistent_otp_secret_2026'),
  TOKEN_ENCRYPTION_KEY: (() => {
    if (process.env.TOKEN_ENCRYPTION_KEY) return process.env.TOKEN_ENCRYPTION_KEY;
    if (IS_HOSTED) {
      if (process.env.JWT_SECRET) return process.env.JWT_SECRET;
      throw new Error('TOKEN_ENCRYPTION_KEY environment variable must be set in production');
    }
    // Dedicated persistent key for local development so restarts don't invalidate Drive tokens
    return 'yosan_dev_persistent_token_encryption_key_2026';
  })(),
  JWT_SECRET: requiredSecret('JWT_SECRET', transientJwtSecret),
  JWT_REFRESH_SECRET: requiredSecret('JWT_REFRESH_SECRET', transientRefreshSecret),
  JWT_ACCESS_EXPIRES_IN: '15m',
  JWT_REFRESH_EXPIRES_IN: '30d',
  ACCESS_TOKEN_TTL_SECONDS: 15 * 60,
  REFRESH_TOKEN_TTL_MS: 30 * 24 * 60 * 60 * 1000,
  DB_PATH: resolveDbPath()
};
