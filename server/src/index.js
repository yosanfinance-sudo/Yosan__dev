const express = require('express');
const cors = require('cors');
const helmet = require('helmet');
const rateLimit = require('express-rate-limit');
const config = require('./config');

const authRoutes = require('./routes/authRoutes');
const financeRoutes = require('./routes/financeRoutes');
const driveRoutes = require('./routes/driveRoutes');
const chatRoutes = require('./routes/chatRoutes');
const agentRoutes = require('./routes/agentRoutes');
const feedbackRoutes = require('./routes/feedbackRoutes');
const statementRoutes = require('./routes/statementRoutes');

const app = express();

// The account an auth request is about: the email for OTP flows, a hash of the ID token for Google
function authIdentifier(req) {
  const body = req.body || {};
  const email = typeof body.email === 'string' ? body.email : (typeof body.newEmail === 'string' ? body.newEmail : '');
  if (email) return email.trim().toLowerCase().slice(0, 254);
  if (typeof body.idToken === 'string' && body.idToken) {
    return 'g:' + require('crypto').createHash('sha256').update(body.idToken).digest('hex').slice(0, 16);
  }
  return '-';
}

// Render (and most hosts) sit behind one proxy: use the client IP for rate limits.
// Decided by config (TRUST_PROXY, or any hosted deployment) so a mis-set NODE_ENV cannot pool every user under the proxy IP.
if (config.TRUST_PROXY) {
  app.set('trust proxy', config.TRUST_PROXY);
}
app.disable('x-powered-by');

// Security Headers (Section 8: Helmet.js)
app.use(helmet({
  contentSecurityPolicy: {
    directives: {
      defaultSrc: ["'self'"],
      scriptSrc: ["'self'"],
      styleSrc: ["'self'", "'unsafe-inline'"],
      imgSrc: ["'self'", "data:", "https:"],
      connectSrc: ["'self'", "https://generativelanguage.googleapis.com", "https://oauth2.googleapis.com"]
    }
  },
  crossOriginResourcePolicy: { policy: "cross-origin" }
}));

// CORS Configuration (Section 22: Dynamic and Mobile-friendly)
const configuredOrigins = process.env.ALLOWED_ORIGINS
  ? process.env.ALLOWED_ORIGINS.split(',').map(o => o.trim())
  : (config.NODE_ENV === 'production' ? [] : ['http://localhost:3000', 'http://localhost:8080']);

app.use(cors({
  origin: (origin, callback) => {
    // Mobile apps, server-to-server or curl requests have no origin header
    if (!origin) return callback(null, true);
    if (configuredOrigins.length === 0 || configuredOrigins.includes(origin)) {
      return callback(null, true);
    }
    return callback(new Error('CORS policy: Not allowed by origin'));
  },
  credentials: true
}));

app.use(express.json({ limit: '10mb' }));
app.use(express.urlencoded({ extended: true }));

// Rate limiting (Section 21: Global API limiter)
const limiter = rateLimit({
  windowMs: 15 * 60 * 1000, // 15 minutes
  max: 300, // limit each IP to 300 requests per window
  standardHeaders: true,
  legacyHeaders: false,
  message: { error: 'TOO_MANY_REQUESTS', message: 'Rate limit exceeded, please try again later.' }
});
app.use('/api/', limiter);

// Dedicated stricter rate limiters for Authentication endpoints (Section 21)
const authLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  max: config.NODE_ENV === 'test' ? 1000 : 60, // per client IP across all auth endpoints
  standardHeaders: true,
  legacyHeaders: false,
  message: { error: 'TOO_MANY_AUTH_REQUESTS', message: 'Too many authentication attempts, please try again later.' }
});
app.use('/api/auth', authLimiter);

// Per client IP + account identifier, so one busy network (or one attacker) cannot use up everyone's attempts
const authIdentifierLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  max: config.NODE_ENV === 'test' ? (parseInt(process.env.TEST_AUTH_ID_LIMIT || '', 10) || 1000) : 10,
  standardHeaders: true,
  legacyHeaders: false,
  keyGenerator: (req) => `${req.ip}|${authIdentifier(req)}`,
  message: { error: 'TOO_MANY_AUTH_REQUESTS', message: 'Too many attempts. Please wait a few minutes and try again.' }
});
app.use(['/api/auth/send-otp', '/api/auth/verify-otp', '/api/auth/request-email-change', '/api/auth/verify-email-change', '/api/auth/google'], authIdentifierLimiter);

// Root status check
app.get('/', (req, res) => {
  res.json({
    name: 'Yosan Finance API',
    status: 'online',
    healthCheck: '/api/health',
    timestamp: new Date().toISOString()
  });
});

// Health check (Section 9: Do not disclose NODE_ENV in health endpoint)
app.get('/api/health', (req, res) => {
  res.json({ status: 'ok', timestamp: new Date().toISOString() });
});

// Mount API routes
app.use('/api/auth', authRoutes);
app.use('/api/drive', driveRoutes);
app.use('/api/chat', chatRoutes);
app.use('/api/agent', agentRoutes);
app.use('/api/feedback', feedbackRoutes);
app.use('/api/statement', statementRoutes);
app.use('/api', financeRoutes);

// Error Handling (Section 34 - No stack traces exposed to client)
app.use((err, req, res, next) => {
  console.error('[SERVER_ERROR]', err);
  const status = err.status || err.statusCode || 500;
  // Client errors (bad JSON, too large, CORS) keep their message; server errors never leak internals
  res.status(status).json({
    error: status >= 500 ? 'INTERNAL_SERVER_ERROR' : (err.code || err.type || 'BAD_REQUEST'),
    message: status >= 500 ? 'An unexpected error occurred' : (err.expose === false ? 'Bad request' : (err.message || 'Bad request'))
  });
});

if (require.main === module) {
  app.listen(config.PORT, '0.0.0.0', () => {
    console.log(`Finance Manager Backend listening on http://0.0.0.0:${config.PORT} (${config.NODE_ENV})`);
  });
}

module.exports = app;
