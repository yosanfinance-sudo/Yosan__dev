const express = require('express');
const router = express.Router();
const chatController = require('../controllers/chatController');
const optionalAuthMiddleware = require('../middleware/optionalAuthMiddleware');
const rateLimit = require('express-rate-limit');
const config = require('../config');

// AI chat calls Gemini: keep a per-IP ceiling well below the global API limit
const chatLimiter = rateLimit({
  windowMs: 15 * 60 * 1000,
  max: config.NODE_ENV === 'test' ? 1000 : 60,
  standardHeaders: true,
  legacyHeaders: false,
  message: { error: 'TOO_MANY_REQUESTS', message: 'Too many chat requests, please try again later.' }
});

// Accept chat with auth (if token present), or fallback to optional auth
router.post('/', chatLimiter, optionalAuthMiddleware, chatController.handleChat);

module.exports = router;
