-- Optimistic locking: every UPDATE checks the version it read and increments it.
-- Existing rows start at 0, the same initial value a new row gets on INSERT.
ALTER TABLE agents ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE plans ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
