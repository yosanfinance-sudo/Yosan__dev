const agentRelayService = require('../services/agentRelayService');

class AgentController {
  async handleTurn(req, res) {
    try {
      const error = agentRelayService.validateAgentRequest(req.body);
      if (error) {
        return res.status(400).json({ error, message: 'The AI request was not valid.' });
      }
      const { apiKey, contents, functionDeclarations, provider } = req.body;
      const result = await agentRelayService.relay({ apiKey, contents, functionDeclarations, provider });
      return res.status(result.status).json(result.body);
    } catch (err) {
      console.error('[AGENT_ERROR]', err && err.name);
      return res.status(500).json({ error: 'AGENT_FAILED', message: 'An error occurred while processing your request' });
    }
  }
}

module.exports = new AgentController();
