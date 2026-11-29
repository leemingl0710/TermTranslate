USE student_learning_db;

-- Run once on databases initialized before API usage logging was added.
ALTER TABLE api_logs
    ADD COLUMN document_id INT,
    ADD COLUMN model VARCHAR(255),
    ADD COLUMN input_tokens BIGINT,
    ADD COLUMN cached_input_tokens BIGINT,
    ADD COLUMN output_tokens BIGINT,
    ADD COLUMN estimated_cost_usd DECIMAL(20, 8);
