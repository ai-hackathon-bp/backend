-- Quarantine provisional pre-namespace Auchan identities. Customer references remain intact.
-- Canonical imports now use external_product_mappings.external_id='sku:<public SKU>'.
UPDATE products p JOIN external_product_mappings m ON m.product_id=p.id
 SET p.catalog_active=FALSE WHERE m.source_id='auchan' AND m.external_id NOT LIKE 'sku:%' AND p.synthetic=FALSE;
DELETE FROM retail_listings WHERE source_id='auchan';
DELETE cp FROM catalog_crawl_products cp JOIN catalog_crawls c ON c.id=cp.crawl_id WHERE c.source_id='auchan' AND c.status<>'COMPLETE';
DELETE sp FROM catalog_crawl_stream_products sp JOIN catalog_crawls c ON c.id=sp.crawl_id WHERE c.source_id='auchan' AND c.status<>'COMPLETE';
UPDATE catalog_crawl_pages p JOIN catalog_crawls c ON c.id=p.crawl_id SET p.state='PENDING' WHERE c.source_id='auchan' AND c.status<>'COMPLETE';
