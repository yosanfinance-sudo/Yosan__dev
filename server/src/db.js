const Database = require('better-sqlite3');
const crypto = require('crypto');
const { hashToken } = require('./security');
const fs = require('fs');
const path = require('path');
const config = require('./config');

const dbDir = path.dirname(config.DB_PATH);
fs.mkdirSync(dbDir, { recursive: true, mode: 0o700 });
try {
  fs.chmodSync(dbDir, 0o700);
} catch (_) {}

const db = new Database(config.DB_PATH);

// Ensure restrictive file permissions on database file (Section 19: security at rest)
try {
  if (fs.existsSync(config.DB_PATH)) {
    fs.chmodSync(config.DB_PATH, 0o600);
  }
} catch (_) {}


// Enable foreign key constraints
db.pragma('foreign_keys = ON');

function initSchema() {
  db.exec(`
    CREATE TABLE IF NOT EXISTS users (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      google_sub TEXT UNIQUE NOT NULL,
      email TEXT NOT NULL,
      name TEXT NOT NULL,
      profile_picture_url TEXT,
      email_verified INTEGER DEFAULT 1,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      last_login_at INTEGER NOT NULL,
      is_active INTEGER DEFAULT 1
    );

    CREATE TABLE IF NOT EXISTS user_profiles (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER UNIQUE NOT NULL,
      currency_symbol TEXT DEFAULT '₹',
      timezone TEXT DEFAULT 'Asia/Kolkata',
      theme TEXT DEFAULT 'SYSTEM',
      is_biometric_enabled INTEGER DEFAULT 0,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS refresh_tokens (
      token TEXT PRIMARY KEY,
      user_id INTEGER NOT NULL,
      expires_at INTEGER NOT NULL,
      revoked INTEGER DEFAULT 0,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS google_drive_connections (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER UNIQUE NOT NULL,
      google_account_sub TEXT NOT NULL,
      drive_folder_id TEXT,
      encrypted_refresh_token TEXT,
      token_expires_at INTEGER,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      last_backup_at INTEGER,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS accounts (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER NOT NULL,
      account_name TEXT NOT NULL,
      bank_name TEXT DEFAULT '',
      account_number_masked TEXT DEFAULT '',
      account_type TEXT DEFAULT 'BANK',
      opening_balance REAL DEFAULT 0.0,
      current_balance REAL DEFAULT 0.0,
      is_default INTEGER DEFAULT 0,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS categories (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER NOT NULL,
      name TEXT NOT NULL,
      type TEXT NOT NULL,
      icon TEXT DEFAULT 'category',
      color TEXT DEFAULT '#64748B',
      is_default INTEGER DEFAULT 1,
      created_at INTEGER NOT NULL,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS categorization_rules (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER NOT NULL,
      pattern TEXT NOT NULL,
      category_id INTEGER,
      category_name TEXT NOT NULL,
      transaction_type TEXT DEFAULT 'EXPENSE',
      priority INTEGER DEFAULT 10,
      match_type TEXT DEFAULT 'CONTAINS',
      is_active INTEGER DEFAULT 1,
      created_at INTEGER NOT NULL,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS transactions (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER NOT NULL,
      account_id INTEGER NOT NULL,
      transaction_date TEXT NOT NULL,
      description TEXT NOT NULL,
      debit_amount REAL DEFAULT 0.0,
      credit_amount REAL DEFAULT 0.0,
      amount REAL DEFAULT 0.0,
      transaction_type TEXT DEFAULT 'EXPENSE',
      balance_after_transaction REAL,
      category_id INTEGER,
      category_name TEXT DEFAULT 'Uncategorized',
      source TEXT DEFAULT 'MANUAL',
      reference_number TEXT DEFAULT '',
      notes TEXT DEFAULT '',
      is_manual INTEGER DEFAULT 1,
      is_categorized INTEGER DEFAULT 0,
      categorization_confidence REAL DEFAULT 0.0,
      transfer_id TEXT,
      linked_loan_id INTEGER,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
      FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS loans (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER NOT NULL,
      borrower_lender_name TEXT NOT NULL,
      loan_type TEXT NOT NULL,
      amount REAL NOT NULL,
      total_repaid REAL DEFAULT 0.0,
      remaining_amount REAL NOT NULL,
      interest_rate REAL DEFAULT 0.0,
      due_date TEXT DEFAULT '',
      notes TEXT DEFAULT '',
      status TEXT DEFAULT 'ACTIVE',
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS loan_repayments (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER NOT NULL,
      loan_id INTEGER NOT NULL,
      amount REAL NOT NULL,
      repayment_date TEXT NOT NULL,
      payment_method TEXT DEFAULT 'CASH',
      notes TEXT DEFAULT '',
      created_at INTEGER NOT NULL,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
      FOREIGN KEY (loan_id) REFERENCES loans(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS company_expenses (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER NOT NULL,
      expense_date TEXT NOT NULL,
      title TEXT NOT NULL,
      amount REAL NOT NULL,
      category_name TEXT DEFAULT 'Official',
      receipt_url TEXT DEFAULT '',
      notes TEXT DEFAULT '',
      is_reimbursed INTEGER DEFAULT 0,
      reimbursement_date TEXT DEFAULT '',
      created_at INTEGER NOT NULL,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    );

    CREATE TABLE IF NOT EXISTS email_verifications (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      email TEXT NOT NULL,
      otp_hash TEXT NOT NULL,
      purpose TEXT NOT NULL,
      user_id INTEGER,
      attempts INTEGER DEFAULT 0,
      expires_at INTEGER NOT NULL,
      verified INTEGER DEFAULT 0,
      created_at INTEGER NOT NULL
    );

    CREATE INDEX IF NOT EXISTS idx_email_verif_lookup ON email_verifications (email, purpose, verified);

    CREATE TABLE IF NOT EXISTS feedbacks (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER,
      category TEXT NOT NULL,
      rating INTEGER NOT NULL,
      subject TEXT NOT NULL,
      description TEXT NOT NULL,
      app_version TEXT DEFAULT 'v1.1.0',
      device_model TEXT DEFAULT '',
      android_version TEXT DEFAULT '',
      sync_id TEXT UNIQUE,
      created_at INTEGER NOT NULL,
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE SET NULL
    );

    -- Security emails already sent (welcome, new sign-in), so a retried request never sends twice
    CREATE TABLE IF NOT EXISTS auth_email_events (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id INTEGER NOT NULL,
      event TEXT NOT NULL,
      dedupe_key TEXT NOT NULL,
      created_at INTEGER NOT NULL,
      UNIQUE (user_id, event, dedupe_key),
      FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
    );

    CREATE INDEX IF NOT EXISTS idx_feedbacks_user ON feedbacks (user_id);
    CREATE INDEX IF NOT EXISTS idx_feedbacks_sync_id ON feedbacks (sync_id);

    -- Every finance query filters by user_id; email lookups use lower(email)
    CREATE INDEX IF NOT EXISTS idx_users_email_lower ON users (lower(email));
    CREATE INDEX IF NOT EXISTS idx_refresh_tokens_user ON refresh_tokens (user_id);
    CREATE INDEX IF NOT EXISTS idx_accounts_user ON accounts (user_id);
    CREATE INDEX IF NOT EXISTS idx_categories_user ON categories (user_id);
    CREATE INDEX IF NOT EXISTS idx_rules_user ON categorization_rules (user_id);
    CREATE INDEX IF NOT EXISTS idx_transactions_user_date ON transactions (user_id, transaction_date);
    CREATE INDEX IF NOT EXISTS idx_transactions_account ON transactions (account_id);
    CREATE INDEX IF NOT EXISTS idx_loans_user ON loans (user_id);
    CREATE INDEX IF NOT EXISTS idx_loan_repayments_loan ON loan_repayments (loan_id);
    CREATE INDEX IF NOT EXISTS idx_company_expenses_user ON company_expenses (user_id);
  `);

  // Safe migrations for existing database files
  try {
    const driveCols = db.pragma('table_info(google_drive_connections)').map(c => c.name);
    if (!driveCols.includes('drive_email')) {
      db.exec("ALTER TABLE google_drive_connections ADD COLUMN drive_email TEXT DEFAULT ''");
    }
  } catch (err) {
    console.error('Migration check failed (non-critical):', err.message);
  }

  // Refresh tokens: stored as SHA-256 hashes and grouped in rotation families (reuse revokes the family)
  try {
    const tokenCols = db.pragma('table_info(refresh_tokens)').map(c => c.name);
    if (!tokenCols.includes('family_id')) {
      db.exec('ALTER TABLE refresh_tokens ADD COLUMN family_id TEXT');
    }
    db.exec('CREATE INDEX IF NOT EXISTS idx_refresh_tokens_family ON refresh_tokens (family_id)');
    // Older rows hold the raw JWT (it contains dots); replace each with its hash, keeping it usable
    const raw = db.prepare("SELECT rowid AS rid, token FROM refresh_tokens WHERE token LIKE '%.%'").all();
    if (raw.length > 0) {
      const update = db.prepare('UPDATE OR IGNORE refresh_tokens SET token = ?, family_id = COALESCE(family_id, ?) WHERE rowid = ?');
      db.transaction(() => {
        for (const row of raw) {
          update.run(hashToken(row.token), crypto.randomUUID(), row.rid);
        }
      })();
    }
  } catch (err) {
    console.error('Refresh token migration failed (non-critical):', err.message);
  }
}

// Expired refresh tokens and OTPs can never be accepted again (OTPs kept one extra day)
function purgeExpiredCredentials(now = Date.now()) {
  db.prepare('DELETE FROM refresh_tokens WHERE expires_at < ?').run(now);
  db.prepare('DELETE FROM email_verifications WHERE expires_at < ?').run(now - 24 * 60 * 60 * 1000);
}

initSchema();
purgeExpiredCredentials();

module.exports = db;
