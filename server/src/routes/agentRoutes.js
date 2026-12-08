const express = require('express');
const router = express.Router();
const agentController = require('../controllers/agentController');
const optionalAuthMiddleware = require('../middleware/optionalAuthMiddleware');
const rateLimit = require('express-rate-limit');
const config = require('../config');

// One user question can take up to 8 tool rounds, so this allows more calls than /api/chat
const agentLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  max: config.NODE_ENV === 'test' ? 1000 : 240,
  standardHeaders: true,
  legacyHeaders: false,
  message: { error: 'TOO_MANY_REQUESTS', message: 'Too many AI requests, please try again later.' }
});

// Uses only the caller's own Gemini key; the server key is never spent here
router.post('/', agentLimiter, optionalAuthMiddleware, agentController.handleTurn);

module.exports = router;
