-- Distinguish machine acceptance from an explicit human review. Additive for older servers.
ALTER TABLE receipts ADD COLUMN confirmation_mode VARCHAR(20) NOT NULL DEFAULT 'MANUAL';
