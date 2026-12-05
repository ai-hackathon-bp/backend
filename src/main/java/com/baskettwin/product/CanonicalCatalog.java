package com.baskettwin.product;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.live.LiveCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CanonicalCatalog {
  private final Db db;

  public CanonicalCatalog(Db db) {
    this.db = db;
  }

  public long canonical(long id) {
    for (int hop = 0; hop < 16; hop++) {
      var p = db.one("SELECT id,merged_into_product_id FROM products WHERE id=?", id);
      if (p.get("mergedIntoProductId") == null) return id;
      id = Db.id(p, "mergedIntoProductId");
    }
    throw new IllegalStateException("Canonical product redirect cycle");
  }

  private record BrandName(String display, String normalized) {}

  private volatile List<BrandName> brandCache = List.of();
  private volatile long brandsUntil;

  public String brandName(String name, JsonNode raw) {
    String brand = raw == null ? "" : raw.path("brandName").asText("");
    if (brand.isBlank() && raw != null && raw.path("brand").isTextual())
      brand = raw.path("brand").asText();
    if (ProductIdentity.knownBrand(brand)) return LiveCatalog.cut(brand, 100);
    if (System.currentTimeMillis() > brandsUntil) refreshBrands();
    String normalized = ProductNormalizer.normalize(name) + " ";
    return brandCache.stream()
        .filter(b -> normalized.startsWith(b.normalized() + " "))
        .map(BrandName::display)
        .findFirst()
        .orElse("Not specified by source");
  }

  private synchronized void refreshBrands() {
    if (System.currentTimeMillis() <= brandsUntil) return;
    var known =
        new ArrayList<>(
            List.of(
                "Coca-Cola",
                "Pepsi",
                "Mizo",
                "Sága",
                "Pilos",
                "Milfina",
                "Milbona",
                "Sissy",
                "Tesco",
                "SPAR",
                "S-Budget",
                "Pikok"));
    db.rows("SELECT name FROM brands WHERE name<>'Not specified by source'")
        .forEach(b -> known.add(Db.str(b, "name")));
    brandCache =
        known.stream()
            .filter(ProductIdentity::knownBrand)
            .distinct()
            .sorted(Comparator.comparingInt(String::length).reversed())
            .map(b -> new BrandName(b, ProductNormalizer.normalize(b)))
            .toList();
    brandsUntil = System.currentTimeMillis() + 60000;
  }

  @Transactional
  public long resolve(
      String source,
      String external,
      String name,
      BigDecimal amount,
      String unit,
      int multipack,
      boolean known,
      boolean variable,
      String image,
      JsonNode raw) {
    // Shared lock also serializes maintenance; no duplicate identity races across source
    // collectors.
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
    String category = ProductNormalizer.category(name),
        brand = brandName(name, raw),
        tags = ProductNormalizer.dietaryTags(name);
    db.update("INSERT IGNORE INTO product_categories(id,name) VALUES(?,?)", category, category);
    db.update("INSERT IGNORE INTO brands(name) VALUES(?)", brand);
    long brandId = Db.id(db.one("SELECT id FROM brands WHERE name=?", brand), "id");
    var fields = new HashMap<String, Object>();
    fields.put("name", name);
    fields.put("brand", brand);
    fields.put("categoryId", category);
    fields.put("packageAmount", amount);
    fields.put("packageUnit", unit);
    fields.put("multipack", multipack);
    fields.put("packageKnown", known);
    fields.put("variableWeight", variable);
    fields.put("dietaryTags", tags);
    String key = ProductIdentity.key(fields), gtin = null;
    if (raw != null)
      for (String field : List.of("gtin", "ean", "barcode", "eancode", "gtin13", "gtin14")) {
        gtin = ProductIdentity.verifiedGtin(raw.path(field).asText());
        if (gtin != null) break;
      }
    var mapping =
        db.rows(
            "SELECT product_id FROM external_product_mappings WHERE source_id=? AND external_id=?",
            source,
            external);
    Long id =
        mapping.isEmpty() || mapping.getFirst().get("productId") == null
            ? null
            : canonical(Db.id(mapping.getFirst(), "productId"));
    String method = id == null ? "NEW_IDENTITY" : "SOURCE_MAPPING";
    if (gtin != null) {
      var match =
          db.rows(
              "SELECT product_id FROM product_identifiers WHERE value=? AND verified=TRUE", gtin);
      if (!match.isEmpty()) {
        id = canonical(Db.id(match.getFirst(), "productId"));
        method = "VERIFIED_GTIN";
      }
    }
    if (id == null && key != null) {
      var match =
          db.rows("SELECT product_id FROM canonical_identity_keys WHERE identity_key=?", key);
      if (!match.isEmpty()) {
        long conflicts =
            Db.id(
                db.one(
                    "SELECT COUNT(DISTINCT i.value) n FROM products p JOIN product_identifiers i ON"
                        + " i.product_id=p.id AND i.verified=TRUE WHERE p.identity_key=? AND"
                        + " p.merged_into_product_id IS NULL",
                    key),
                "n");
        if (conflicts <= 1) {
          id = canonical(Db.id(match.getFirst(), "productId"));
          method = "EXACT_ATTRIBUTES";
        } else
          db.update(
              "INSERT INTO product_identity_review(source_id,external_id,reason,raw_data)"
                  + " VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE"
                  + " reason=VALUES(reason),raw_data=VALUES(raw_data)",
              source,
              external,
              "Matching attributes have conflicting verified barcodes; identity deferred",
              raw == null ? "{}" : raw.toString());
      }
    }
    if (id != null) {
      var old =
          db.one(
              "SELECT p.*,b.name brand FROM products p JOIN brands b ON b.id=p.brand_id WHERE"
                  + " p.id=?",
              id);
      boolean packageConflict =
          Db.bool(old, "packageKnown")
              && known
              && (!com.baskettwin.pricing.BasketCalculator.dimension(Db.str(old, "packageUnit"))
                      .equals(com.baskettwin.pricing.BasketCalculator.dimension(unit))
                  || com.baskettwin.pricing.BasketCalculator.base(
                              Db.money(old, "packageAmount"), Db.str(old, "packageUnit"))
                          .compareTo(com.baskettwin.pricing.BasketCalculator.base(amount, unit))
                      != 0
                  || Db.id(old, "multipack") != multipack);
      boolean identityConflict =
          packageConflict
              || key != null
                  && ProductIdentity.key(old) != null
                  && !key.equals(ProductIdentity.key(old))
                  && !method.equals("VERIFIED_GTIN");
      if (method.equals("VERIFIED_GTIN")
          && (ProductIdentity.knownBrand(brand)
                  && ProductIdentity.knownBrand(Db.str(old, "brand"))
                  && !ProductNormalizer.normalize(brand)
                      .equals(ProductNormalizer.normalize(Db.str(old, "brand")))
              || !tags.equals(Db.str(old, "dietaryTags"))
              || !com.baskettwin.shopping.SubstitutionRules.features(fields)
                  .equals(com.baskettwin.shopping.SubstitutionRules.features(old))))
        identityConflict = true;
      if (method.equals("SOURCE_MAPPING")
          && (Db.bool(old, "variableWeight") != variable
              || !ProductIdentity.variant(Db.str(old, "name")).equals(ProductIdentity.variant(name))
                  && ProductIdentity.key(old) == null
              || !Db.str(old, "dietaryTags").equals(tags))) identityConflict = true;
      var verifiedIds =
          db.rows("SELECT value FROM product_identifiers WHERE product_id=? AND verified=TRUE", id);
      if (gtin != null && !verifiedIds.isEmpty()) {
        boolean same = false;
        for (var identifier : verifiedIds) if (gtin.equals(identifier.get("value"))) same = true;
        if (!same) identityConflict = true;
      }
      if (method.equals("VERIFIED_GTIN")
          && (Db.bool(old, "variableWeight") != variable
              || !Db.str(old, "categoryId").equals("other")
                  && !category.equals("other")
                  && !Db.str(old, "categoryId").equals(category))) identityConflict = true;
      if (identityConflict) {
        db.update(
            "INSERT INTO product_identity_review(source_id,external_id,reason,raw_data)"
                + " VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE"
                + " reason=VALUES(reason),raw_data=VALUES(raw_data)",
            source,
            external,
            "Changed source identity: new product created; historical references and prices"
                + " preserved",
            raw == null ? "{}" : raw.toString());
        id = null;
        if (gtin != null
            && !db.rows("SELECT id FROM product_identifiers WHERE value=? AND verified=TRUE", gtin)
                .isEmpty()) gtin = null;
        method = "CHANGED_SOURCE_IDENTITY";
      }
    }
    if (id == null) {
      id =
          db.insert(
              "INSERT INTO"
                  + " products(category_id,brand_id,name,normalized_name,package_amount,package_unit,multipack,package_known,variable_weight,dietary_tags,image_url,identity_key,variant)"
                  + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
              category,
              brandId,
              LiveCatalog.cut(name, 200),
              LiveCatalog.cut(ProductNormalizer.normalize(name), 200),
              amount,
              unit,
              multipack,
              known,
              variable,
              tags,
              LiveCatalog.cut(Objects.toString(image, ""), 1000),
              key,
              LiveCatalog.cut(ProductIdentity.variant(name), 300));
      db.update("UPDATE catalog_revision SET version=version+1 WHERE id=1");
    } else {
      var existing =
          db.one(
              "SELECT p.*,b.name brand FROM products p JOIN brands b ON b.id=p.brand_id WHERE"
                  + " p.id=?",
              id);
      // Do not let a retailer rename or change a shared canonical SKU. Preserve conflicting raw
      // data for review.
      String existingKey = ProductIdentity.key(existing);
      if (key != null && existingKey != null && !key.equals(existingKey)) {
        db.update(
            "INSERT INTO product_identity_review(source_id,external_id,reason,raw_data)"
                + " VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE"
                + " reason=VALUES(reason),raw_data=VALUES(raw_data)",
            source,
            external,
            "Source attributes conflict with canonical identity; existing identity retained",
            raw == null ? "{}" : raw.toString());
      }
      if (existingKey == null
          && (key != null || known && !Db.bool(existing, "packageKnown"))
          && ProductIdentity.variant(Db.str(existing, "name"))
              .equals(ProductIdentity.variant(name))) {
        db.update(
            "UPDATE products SET"
                + " category_id=?,brand_id=?,name=?,package_amount=?,package_unit=?,multipack=?,package_known=?,variable_weight=?,dietary_tags=?,identity_key=?,normalized_name=?,variant=?,identity_version=identity_version+1,updated_at=CURRENT_TIMESTAMP(6)"
                + " WHERE id=?",
            category,
            brandId,
            LiveCatalog.cut(name, 200),
            amount,
            unit,
            multipack,
            known,
            variable,
            tags,
            key,
            LiveCatalog.cut(ProductNormalizer.normalize(name), 200),
            LiveCatalog.cut(ProductIdentity.variant(name), 300),
            id);
        db.update("UPDATE catalog_revision SET version=version+1 WHERE id=1");
      } else key = existingKey;
    }
    if (key != null)
      db.update(
          "INSERT IGNORE INTO canonical_identity_keys(identity_key,product_id) VALUES(?,?)",
          key,
          id);
    if (gtin != null)
      db.update(
          "INSERT IGNORE INTO product_identifiers(product_id,value,kind,verified,source_id)"
              + " VALUES(?,?,'GTIN',TRUE,?)",
          id,
          gtin,
          source);
    if (raw != null && raw.hasNonNull("returnFee")) {
      try {
        var fee = new BigDecimal(raw.path("returnFee").asText());
        if (fee.signum() >= 0 && fee.compareTo(new BigDecimal("1000000")) < 0)
          db.update(
              "UPDATE products SET package_deposit=? WHERE id=? AND (package_deposit IS NULL OR"
                  + " package_deposit=?)",
              fee,
              id,
              fee);
      } catch (NumberFormatException ignored) {
      }
    }
    String privateChain = ProductIdentity.privateChain(brand);
    if (privateChain != null) {
      db.update("INSERT IGNORE INTO retail_chains(name) VALUES(?)", privateChain);
      db.update(
          "UPDATE products SET retailer_specific=TRUE,owning_retail_chain_id=(SELECT id FROM"
              + " retail_chains WHERE name=?) WHERE id=?",
          privateChain,
          id);
    }
    db.update(
        "INSERT INTO"
            + " external_product_mappings(source_id,external_id,product_id,raw_data,identity_method)"
            + " VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE"
            + " product_id=VALUES(product_id),raw_data=VALUES(raw_data),identity_method=VALUES(identity_method),updated_at=CURRENT_TIMESTAMP(6)",
        source,
        external,
        id,
        raw == null ? "{}" : raw.toString(),
        method);
    db.update(
        "UPDATE external_product_mappings SET verified_gtin=? WHERE source_id=? AND external_id=?",
        gtin,
        source,
        external);
    if (!mapping.isEmpty() && mapping.getFirst().get("productId") != null) {
      long previous = canonical(Db.id(mapping.getFirst(), "productId"));
      if (previous != id
          && db.rows(
                  "SELECT id FROM external_product_mappings WHERE source_id=? AND product_id=?"
                      + " LIMIT 1",
                  source,
                  previous)
              .isEmpty()) {
        db.update(
            "DELETE c FROM current_offers c JOIN price_observations o ON o.id=c.observation_id"
                + " WHERE o.source_id=? AND o.product_id=?",
            source,
            previous);
        db.update(
            "UPDATE store_product_presence SET valid_until=CURRENT_TIMESTAMP(6) WHERE source_id=?"
                + " AND product_id=?",
            source,
            previous);
      }
    }
    db.update(
        "INSERT IGNORE INTO product_aliases(product_id,alias,language) VALUES(?,?,'hu')",
        id,
        LiveCatalog.cut(ProductNormalizer.normalize(name), 200));
    return id;
  }
}
