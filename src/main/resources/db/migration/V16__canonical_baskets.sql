INSERT IGNORE INTO product_categories(id,name) VALUES ('frankfurter','Frankfurters'),('chocolate','Chocolate'),('plant-drink','Plant drinks'),('cream','Cream');
-- Additive migration. Identity reconciliation is an explicit, audited maintenance operation.
ALTER TABLE products
 ADD COLUMN normalized_name VARCHAR(200),
 ADD COLUMN identity_key CHAR(64),
 ADD COLUMN package_deposit DECIMAL(12,2),
 ADD COLUMN identity_version BIGINT NOT NULL DEFAULT 1,
 ADD COLUMN merged_into_product_id BIGINT,
 ADD COLUMN variant VARCHAR(300),
 ADD COLUMN retailer_specific BOOLEAN NOT NULL DEFAULT FALSE,
 ADD COLUMN owning_retail_chain_id BIGINT,
 ADD COLUMN created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 ADD COLUMN updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 ADD FOREIGN KEY(merged_into_product_id) REFERENCES products(id),
 ADD FOREIGN KEY(owning_retail_chain_id) REFERENCES retail_chains(id),
 ADD INDEX ix_identity(identity_key);
ALTER TABLE product_identifiers ADD COLUMN verified BOOLEAN NOT NULL DEFAULT FALSE, ADD COLUMN source_id VARCHAR(60);
ALTER TABLE external_product_mappings ADD COLUMN verified_gtin CHAR(14), ADD INDEX ix_mapping_gtin(verified_gtin), ADD COLUMN identity_method VARCHAR(40) NOT NULL DEFAULT 'SOURCE_MAPPING', ADD COLUMN identity_confidence DOUBLE NOT NULL DEFAULT 1;
CREATE TABLE canonical_identity_keys(identity_key CHAR(64) PRIMARY KEY,product_id BIGINT NOT NULL,FOREIGN KEY(product_id) REFERENCES products(id));
CREATE TABLE catalog_revision(id INT PRIMARY KEY,version BIGINT NOT NULL DEFAULT 1);
INSERT INTO catalog_revision VALUES(1,1);
CREATE TABLE catalog_merge_audit(id BIGINT PRIMARY KEY AUTO_INCREMENT,duplicate_id BIGINT NOT NULL,canonical_id BIGINT NOT NULL,identity_key CHAR(64) NOT NULL,reference_snapshot LONGTEXT NOT NULL,created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),UNIQUE(duplicate_id),FOREIGN KEY(duplicate_id) REFERENCES products(id),FOREIGN KEY(canonical_id) REFERENCES products(id));
CREATE TABLE product_identity_review(id BIGINT PRIMARY KEY AUTO_INCREMENT,source_id VARCHAR(60) NOT NULL,external_id VARCHAR(120) NOT NULL,reason VARCHAR(300) NOT NULL,raw_data LONGTEXT,created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),UNIQUE(source_id,external_id));
ALTER TABLE retail_listings ADD COLUMN deposit DECIMAL(12,2),ADD CONSTRAINT ck_listing_deposit CHECK(deposit IS NULL OR deposit>=0);
-- This is assortment evidence, separate from price observations. Online listings are never expanded.
CREATE TABLE store_product_presence(
 id BIGINT PRIMARY KEY AUTO_INCREMENT,product_id BIGINT NOT NULL,source_id VARCHAR(60) NOT NULL,external_id VARCHAR(180) NOT NULL,
 store_id BIGINT,chain_id BIGINT,scope VARCHAR(30) NOT NULL,availability VARCHAR(30) NOT NULL DEFAULT 'UNKNOWN',
 observed_at TIMESTAMP(6) NOT NULL,valid_until TIMESTAMP(6) NOT NULL,source_url VARCHAR(1000) NOT NULL,
 reliable BOOLEAN NOT NULL DEFAULT FALSE,listing_id BIGINT,price_applies BOOLEAN NOT NULL DEFAULT FALSE,
 UNIQUE(source_id,external_id),FOREIGN KEY(product_id) REFERENCES products(id),FOREIGN KEY(store_id) REFERENCES stores(id),
 FOREIGN KEY(chain_id) REFERENCES retail_chains(id),FOREIGN KEY(listing_id) REFERENCES retail_listings(id),
 CHECK((scope='PHYSICAL_STORE' AND store_id IS NOT NULL AND chain_id IS NULL) OR (scope='RETAIL_CHAIN' AND chain_id IS NOT NULL AND store_id IS NULL)),
 INDEX ix_presence_store(store_id,product_id,valid_until),INDEX ix_presence_chain(chain_id,product_id,valid_until)
);
-- An actual physical offer also witnesses a listing. The short expiry does not claim stock.
INSERT INTO store_product_presence(product_id,source_id,external_id,store_id,scope,availability,observed_at,valid_until,source_url,reliable)
 SELECT o.product_id,o.source_id,CONCAT('observation:',o.id),o.store_id,'PHYSICAL_STORE',o.availability,o.observed_at,
 LEAST(o.valid_until,DATE_ADD(o.observed_at,INTERVAL 30 DAY)),o.source_url,o.quality='VERIFIED' OR o.synthetic=TRUE
 FROM current_offers c JOIN price_observations o ON o.id=c.observation_id WHERE o.price_scope='PHYSICAL_STORE' AND o.quarantined=FALSE;
ALTER TABLE shopping_list_items ADD COLUMN substitution_allowed BOOLEAN,ADD COLUMN resolved_twin_version BIGINT;
ALTER TABLE shopping_session_items ADD COLUMN preferred_product_id BIGINT,ADD COLUMN recommendation_type VARCHAR(40),ADD COLUMN substitution_reason VARCHAR(500),ADD COLUMN substitute_accepted BOOLEAN NOT NULL DEFAULT FALSE,ADD COLUMN recommendation_snapshot LONGTEXT,ADD FOREIGN KEY(preferred_product_id) REFERENCES products(id);
UPDATE shopping_session_items SET preferred_product_id=product_id,recommendation_type='EXACT_PRODUCT';
ALTER TABLE purchase_events ADD COLUMN preferred_product_id BIGINT,ADD COLUMN recommended_product_id BIGINT,ADD COLUMN substitution_reason VARCHAR(500),ADD COLUMN contextual_substitution BOOLEAN NOT NULL DEFAULT FALSE,ADD COLUMN substitute_accepted BOOLEAN NOT NULL DEFAULT FALSE,ADD FOREIGN KEY(preferred_product_id) REFERENCES products(id),ADD FOREIGN KEY(recommended_product_id) REFERENCES products(id);
CREATE TABLE comparison_choices(comparison_id BIGINT NOT NULL,store_id BIGINT NOT NULL,item_id BIGINT NOT NULL,product_id BIGINT NOT NULL,action VARCHAR(20) NOT NULL,PRIMARY KEY(comparison_id,store_id,item_id,product_id),FOREIGN KEY(comparison_id) REFERENCES shopping_comparisons(id) ON DELETE CASCADE,FOREIGN KEY(store_id) REFERENCES stores(id),FOREIGN KEY(item_id) REFERENCES shopping_list_items(id) ON DELETE CASCADE,FOREIGN KEY(product_id) REFERENCES products(id),CHECK(action IN ('ACCEPT','REJECT')));
CREATE TABLE substitution_semantic_cache(cache_key CHAR(64) PRIMARY KEY,user_id BIGINT NOT NULL,product_id BIGINT NOT NULL,twin_version BIGINT NOT NULL,catalog_version BIGINT NOT NULL,compatible BOOLEAN NOT NULL,reason VARCHAR(500) NOT NULL,provider VARCHAR(120) NOT NULL,expires_at TIMESTAMP(6) NOT NULL,FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,FOREIGN KEY(product_id) REFERENCES products(id));
CREATE INDEX ix_estimate_history ON price_observations(product_id,store_id,observed_at);
