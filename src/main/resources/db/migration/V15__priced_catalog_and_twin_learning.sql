-- Preserve observations and receipt references; quarantine legacy invalid amounts.
ALTER TABLE price_observations ADD COLUMN quarantined BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE price_observations SET quarantined=TRUE WHERE amount<=0 OR currency<>'HUF' OR valid_until<=valid_from;
ALTER TABLE price_observations ADD CONSTRAINT ck_positive_or_quarantined CHECK(amount>0 OR quarantined=TRUE);
ALTER TABLE products ADD COLUMN price_eligible BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX ix_listing_product_validity ON retail_listings(product_id,valid_until,fetched_at);
CREATE INDEX ix_observation_product_validity ON price_observations(product_id,valid_until,observed_at);
CREATE TABLE catalog_validation_events (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, source_id VARCHAR(60), rejected_count INT NOT NULL DEFAULT 0,
 reason VARCHAR(200) NOT NULL, created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);
-- One authoritative, live eligibility predicate. Retailer/region prices remain explicitly scoped;
-- they must never be treated as prices at an individual physical shop.
CREATE TABLE catalog_price_policy(source_id VARCHAR(60) PRIMARY KEY,stale_hours INT NOT NULL,CHECK(stale_hours BETWEEN 1 AND 8760));
INSERT INTO catalog_price_policy VALUES('*',48);
CREATE VIEW eligible_product_offers AS
 SELECT o.product_id,o.amount,o.currency,o.deposit,o.price_scope,o.source_id,o.source_url,
 o.observed_at,o.valid_until,o.store_id,s.name retailer,o.synthetic,o.conditions,CONCAT('observation:',o.id) offer_key
 FROM current_offers c JOIN price_observations o ON o.id=c.observation_id
 JOIN stores s ON s.id=o.store_id JOIN data_sources d ON d.id=o.source_id
 JOIN products p ON p.id=o.product_id
 LEFT JOIN catalog_price_policy op ON op.source_id=o.source_id JOIN catalog_price_policy defaults ON defaults.source_id='*'
 WHERE c.product_id=o.product_id AND c.store_id=o.store_id AND p.catalog_active=TRUE
 AND o.quarantined=FALSE AND o.amount>0 AND o.currency='HUF' AND o.deposit>=0
 AND o.price_scope='PHYSICAL_STORE' AND o.membership_required=FALSE
 AND o.price_type IN ('REGULAR','PROMOTION') AND COALESCE(TRIM(o.conditions),'')=''
 AND o.availability NOT IN ('OUT_OF_STOCK','CONFIRMED_MISSING') AND o.source_url<>''
 AND o.valid_from<=CURRENT_TIMESTAMP(6) AND o.valid_until>CURRENT_TIMESTAMP(6)
 AND o.observed_at BETWEEN TIMESTAMPADD(HOUR,-COALESCE(op.stale_hours,defaults.stale_hours),CURRENT_TIMESTAMP(6)) AND CURRENT_TIMESTAMP(6)+INTERVAL 60 SECOND
 UNION ALL
 SELECT l.product_id,l.amount,l.currency,0,l.price_scope,l.source_id,l.source_url,
 l.fetched_at,l.valid_until,NULL,CASE WHEN l.source_id='gvh' AND l.conditions LIKE 'Chain minimum for %;%' THEN SUBSTRING_INDEX(SUBSTRING(l.conditions,19),';',1) ELSE d.name END,FALSE,l.conditions,CONCAT('listing:',l.id)
 FROM retail_listings l JOIN data_sources d ON d.id=l.source_id JOIN products p ON p.id=l.product_id
 LEFT JOIN catalog_price_policy lp ON lp.source_id=l.source_id JOIN catalog_price_policy defaults ON defaults.source_id='*'
 WHERE p.catalog_active=TRUE AND l.amount>0 AND l.currency='HUF'
 AND l.price_scope IN ('ONLINE_STORE','RETAIL_CHAIN','PROMOTION_REGION')
 AND l.price_type IN ('REGULAR','PROMOTION')
 AND l.source_url LIKE 'https://%'
 AND l.valid_from<=CURRENT_TIMESTAMP(6) AND l.valid_until>CURRENT_TIMESTAMP(6)
 AND l.fetched_at BETWEEN TIMESTAMPADD(HOUR,-COALESCE(lp.stale_hours,defaults.stale_hours),CURRENT_TIMESTAMP(6)) AND CURRENT_TIMESTAMP(6)+INTERVAL 60 SECOND;
UPDATE products p SET price_eligible=EXISTS(SELECT 1 FROM eligible_product_offers e WHERE e.product_id=p.id);

CREATE TABLE twin_learning_jobs (
 user_id BIGINT PRIMARY KEY, target_version BIGINT NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
 attempts INT NOT NULL DEFAULT 0, available_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), error_reason VARCHAR(200),
 FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE TABLE twin_semantic_profiles (
 user_id BIGINT PRIMARY KEY, twin_version BIGINT NOT NULL, provider VARCHAR(120) NOT NULL,
 summary VARCHAR(1000) NOT NULL, patterns LONGTEXT NOT NULL, evidence_receipt_ids LONGTEXT NOT NULL,
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE TABLE twin_association_overrides (
 user_id BIGINT NOT NULL,intent VARCHAR(100) NOT NULL,product_id BIGINT NOT NULL,blocked BOOLEAN NOT NULL DEFAULT FALSE,
 PRIMARY KEY(user_id,intent,product_id), FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 FOREIGN KEY(product_id) REFERENCES products(id)
);
CREATE TABLE twin_brand_preferences (
 user_id BIGINT NOT NULL,category_id VARCHAR(40) NOT NULL,brand_id BIGINT NOT NULL,
 PRIMARY KEY(user_id,category_id), FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 FOREIGN KEY(category_id) REFERENCES product_categories(id),FOREIGN KEY(brand_id) REFERENCES brands(id)
);
CREATE TABLE twin_store_favorites (
 user_id BIGINT NOT NULL,store_id BIGINT NOT NULL,PRIMARY KEY(user_id,store_id),
 FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,FOREIGN KEY(store_id) REFERENCES stores(id)
);
ALTER TABLE catalog_crawl_pages ADD COLUMN depth INT NOT NULL DEFAULT 0;
CREATE TABLE catalog_crawl_executions (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,crawl_id BIGINT NOT NULL,source_id VARCHAR(60) NOT NULL,
 started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),finished_at TIMESTAMP(6),
 stop_reason VARCHAR(40),pages INT NOT NULL DEFAULT 0,requests INT NOT NULL DEFAULT 0,
 unique_products INT NOT NULL DEFAULT 0,duplicate_pages INT NOT NULL DEFAULT 0,
 FOREIGN KEY(crawl_id) REFERENCES catalog_crawls(id),FOREIGN KEY(source_id) REFERENCES data_sources(id)
);

CREATE TABLE catalog_crawl_leases(source_id VARCHAR(60) PRIMARY KEY,owner VARCHAR(80) NOT NULL,expires_at TIMESTAMP(6) NOT NULL,FOREIGN KEY(source_id) REFERENCES data_sources(id));
