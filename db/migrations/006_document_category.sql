-- Adds a category to each document, so History can later group uploads and live lectures.
--   Every existing document becomes 'Uncategorized'.
-- Run once in the Neon SQL Editor as the owner account (app_user* cannot ALTER tables).
-- Safe for older code: the column has a default, and DocumentDao names its INSERT columns,
-- so uploads and live lectures keep saving with category = 'Uncategorized'.
-- Safe to run twice (IF NOT EXISTS).

BEGIN;

ALTER TABLE documents
  ADD COLUMN IF NOT EXISTS category VARCHAR(100) NOT NULL DEFAULT 'Uncategorized';

COMMIT;
