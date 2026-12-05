-- A namespace upgrade must also recover a pre-upgrade crawl that completed today.
-- Mark only the latest pre-namespace generation; already-running canonical imports keep progress.
UPDATE catalog_crawls c
 SET c.status='INCOMPLETE',c.finished_at=NULL,c.error_reason='Canonical SKU namespace upgrade pending'
 WHERE c.source_id='auchan' AND c.status='COMPLETE'
 AND c.id IN (SELECT latest FROM (SELECT MAX(id) latest FROM catalog_crawls WHERE source_id='auchan') latest_crawl)
 AND NOT EXISTS (SELECT 1 FROM external_product_mappings m WHERE m.source_id='auchan' AND m.external_id LIKE 'sku:%');
DELETE cp FROM catalog_crawl_products cp JOIN catalog_crawls c ON c.id=cp.crawl_id
 WHERE c.source_id='auchan' AND c.error_reason='Canonical SKU namespace upgrade pending';
DELETE sp FROM catalog_crawl_stream_products sp JOIN catalog_crawls c ON c.id=sp.crawl_id
 WHERE c.source_id='auchan' AND c.error_reason='Canonical SKU namespace upgrade pending';
UPDATE catalog_crawl_pages p JOIN catalog_crawls c ON c.id=p.crawl_id SET p.state='PENDING'
 WHERE c.source_id='auchan' AND c.error_reason='Canonical SKU namespace upgrade pending';
