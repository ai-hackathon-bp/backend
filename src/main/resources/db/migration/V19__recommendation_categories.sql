-- Search taxonomy only; never merge products or edit prior migrations.
INSERT IGNORE INTO product_categories(id,name) VALUES ('cold-cuts','Cold cuts'),('candy','Christmas confectionery');
CREATE TEMPORARY TABLE recommendation_categories AS
SELECT id,CASE
 WHEN LOWER(name) REGEXP '(keménysajt|kemenysajt|félkeménysajt|felkemenysajt|tömbsajt|tombsajt)' THEN 'cheese'
 WHEN LOWER(name) LIKE '%szaloncukor%' AND LOWER(name) NOT REGEXP '(akasztó|akaszto|csomagoló|csomagolo|dísz|disz|zacskó|zacsko|hook|hanger)' THEN 'candy'
 WHEN category_id='other' AND LOWER(name) REGEXP '(felvágott|felvagott|párizsi|parizsi|sonka|mortadella|szalámi|szalami)' AND LOWER(name) NOT REGEXP '(pizza|szendvics|sandwich|saláta|salata|krém|krem|chips|tészta|teszta|croissant)' THEN 'cold-cuts'
 ELSE category_id END new_category FROM products WHERE merged_into_product_id IS NULL;
DELETE k FROM canonical_identity_keys k JOIN recommendation_categories r ON k.product_id=r.id JOIN products p ON p.id=r.id WHERE p.category_id<>r.new_category;
UPDATE products p JOIN recommendation_categories r ON p.id=r.id
SET p.category_id=r.new_category,p.identity_key=NULL,p.identity_version=p.identity_version+1,p.updated_at=CURRENT_TIMESTAMP(6)
WHERE p.category_id<>r.new_category;
DROP TEMPORARY TABLE recommendation_categories;
-- Re-evaluate old broad requests on the next explicit resolve; retain chosen product IDs/history.
UPDATE shopping_list_items SET category_id='cheese',resolved_twin_version=NULL
WHERE category_id='other' AND LOWER(raw_text) REGEXP '(keménysajt|kemenysajt|félkeménysajt|felkemenysajt)';
UPDATE shopping_list_items SET category_id='cold-cuts',resolved_twin_version=NULL
WHERE category_id='other' AND LOWER(raw_text) REGEXP '(felvágott|felvagott|párizsi|parizsi|sonka|mortadella|szalámi|szalami)'
AND LOWER(raw_text) NOT REGEXP '(pizza|szendvics|sandwich|saláta|salata|krém|krem|chips|tészta|teszta|croissant)';
UPDATE shopping_list_items SET category_id='candy',resolved_twin_version=NULL
WHERE category_id='other' AND LOWER(raw_text) LIKE '%szaloncukor%'
AND LOWER(raw_text) NOT REGEXP '(akasztó|akaszto|csomagoló|csomagolo|dísz|disz|zacskó|zacsko|hook|hanger)';
UPDATE catalog_revision SET version=version+1 WHERE id=1;
