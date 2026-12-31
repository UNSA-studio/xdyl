-- Server-side view of the recovery code.
-- The recovery code is stored wrapped with the user's login password (client-side PBKDF2/AES-GCM),
-- separate from pwd_blob/code_blob, so the user can re-view it only after entering their password.
ALTER TABLE v2_key_backups ADD COLUMN code_view_blob TEXT;
ALTER TABLE v2_key_backups ADD COLUMN code_view_kdf TEXT;

-- "Better compatibility" opt-in: server stores the user's private key (wrapped with the login
-- password) so it can transcode between differing device algorithms and keep plaintext history.
-- Server never has the login password, so the wrapped key is unreadable at rest.
CREATE TABLE IF NOT EXISTS v2_compat_keys (
  subject        TEXT PRIMARY KEY,
  key_blob       TEXT NOT NULL,
  kdf            TEXT NOT NULL,
  algorithm      TEXT NOT NULL,
  public_key     TEXT NOT NULL,
  created_at     INTEGER NOT NULL,
  updated_at     INTEGER NOT NULL
);

-- Optional plaintext chat history retained for users who enabled "better compatibility".
-- Retained for 30 days by default; swept by the maintenance cron.
CREATE TABLE IF NOT EXISTS v2_compat_messages (
  message_id  TEXT PRIMARY KEY,
  sender      TEXT NOT NULL,
  recipient   TEXT NOT NULL,
  plaintext   TEXT NOT NULL,
  algorithm   TEXT NOT NULL,
  created_at  INTEGER NOT NULL,
  expires_at  INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS v2_compat_messages_expires ON v2_compat_messages(expires_at);
CREATE INDEX IF NOT EXISTS v2_compat_messages_participants ON v2_compat_messages(sender, recipient, created_at);
