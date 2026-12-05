CREATE TABLE catalog_crawl_stream_products (
 crawl_id BIGINT NOT NULL, stream_hash CHAR(64) NOT NULL, external_id VARCHAR(120) NOT NULL,
 PRIMARY KEY(crawl_id,stream_hash,external_id), FOREIGN KEY(crawl_id) REFERENCES catalog_crawls(id)
);
-- Earlier in-progress GVH pages lack per-category identity evidence. Revisit them once;
-- existing product IDs and observations remain intact, and later resumes keep their frontier.
UPDATE catalog_crawl_pages p JOIN catalog_crawls c ON c.id=p.crawl_id
 SET p.state='PENDING' WHERE c.source_id='gvh' AND c.status<>'COMPLETE';
