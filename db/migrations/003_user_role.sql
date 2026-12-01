-- Adds a role to each user account.
--   USER  = default for every existing and newly signed-up account
--   ADMIN = may add / edit / delete / approve terms in the shared dictionary
-- There is no API or screen to change roles. A DB operator promotes or demotes a user directly:
--   UPDATE users SET role = 'ADMIN' WHERE user_id = 1;   -- or: WHERE lower(username) = lower('mingi')
--   UPDATE users SET role = 'USER'  WHERE user_id = 1;
-- The server reads the role from the DB on every admin request, so the change takes effect without re-login.
--
-- Run once in the Neon SQL Editor as the owner account (app_user* cannot ALTER tables).
-- Safe to run again (IF NOT EXISTS) and safe for older code: the column has a default,
-- so existing INSERTs keep working.

BEGIN;

ALTER TABLE users ADD COLUMN IF NOT EXISTS role VARCHAR(10) NOT NULL DEFAULT 'USER'
  CONSTRAINT users_role_check CHECK (role IN ('USER', 'ADMIN'));

COMMIT;
