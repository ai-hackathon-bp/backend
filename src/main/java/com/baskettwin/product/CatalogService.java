package com.baskettwin.product;

import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class CatalogService {
  private final Db db;

  @org.springframework.beans.factory.annotation.Value("${app.live.catalog:false}")
  private boolean live;

  public CatalogService(Db db) {
    this.db = db;
  }

  public static final String PRODUCTS =
      "SELECT p.*,b.name brand,(SELECT value FROM product_identifiers WHERE product_id=p.id LIMIT"
          + " 1) barcode FROM products p JOIN brands b ON b.id=p.brand_id ";

  public Map<String, Object> product(long id) {
    return db.one(PRODUCTS + " WHERE p.id=?", id);
  }

  public List<Map<String, Object>> search(String query, int page) {
    Db.require(query.length() <= 100 && page >= 0, "Invalid search");
    return db.rows(
        PRODUCTS
            + " WHERE "
            + (live ? "p.synthetic=false AND " : "")
            + " (p.name LIKE ? OR p.category_id=? OR p.id IN (SELECT product_id FROM"
            + " product_aliases WHERE alias LIKE ?)) ORDER BY p.id LIMIT 50 OFFSET ?",
        "%" + query + "%",
        ProductNormalizer.category(query),
        "%" + query + "%",
        page * 50);
  }

  public List<Candidate> candidates(long user, String category, String intent) {
    var exact =
        db.rows(
            "SELECT product_id FROM product_identifiers i JOIN products p ON p.id=i.product_id"
                + " WHERE value=?"
                + (live ? " AND p.synthetic=false" : ""),
            intent);
    var products =
        exact.isEmpty()
            ? db.rows(
                PRODUCTS
                    + " WHERE "
                    + (live ? "p.synthetic=false AND " : "")
                    + " (p.category_id=? OR p.id IN (SELECT product_id FROM product_aliases"
                    + " WHERE alias=?) OR p.id IN (SELECT product_id FROM user_intent_aliases WHERE"
                    + " user_id=? AND intent=?)) ORDER BY p.id LIMIT 100",
                category,
                intent,
                user,
                intent)
            : List.of(product(Db.id(exact.getFirst(), "productId")));
    var preferences = db.rows("SELECT * FROM twin_preferences WHERE user_id=?", user);
    var rejected =
        db
            .rows(
                "SELECT product_id FROM user_product_feedback WHERE user_id=? AND"
                    + " feedback='REJECTED'",
                user)
            .stream()
            .map(r -> Db.id(r, "productId"))
            .toList();
    var evidence =
        db.rows(
            "SELECT e.product_id,e.receipt_id FROM purchase_events e JOIN receipts r ON"
                + " r.id=e.receipt_id JOIN digital_twins t ON t.user_id=e.user_id WHERE e.user_id=?"
                + " AND (t.reset_at IS NULL OR r.confirmed_at>t.reset_at)",
            user);
    return products.stream()
        .map(
            p -> {
              long id = Db.id(p, "id");
              var prefs = preferences.stream().filter(t -> Db.id(t, "productId") == id).toList();
              double score =
                  prefs.stream()
                      .filter(t -> "INFERRED".equals(t.get("source")))
                      .mapToDouble(t -> ((Number) t.get("score")).doubleValue())
                      .sum();
              int count =
                  prefs.stream()
                      .filter(t -> "INFERRED".equals(t.get("source")))
                      .mapToInt(t -> ((Number) t.get("observationCount")).intValue())
                      .sum();
              return new Candidate(
                  id,
                  Db.str(p, "name"),
                  Db.str(p, "brand"),
                  Db.str(p, "categoryId"),
                  Db.money(p, "packageAmount"),
                  Db.str(p, "packageUnit"),
                  ((Number) p.get("multipack")).intValue(),
                  Db.str(p, "dietaryTags"),
                  score,
                  count,
                  evidence.stream()
                      .filter(e -> Db.id(e, "productId") == id)
                      .map(e -> Db.id(e, "receiptId"))
                      .distinct()
                      .toList(),
                  prefs.stream().anyMatch(t -> "EXPLICIT".equals(t.get("source"))),
                  rejected.contains(id));
            })
        .toList();
  }
}
