-- GVH unitTitle identifies the unit sold/priced: csomag is a fixed pack, not a weighed SKU.
-- Correct only products whose mapped GVH observations consistently identify a packaged unit.
CREATE TEMPORARY TABLE gvh_packaged_basis AS
SELECT p.id FROM products p JOIN external_product_mappings m ON m.product_id=p.id AND m.source_id='gvh'
WHERE p.variable_weight=TRUE AND p.merged_into_product_id IS NULL AND JSON_VALID(m.raw_data)
GROUP BY p.id
HAVING MIN(CASE WHEN LOWER(JSON_UNQUOTE(JSON_EXTRACT(m.raw_data,'$.unitTitle'))) IN ('db','csomag','darab','üveg','doboz','tálca') THEN 1 ELSE 0 END)=1;
DELETE k FROM canonical_identity_keys k JOIN gvh_packaged_basis f ON f.id=k.product_id;
UPDATE products p JOIN gvh_packaged_basis f ON f.id=p.id
SET p.variable_weight=FALSE,p.identity_key=NULL,p.identity_version=p.identity_version+1,p.updated_at=CURRENT_TIMESTAMP(6);
DROP TEMPORARY TABLE gvh_packaged_basis;
UPDATE catalog_revision SET version=version+1 WHERE id=1;
