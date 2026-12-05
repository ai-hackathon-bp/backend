ALTER TABLE products ADD COLUMN variable_weight BOOLEAN NOT NULL DEFAULT FALSE;
CREATE TABLE retail_listings (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  source_id VARCHAR(60) NOT NULL,
  external_id VARCHAR(120) NOT NULL,
  name VARCHAR(300) NOT NULL,
  product_id BIGINT,
  amount DECIMAL(12,2) NOT NULL,
  currency CHAR(3) NOT NULL DEFAULT 'HUF',
  price_type VARCHAR(30) NOT NULL,
  price_scope VARCHAR(30) NOT NULL,
  package_label VARCHAR(200),
  source_url VARCHAR(1000) NOT NULL,
  valid_from TIMESTAMP(6) NOT NULL,
  valid_until TIMESTAMP(6) NOT NULL,
  fetched_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  conditions VARCHAR(500),
  UNIQUE(source_id,external_id),
  FOREIGN KEY(source_id) REFERENCES data_sources(id),
  FOREIGN KEY(product_id) REFERENCES products(id),
  INDEX ix_retail_listing_source(source_id,fetched_at),
  CHECK(amount>0)
);
CREATE TABLE live_refresh_jobs (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  source_id VARCHAR(60) NOT NULL,
  sample BOOLEAN NOT NULL,
  status VARCHAR(20) NOT NULL,
  started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  finished_at TIMESTAMP(6),
  result LONGTEXT,
  error_reason VARCHAR(1000)
);
CREATE TABLE source_documents (
  source_id VARCHAR(60) NOT NULL,
  url_hash CHAR(64) NOT NULL,
  url VARCHAR(1000) NOT NULL,
  title VARCHAR(300) NOT NULL,
  fetched_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY(source_id,url_hash),
  FOREIGN KEY(source_id) REFERENCES data_sources(id)
);
UPDATE data_sources SET name='GVH Árfigyelő',license='Public daily consumer data; attribute GVH and retailer',blocker=NULL WHERE id='gvh';
UPDATE data_sources SET scope='PROMOTION_REGION',license='Retailer public promotional offers',blocker=NULL WHERE id IN ('lidl','penny');
UPDATE data_sources SET scope='ONLINE_STORE',license='Retailer public webshop prices',blocker=NULL WHERE id='auchan';
UPDATE data_sources SET scope='DOCUMENT_DISCOVERY',blocker='Flyer links collected; PDF prices require reviewed structured extraction' WHERE id='spar';
UPDATE data_sources SET blocker='Public catalogue redirects to registration; B2B API requires provider access. Use an authorized CSV/JSON export.' WHERE id='cashmap';
UPDATE data_sources SET blocker='Product/catalogue requests returned HTTP 403 during verification; no authenticated scraping or challenge bypass.' WHERE id IN ('kifli','tesco','aldi');
INSERT INTO data_sources(id,name,scope,source_url,license) VALUES
 ('coop-online','Coop Online','ONLINE_STORE','https://www.cooponline.hu/','Public webshop offers; not physical Coop store prices'),
 ('groby','GRoby','ONLINE_STORE','https://www.groby.hu/','Public webshop offers; delivery and location conditions apply');
