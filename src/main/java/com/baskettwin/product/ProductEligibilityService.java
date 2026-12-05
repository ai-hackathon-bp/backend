package com.baskettwin.product;

import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Price evidence is checked at read time, even when a cached flag or match exists. */
@Service
public class ProductEligibilityService {
  public static final String FILTER =
      "p.catalog_active=TRUE AND EXISTS(SELECT 1 FROM eligible_product_offers eligible WHERE"
          + " eligible.product_id=p.id)";
  private final Db db;

  @org.springframework.beans.factory.annotation.Value("${app.stale-hours:48}")
  private int staleHours = 48;

  @org.springframework.beans.factory.annotation.Value("${app.source-stale-hours:}")
  private String overrides = "";

  @org.springframework.beans.factory.annotation.Autowired
  private org.springframework.transaction.support.TransactionTemplate tx;

  @jakarta.annotation.PostConstruct
  public void configure() {
    tx.executeWithoutResult(
        status -> {
          db.update("DELETE FROM catalog_price_policy WHERE source_id<>'*'");
          Db.require(staleHours >= 1 && staleHours <= 8760, "Invalid freshness policy");
          db.update(
              "INSERT INTO catalog_price_policy VALUES('*',?) ON DUPLICATE KEY UPDATE"
                  + " stale_hours=VALUES(stale_hours)",
              staleHours);
          for (String entry : overrides.split(",")) {
            if (entry.isBlank()) continue;
            String[] parts = entry.trim().split("=");
            Db.require(parts.length == 2, "Invalid freshness override");
            int hours = Integer.parseInt(parts[1]);
            Db.require(hours >= 1 && hours <= 8760, "Invalid freshness override");
            db.update(
                "INSERT INTO catalog_price_policy VALUES(?,?) ON DUPLICATE KEY UPDATE"
                    + " stale_hours=VALUES(stale_hours)",
                parts[0],
                hours);
          }
        });
  }

  public ProductEligibilityService(Db db) {
    this.db = db;
  }

  public boolean eligible(long product) {
    return !db.rows(
            "SELECT product_id FROM eligible_product_offers WHERE product_id=? LIMIT 1", product)
        .isEmpty();
  }

  public Map<String, Object> offer(long product) {
    var rows =
        db.rows(
            "SELECT * FROM eligible_product_offers WHERE product_id=? ORDER BY"
                + " amount+deposit,observed_at DESC,offer_key LIMIT 1",
            product);
    if (rows.isEmpty()) return null;
    var result = rows.getFirst();
    result.put("comparisonEligible", "PHYSICAL_STORE".equals(result.get("priceScope")));
    return result;
  }

  public Map<Long, Map<String, Object>> offers(Collection<Long> ids) {
    var result = new HashMap<Long, Map<String, Object>>();
    if (ids.isEmpty()) return result;
    for (var row :
        db.rows(
            "SELECT * FROM (SELECT e.*,ROW_NUMBER() OVER(PARTITION BY product_id ORDER BY"
                + " amount+deposit,observed_at DESC,offer_key) offer_rank FROM"
                + " eligible_product_offers e WHERE product_id IN ("
                + String.join(",", Collections.nCopies(ids.size(), "?"))
                + ")) x WHERE offer_rank=1",
            ids.toArray())) {
      row.put("comparisonEligible", "PHYSICAL_STORE".equals(row.get("priceScope")));
      result.put(Db.id(row, "productId"), row);
    }
    return result;
  }

  public List<Map<String, Object>> decorateAll(List<Map<String, Object>> products) {
    var offers = offers(products.stream().map(p -> Db.id(p, "id")).distinct().toList());
    for (var p : products) {
      var offer = offers.get(Db.id(p, "id"));
      p.put("currentOffer", offer);
      p.put("purchasable", offer != null);
    }
    return products;
  }

  public Map<String, Object> decorate(Map<String, Object> product) {
    var offer = offer(Db.id(product, "id"));
    product.put("currentOffer", offer);
    product.put("purchasable", offer != null);
    return product;
  }

  @Scheduled(fixedDelay = 60000)
  @Transactional
  public Map<String, Object> validateCatalog() {
    db.update(
        "UPDATE products p SET price_eligible=EXISTS(SELECT 1 FROM eligible_product_offers e WHERE"
            + " e.product_id=p.id)");
    return report();
  }

  public Map<String, Object> report() {
    return db.one(
        "SELECT (SELECT COUNT(*) FROM products) totalProducts,(SELECT COUNT(DISTINCT product_id)"
            + " FROM eligible_product_offers) activePricedProducts,(SELECT COUNT(DISTINCT"
            + " product_id) FROM eligible_product_offers WHERE synthetic=FALSE)"
            + " activeRealPricedProducts,(SELECT COUNT(*) FROM products p WHERE NOT EXISTS(SELECT 1"
            + " FROM eligible_product_offers e WHERE e.product_id=p.id))"
            + " quarantinedProducts,(SELECT COUNT(*) FROM price_observations WHERE"
            + " quarantined=TRUE) quarantinedObservations,(SELECT COALESCE(SUM(rejected_count),0)"
            + " FROM catalog_validation_events) rejectedInvalidPrices,(SELECT"
            + " COUNT(*)-COUNT(DISTINCT CONCAT(source_id,':',external_id)) FROM"
            + " external_product_mappings) duplicateIdentities,(SELECT COUNT(*) FROM products p"
            + " WHERE price_eligible=TRUE AND NOT EXISTS(SELECT 1 FROM eligible_product_offers e"
            + " WHERE e.product_id=p.id)) remainingActivationIssues");
  }
}
