ALTER TABLE products ADD COLUMN catalog_active BOOLEAN NOT NULL DEFAULT TRUE;
-- Auchan's numeric API product ID differs from its public SKU/product-page ID.
-- Keep user references intact, but hide the provisional imported rows until canonical SKU metadata is re-read.
UPDATE products p JOIN external_product_mappings m ON m.product_id=p.id
 SET p.catalog_active=FALSE WHERE m.source_id='auchan' AND p.synthetic=FALSE;
-- Retail listings are a replaceable source cache, not customer receipts or immutable price observations.
DELETE FROM retail_listings WHERE source_id='auchan';
DELETE cp FROM catalog_crawl_products cp JOIN catalog_crawls c ON c.id=cp.crawl_id WHERE c.source_id='auchan' AND c.status<>'COMPLETE';
DELETE sp FROM catalog_crawl_stream_products sp JOIN catalog_crawls c ON c.id=sp.crawl_id WHERE c.source_id='auchan' AND c.status<>'COMPLETE';
UPDATE catalog_crawl_pages p JOIN catalog_crawls c ON c.id=p.crawl_id SET p.state='PENDING' WHERE c.source_id='auchan' AND c.status<>'COMPLETE';
