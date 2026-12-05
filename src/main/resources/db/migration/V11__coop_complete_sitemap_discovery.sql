-- Revisit discovery once: earlier in-progress versions excluded mixed-case and /spd/ URLs.
-- No collected products or prices are deleted.
UPDATE catalog_crawl_pages p JOIN catalog_crawls c ON c.id=p.crawl_id
 SET p.state='PENDING' WHERE c.source_id='coop-online' AND c.status<>'COMPLETE' AND p.kind IN ('SITEMAP','COOP');
