-- Records LLM API usage: one api_logs row per actual LLM HTTP request (Server.usage.UsageSession).
--   STARTED row just before the request -> updated with status, response model, token counts and estimated cost.
-- The api_logs table already exists (user_id, request_type, status, created_at); this adds the usage columns.
-- Run once in the Neon SQL Editor as the owner account (app_user* cannot ALTER tables).
-- Runs in one transaction: if any statement fails, nothing is changed.
-- Safe for older code: all new columns are nullable.
--
-- document_id uses ON DELETE SET NULL: DELETE /results/{id} deletes the document, but the usage
-- (tokens and cost already spent) is kept for totals; only the link to the deleted document is cleared.
-- Logs of an analysis whose save failed also have document_id NULL.

BEGIN;

ALTER TABLE api_logs
  ADD COLUMN document_id         INT REFERENCES documents (document_id) ON DELETE SET NULL,
  ADD COLUMN model               VARCHAR(255),
  ADD COLUMN input_tokens        BIGINT,
  ADD COLUMN cached_input_tokens BIGINT,
  ADD COLUMN output_tokens       BIGINT,
  ADD COLUMN estimated_cost_usd  NUMERIC(20, 8);

CREATE INDEX idx_api_logs_document_id ON api_logs (document_id);
CREATE INDEX idx_api_logs_created_at ON api_logs (created_at);

-- Make sure team roles can still use the table (safe to re-run).
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO app_rw;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO app_rw;

COMMIT;
