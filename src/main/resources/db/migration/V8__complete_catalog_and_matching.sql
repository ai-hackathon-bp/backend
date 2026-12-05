ALTER TABLE products ADD COLUMN package_known BOOLEAN NOT NULL DEFAULT TRUE;
CREATE TABLE catalog_crawls (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, source_id VARCHAR(60) NOT NULL,
 status VARCHAR(30) NOT NULL DEFAULT 'RUNNING', started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 finished_at TIMESTAMP(6), updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 error_reason VARCHAR(1000), FOREIGN KEY(source_id) REFERENCES data_sources(id), INDEX(source_id,id)
);
CREATE TABLE catalog_crawl_pages (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, crawl_id BIGINT NOT NULL, url_hash CHAR(64) NOT NULL,
 url VARCHAR(2000) NOT NULL, kind VARCHAR(30) NOT NULL, state VARCHAR(20) NOT NULL DEFAULT 'PENDING',
 attempts INT NOT NULL DEFAULT 0, records INT NOT NULL DEFAULT 0, expected_total INT,
 content_hash CHAR(64), error_reason VARCHAR(1000), updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE(crawl_id,url_hash), FOREIGN KEY(crawl_id) REFERENCES catalog_crawls(id), INDEX(crawl_id,state,kind,id)
);
CREATE TABLE catalog_crawl_products (
 crawl_id BIGINT NOT NULL, external_id VARCHAR(120) NOT NULL, product_id BIGINT NOT NULL,
 PRIMARY KEY(crawl_id,external_id), FOREIGN KEY(crawl_id) REFERENCES catalog_crawls(id), FOREIGN KEY(product_id) REFERENCES products(id)
);
CREATE TABLE shop_quote_checks (
 product_id BIGINT NOT NULL, shops_hash CHAR(64) NOT NULL, checked_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 PRIMARY KEY(product_id,shops_hash), FOREIGN KEY(product_id) REFERENCES products(id)
);
ALTER TABLE shopping_list_items ADD COLUMN matching_provider VARCHAR(120), ADD COLUMN matching_context LONGTEXT;
