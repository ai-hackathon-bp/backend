ALTER TABLE shopping_lists
  ADD COLUMN extraction_provider VARCHAR(100) NOT NULL DEFAULT 'LegacyDemoOrManual',
  ADD COLUMN extraction_mocked BOOLEAN NOT NULL DEFAULT TRUE,
  ADD COLUMN extraction_warning VARCHAR(1000) NULL;
