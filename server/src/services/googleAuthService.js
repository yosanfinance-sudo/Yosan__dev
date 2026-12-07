const { OAuth2Client } = require('google-auth-library');
const jwt = require('jsonwebtoken');
const config = require('../config');
const db = require('../db');
const userRepository = require('../repositories/userRepository');
const driveRepository = require('../repositories/driveRepository');

const crypto = require('crypto');
const { safeEqual } = require('../security');

const GOOGLE_ISSUERS = ['accounts.google.com', 'https://accounts.google.com'];
const client = new OAuth2Client();

// Checks the signature (Google's published keys), aud and exp; tests can replace it with a fake
let verifyIdTokenSignature = async (idToken, audience) => {
  const ticket = await client.verifyIdToken({ idToken, audience });
  return ticket.getPayload();
};

function setIdTokenVerifierForTests(fn) {
  if (config.NODE_ENV !== 'test') throw new Error('Only available in tests');
  verifyIdTokenSignature = fn;
}

/**
 * The claims Yosan relies on, checked again after the library's signature check:
 * issuer, audience (one of our OAuth clients), expiry, a verified email and, when the app sent one, the nonce.
 */
function validateGooglePayload(payload, { audiences, nonce, now = Date.now() } = {}) {
  if (!payload || typeof payload.sub !== 'string' || !payload.sub) throw new Error('INVALID_GOOGLE_PAYLOAD');
  if (!GOOGLE_ISSUERS.includes(payload.iss)) throw new Error('INVALID_GOOGLE_TOKEN');
  const aud = Array.isArray(payload.aud) ? payload.aud : [payload.aud];
  if (!aud.some(a => audiences.includes(a))) throw new Error('INVALID_GOOGLE_TOKEN');
  if (typeof payload.exp !== 'number' || payload.exp * 1000 <= now) throw new Error('INVALID_GOOGLE_TOKEN');
  if (payload.email_verified !== true || !payload.email) throw new Error('GOOGLE_EMAIL_NOT_VERIFIED');
  if (nonce && !safeEqual(payload.nonce || '', nonce)) throw new Error('INVALID_GOOGLE_TOKEN');
  return {
    sub: payload.sub,
    email: String(payload.email).trim().toLowerCase(),
    name: payload.name || [payload.given_name, payload.family_name].filter(Boolean).join(' ') || payload.preferred_username || (payload.email ? payload.email.split('@')[0].replace(/[._]/g, ' ').replace(/\b\w/g, c => c.toUpperCase()) : 'User'),
    picture: payload.picture || '',
    emailVerified: true
  };
}

async function verifyGoogleToken(idToken, { nonce } = {}) {
  if (!idToken || typeof idToken !== 'string') {
    throw new Error('ID_TOKEN_REQUIRED');
  }

  // Only allow mock tokens during isolated unit tests with explicit test-flag enabled (Section 1)
  if (idToken.startsWith('mock_id_token_')) {
    if (config.NODE_ENV !== 'test' || !config.ALLOW_MOCK_AUTH) {
      throw new Error('MOCK_TOKENS_DISABLED: Mock authentication tokens are not permitted in this environment.');
    }
    const parts = idToken.split('_');
    const sub = parts[parts.length - 2] || '109123456789012345678';
    const username = parts[parts.length - 1] || 'user';
    return {
      sub,
      email: `${username}@gmail.com`,
      name: username,
      picture: 'https://lh3.googleusercontent.com/a/default-user',
      emailVerified: true
    };
  }

  const audiences = config.GOOGLE_CLIENT_IDS;
  if (audiences.length === 0) {
    throw new Error('GOOGLE_NOT_CONFIGURED');
  }

  let payload;
  try {
    payload = await verifyIdTokenSignature(idToken, audiences);
  } catch (err) {
    throw new Error('INVALID_GOOGLE_TOKEN');
  }
  return validateGooglePayload(payload, { audiences, nonce });
}

function generateTokens(user, familyId = crypto.randomUUID()) {
  const payload = {
    userId: user.id,
    googleSub: user.google_sub,
    email: user.email
  };

  const accessToken = jwt.sign({ ...payload, typ: 'access' }, config.JWT_SECRET, {
    algorithm: 'HS256',
    expiresIn: config.JWT_ACCESS_EXPIRES_IN,
    jwtid: crypto.randomUUID()
  });

  const refreshToken = jwt.sign({ ...payload, typ: 'refresh', fam: familyId }, config.JWT_REFRESH_SECRET, {
    algorithm: 'HS256',
    expiresIn: config.JWT_REFRESH_EXPIRES_IN,
    jwtid: crypto.randomUUID()
  });

  return { accessToken, refreshToken, familyId, expiresIn: config.ACCESS_TOKEN_TTL_SECONDS };
}

/** Issues a new token pair and stores the refresh token (hashed). A new sign-in starts a new family. */
function issueSession(user, familyId) {
  const tokens = generateTokens(user, familyId);
  userRepository.insertRefreshToken(tokens.refreshToken, user.id, Date.now() + config.REFRESH_TOKEN_TTL_MS, tokens.familyId);
  return tokens;
}

/**
 * Resolves the one account for a Google identity. An account created earlier by email only
 * (OTP, Drive) is linked instead of duplicated, provided Google verified the address.
 * Returns undefined when a new account should be created.
 */
function findOrLinkGoogleUser(claims, now) {
  const existing = userRepository.getUserByGoogleSub(claims.sub);
  if (existing || !claims.email) return existing;

  const sameEmail = userRepository.getUsersByEmail(claims.email);
  if (sameEmail.length === 0) return undefined;

  const emailOnly = sameEmail.filter(u => u.google_sub.startsWith('email_'));
  // Never take over an account bound to another Google identity, and never trust an unverified address
  if (emailOnly.length !== sameEmail.length || !claims.emailVerified) {
    throw new Error('EMAIL_LINKED_TO_ANOTHER_ACCOUNT');
  }

  // Whoever created the email-only row must not keep a session or a Drive target on the linked account
  db.transaction(() => {
    userRepository.linkGoogleIdentity(emailOnly[0].id, claims.sub, claims.picture, now);
    userRepository.deleteRefreshTokensByUserId(emailOnly[0].id);
    driveRepository.deleteDriveConnection(emailOnly[0].id);
  })();
  return userRepository.getUserById(emailOnly[0].id);
}

async function handleGoogleAuth(idToken, { nonce } = {}) {
  const claims = await verifyGoogleToken(idToken, { nonce });
  const now = Date.now();

  let user = findOrLinkGoogleUser(claims, now);
  let isNewUser = false;

  if (user) {
    // Update existing user last_login_at
    userRepository.updateLastLogin(user.id, now);
    if (claims.name && claims.name !== 'User' && !claims.name.includes('@') && (!user.name || user.name === 'User' || user.name.includes('@') || user.name.toLowerCase() === user.email.split('@')[0].toLowerCase())) {
      db.prepare('UPDATE users SET name = ?, updated_at = ? WHERE id = ?').run(claims.name, now, user.id);
    }
    user = userRepository.getUserById(user.id);
  } else {
    if (!claims.emailVerified) throw new Error('INVALID_GOOGLE_PAYLOAD');
    // Create new user
    isNewUser = true;
    const result = userRepository.createUser(
      claims.sub,
      claims.email,
      claims.name,
      claims.picture,
      claims.emailVerified,
      now
    );

    const userId = result.lastInsertRowid;
    user = userRepository.getUserById(userId);

    // Initialize user profile settings (Section 12)
    userRepository.createUserProfile(userId, now);

    // Seed default categories (Section 12)
    seedDefaultCategories(userId, now);
  }

  const tokens = issueSession(user);

  const profile = userRepository.getUserProfile(user.id);

  return {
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
      theme: profile?.theme || 'SYSTEM'
    },
    accessToken: tokens.accessToken,
    refreshToken: tokens.refreshToken,
    expiresIn: tokens.expiresIn
  };
}

function seedDefaultCategories(userId, now) {
  const defaultCategories = [
    { name: 'Food & Dining', type: 'EXPENSE', icon: 'restaurant', color: '#EF4444' },
    { name: 'Groceries', type: 'EXPENSE', icon: 'shopping_cart', color: '#F59E0B' },
    { name: 'Shopping', type: 'EXPENSE', icon: 'shopping_bag', color: '#EC4899' },
    { name: 'Transportation', type: 'EXPENSE', icon: 'directions_bus', color: '#3B82F6' },
    { name: 'Fuel', type: 'EXPENSE', icon: 'local_gas_station', color: '#6366F1' },
    { name: 'Bills & Utilities', type: 'EXPENSE', icon: 'receipt', color: '#8B5CF6' },
    { name: 'Rent', type: 'EXPENSE', icon: 'home', color: '#10B981' },
    { name: 'Entertainment', type: 'EXPENSE', icon: 'movie', color: '#84CC16' },
    { name: 'Health & Fitness', type: 'EXPENSE', icon: 'fitness_center', color: '#06B6D4' },
    { name: 'Travel', type: 'EXPENSE', icon: 'flight', color: '#0EA5E9' },
    { name: 'Education', type: 'EXPENSE', icon: 'school', color: '#A855F7' },
    { name: 'Investments', type: 'EXPENSE', icon: 'trending_up', color: '#14B8A6' },
    { name: 'Salary', type: 'INCOME', icon: 'payments', color: '#22C55E' },
    { name: 'Freelance', type: 'INCOME', icon: 'work', color: '#10B981' },
    { name: 'Investment Income', type: 'INCOME', icon: 'show_chart', color: '#059669' },
    { name: 'Gift / Grants', type: 'INCOME', icon: 'card_giftcard', color: '#064E3B' },
    { name: 'Other Income', type: 'INCOME', icon: 'account_balance_wallet', color: '#15803D' }
  ];

  const stmt = db.prepare(`
    INSERT INTO categories (user_id, name, type, icon, color, is_default, created_at)
    VALUES (?, ?, ?, ?, ?, 1, ?)
  `);

  for (const cat of defaultCategories) {
    stmt.run(userId, cat.name, cat.type, cat.icon, cat.color, now);
  }
}


module.exports = {
  verifyGoogleToken,
  validateGooglePayload,
  setIdTokenVerifierForTests,
  issueSession,
  handleGoogleAuth,
  findOrLinkGoogleUser,
  generateTokens,
  seedDefaultCategories
};
