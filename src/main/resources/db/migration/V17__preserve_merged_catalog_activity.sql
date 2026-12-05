-- Restricted-circulation barcodes are useful source metadata, but never global GTIN proof.
UPDATE external_product_mappings SET verified_gtin=NULL
WHERE (CASE WHEN LEFT(verified_gtin,6)='000000' THEN SUBSTRING(verified_gtin,7,3) ELSE SUBSTRING(verified_gtin,2,3) END) BETWEEN '020' AND '029'
   OR (CASE WHEN LEFT(verified_gtin,6)='000000' THEN SUBSTRING(verified_gtin,7,3) ELSE SUBSTRING(verified_gtin,2,3) END) BETWEEN '040' AND '049'
   OR (CASE WHEN LEFT(verified_gtin,6)='000000' THEN SUBSTRING(verified_gtin,7,3) ELSE SUBSTRING(verified_gtin,2,3) END) BETWEEN '200' AND '299';
UPDATE product_identifiers SET verified=FALSE
WHERE (CASE WHEN LEFT(value,6)='000000' THEN SUBSTRING(value,7,3) ELSE SUBSTRING(value,2,3) END) BETWEEN '020' AND '029'
   OR (CASE WHEN LEFT(value,6)='000000' THEN SUBSTRING(value,7,3) ELSE SUBSTRING(value,2,3) END) BETWEEN '040' AND '049'
   OR (CASE WHEN LEFT(value,6)='000000' THEN SUBSTRING(value,7,3) ELSE SUBSTRING(value,2,3) END) BETWEEN '200' AND '299';

-- A canonical row may predate an active retailer duplicate. Restore only audited activity,
-- following redirects to the final canonical row; never reactivate duplicate rows.
UPDATE products p
JOIN (
  WITH RECURSIVE active_identity(id) AS (
    SELECT DISTINCT canonical_id FROM catalog_merge_audit
    WHERE JSON_EXTRACT(reference_snapshot,'$.duplicate.catalogActive') IN (TRUE,1)
    UNION DISTINCT
    SELECT p.merged_into_product_id FROM active_identity a JOIN products p ON p.id=a.id
    WHERE p.merged_into_product_id IS NOT NULL
  )
  SELECT id FROM active_identity
) a ON a.id=p.id
SET p.catalog_active=TRUE,p.identity_version=p.identity_version+1,p.updated_at=CURRENT_TIMESTAMP(6)
WHERE p.merged_into_product_id IS NULL AND p.catalog_active=FALSE;
UPDATE products p SET price_eligible=EXISTS(SELECT 1 FROM eligible_product_offers e WHERE e.product_id=p.id)
WHERE p.merged_into_product_id IS NULL AND p.id IN (SELECT canonical_id FROM catalog_merge_audit);
UPDATE catalog_revision SET version=version+1 WHERE id=1;
