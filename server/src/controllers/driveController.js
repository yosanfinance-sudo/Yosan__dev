const driveBackupService = require('../services/driveBackupService');

class DriveController {
  async connectDrive(req, res) {
    const { authCode, refreshToken, driveEmail } = req.body;
    try {
      const userId = req.user.id;
      const result = await driveBackupService.connectDrive(
        userId,
        authCode || refreshToken,
        req.user.googleSub,
        driveEmail
      );
      res.json(result);
    } catch (err) {
      const isMismatch = err.message.startsWith('EMAIL_MISMATCH');
      res.status(400).json({
        error: isMismatch ? 'EMAIL_MISMATCH' : 'DRIVE_CONNECT_FAILED',
        message: err.message
      });
    }
  }

  async getStatus(req, res) {
    try {
      const userId = req.user.id;
      const status = driveBackupService.getDriveStatus(userId);
      res.json(status);
    } catch (err) {
      res.status(500).json({ error: 'DRIVE_STATUS_FAILED', message: 'Something went wrong. Please try again.' });
    }
  }

  async disconnectDrive(req, res) {
    try {
      const userId = req.user.id;
      const result = await driveBackupService.disconnectDrive(userId);
      res.json(result);
    } catch (err) {
      res.status(500).json({ error: 'DRIVE_DISCONNECT_FAILED', message: 'Something went wrong. Please try again.' });
    }
  }

  async backupNow(req, res) {
    try {
      const userId = req.user.id;
      const clientPayload = req.body && (req.body.payload || (req.body.accounts || req.body.transactions ? req.body : null));
      const result = await driveBackupService.uploadBackup(userId, clientPayload);
      res.json(result);
    } catch (err) {
      res.status(500).json({ error: 'BACKUP_FAILED', message: 'Something went wrong. Please try again.' });
    }
  }

  async listBackups(req, res) {
    try {
      const userId = req.user.id;
      const backups = await driveBackupService.listBackups(userId);
      res.json({ backups });
    } catch (err) {
      res.status(500).json({ error: 'LIST_BACKUPS_FAILED', message: 'Something went wrong. Please try again.' });
    }
  }

  async getBackupVersion(req, res) {
    try {
      const userId = req.user.id;
      const version = req.params.version || req.query.version;
      const data = await driveBackupService.getBackupVersionPayload(userId, version);
      res.json({
        success: true,
        version: data.backup_version || parseInt(version, 10) || 1,
        backupJson: JSON.stringify(data),
        backupData: data
      });
    } catch (err) {
      res.status(404).json({ error: 'VERSION_NOT_FOUND', message: err.message });
    }
  }

  async restoreBackupVersion(req, res) {
    const { version, confirm } = req.body;
    if (!confirm) {
      return res.status(400).json({ error: 'CONFIRMATION_REQUIRED', message: 'Explicit confirmation required before restoring backup' });
    }

    try {
      const userId = req.user.id;
      const versionData = await driveBackupService.getBackupVersionPayload(userId, version);
      const result = driveBackupService.restoreBackupData(userId, versionData);
      res.json({
        success: true,
        version: versionData.backup_version || version,
        message: `Version ${version} restored successfully`,
        details: result
      });
    } catch (err) {
      res.status(400).json({ error: 'RESTORE_VERSION_FAILED', message: err.message });
    }
  }

  async restoreBackup(req, res) {
    const { backupData, confirm } = req.body;
    if (!confirm) {
      return res.status(400).json({ error: 'CONFIRMATION_REQUIRED', message: 'Explicit confirmation required before restoring backup' });
    }

    try {
      if (!backupData) {
        return res.status(400).json({ error: 'BACKUP_DATA_REQUIRED', message: 'backupData is required in the request body' });
      }
      const userId = req.user.id;
      const result = driveBackupService.restoreBackupData(userId, backupData);
      res.json(result);
    } catch (err) {
      res.status(400).json({ error: 'RESTORE_FAILED', message: err.message });
    }
  }

  async getLatestBackup(req, res) {
    try {
      const userId = req.user.id;
      const result = await driveBackupService.getLatestBackup(userId);
      res.json(result);
    } catch (err) {
      res.status(500).json({ error: 'GET_LATEST_BACKUP_FAILED', message: 'Something went wrong. Please try again.' });
    }
  }
}

module.exports = new DriveController();
