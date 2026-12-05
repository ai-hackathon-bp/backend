CREATE TABLE external_price_records (source_id VARCHAR(60) NOT NULL,external_id VARCHAR(120) NOT NULL,product_code VARCHAR(40),location_id VARCHAR(120),observation_date DATE,raw_data LONGTEXT NOT NULL,resolution_status VARCHAR(30) NOT NULL DEFAULT 'UNRESOLVED',fetched_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),PRIMARY KEY(source_id,external_id),FOREIGN KEY(source_id) REFERENCES data_sources(id));
CREATE INDEX ix_receipt_session ON receipts(session_id);
CREATE INDEX ix_event_receipt ON purchase_events(receipt_id);
