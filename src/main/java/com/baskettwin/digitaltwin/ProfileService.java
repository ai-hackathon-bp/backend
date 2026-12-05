package com.baskettwin.digitaltwin;

import com.baskettwin.common.Db;
import com.baskettwin.product.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class ProfileService {
  private final Db db;
  private final ProductEligibilityService eligibility;
  private final ObjectMapper json;

  public ProfileService(Db db, ProductEligibilityService eligibility, ObjectMapper json) {
    this.db = db;
    this.eligibility = eligibility;
    this.json = json;
  }

  public List<Map<String, Object>> favorites(long user) {
    var products =
        db.rows(
            CatalogService.PRODUCTS
                + " WHERE p.id IN(SELECT product_id FROM twin_preferences WHERE user_id=?) ORDER BY"
                + " (SELECT MAX(source='EXPLICIT') FROM twin_preferences t WHERE t.user_id=? AND"
                + " t.product_id=p.id) DESC,(SELECT MAX(score) FROM twin_preferences t WHERE"
                + " t.user_id=? AND t.product_id=p.id) DESC LIMIT 24",
            user,
            user,
            user);
    for (var p : products) {
      long id = Db.id(p, "id");
      eligibility.decorate(p);
      p.putAll(
          db.one(
              "SELECT COUNT(DISTINCT e.receipt_id) purchase_count,MAX(e.purchased_at) last_purchase"
                  + " FROM purchase_events e JOIN receipts r ON r.id=e.receipt_id JOIN"
                  + " digital_twins t ON t.user_id=e.user_id WHERE e.user_id=? AND e.product_id=?"
                  + " AND (t.reset_at IS NULL OR r.confirmed_at>t.reset_at)",
              user,
              id));
      p.put(
          "explicit",
          !db.rows(
                  "SELECT id FROM twin_preferences WHERE user_id=? AND product_id=? AND"
                      + " source='EXPLICIT'",
                  user,
                  id)
              .isEmpty());
    }
    return products;
  }

  public List<Map<String, Object>> stores(long user) {
    var result =
        new ArrayList<>(
            db.rows(
                "SELECT r.store_id,MIN(r.store_name) name,COUNT(*)"
                    + " purchase_count,MAX(r.purchased_at) last_purchase FROM receipts r JOIN"
                    + " digital_twins t ON t.user_id=r.user_id WHERE r.user_id=? AND"
                    + " r.status='CONFIRMED' AND (t.reset_at IS NULL OR r.confirmed_at>t.reset_at)"
                    + " GROUP BY r.store_id,IF(r.store_id IS NULL,r.store_name,'') ORDER BY"
                    + " purchase_count DESC LIMIT 12",
                user));
    var explicit =
        db.rows(
            "SELECT s.id store_id,s.name FROM twin_store_favorites f JOIN stores s ON"
                + " s.id=f.store_id WHERE f.user_id=?",
            user);
    for (var store : explicit) {
      var found =
          result.stream()
              .filter(s -> Objects.equals(s.get("storeId"), store.get("storeId")))
              .findFirst();
      if (found.isPresent()) found.get().put("explicit", true);
      else {
        store.put("explicit", true);
        store.put("purchaseCount", 0);
        result.add(store);
      }
    }
    return result;
  }

  public List<Map<String, Object>> associations(long user) {
    var result =
        new ArrayList<>(
            db.rows(
                "SELECT a.intent,a.product_id,p.name"
                    + " product_name,a.observations,'CONFIRMED_HISTORY' source FROM"
                    + " user_intent_aliases a JOIN products p ON p.id=a.product_id WHERE"
                    + " a.user_id=? AND NOT EXISTS(SELECT 1 FROM twin_association_overrides o WHERE"
                    + " o.user_id=a.user_id AND o.intent=a.intent AND o.product_id=a.product_id)",
                user));
    var profiles =
        db.rows(
            "SELECT s.patterns FROM twin_semantic_profiles s JOIN digital_twins t ON"
                + " t.user_id=s.user_id AND t.version=s.twin_version WHERE s.user_id=?",
            user);
    if (!profiles.isEmpty())
      try {
        for (var p : json.readTree(Db.str(profiles.getFirst(), "patterns"))) {
          if ("ACCEPTED_ALTERNATIVE".equals(p.path("kind").asText())) continue;
          long product = p.path("productId").asLong();
          String intent = p.path("intent").asText();
          if (db.rows(
                      "SELECT product_id FROM twin_association_overrides WHERE user_id=? AND"
                          + " intent=? AND product_id=?",
                      user,
                      intent,
                      product)
                  .isEmpty()
              && result.stream()
                  .noneMatch(
                      r -> intent.equals(r.get("intent")) && Db.id(r, "productId") == product))
            result.add(
                new LinkedHashMap<>(
                    Map.of(
                        "intent",
                        intent,
                        "productId",
                        product,
                        "productName",
                        p.path("productName").asText(),
                        "observations",
                        p.path("observationCount").asInt(),
                        "source",
                        "SEMANTIC_AI",
                        "strength",
                        p.path("strength").asText())));
        }
      } catch (Exception ignored) {
      }
    result.addAll(
        db.rows(
            "SELECT o.intent,o.product_id,p.name product_name,0 observations,'EXPLICIT' source FROM"
                + " twin_association_overrides o JOIN products p ON p.id=o.product_id WHERE"
                + " o.user_id=? AND o.blocked=FALSE",
            user));
    return result;
  }

  public void enrich(long user, Map<String, Object> profile) {
    var favorites = favorites(user);
    profile.put(
        "favoriteProducts",
        favorites.stream().filter(p -> Boolean.TRUE.equals(p.get("purchasable"))).toList());
    profile.put(
        "historicalProducts",
        favorites.stream().filter(p -> !Boolean.TRUE.equals(p.get("purchasable"))).toList());
    profile.put("favoriteStores", stores(user));
    profile.put("associations", associations(user));
    var semantic =
        db.rows(
            "SELECT s.* FROM twin_semantic_profiles s JOIN digital_twins t ON t.user_id=s.user_id"
                + " AND t.version=s.twin_version WHERE s.user_id=?",
            user);
    profile.put("semantic", semantic.isEmpty() ? null : semantic.getFirst());
    var jobs = db.rows("SELECT status,error_reason FROM twin_learning_jobs WHERE user_id=?", user);
    profile.put("learning", jobs.isEmpty() ? Map.of("status", "NO_EVIDENCE") : jobs.getFirst());
    profile.put(
        "brandPreferences",
        db.rows(
            "SELECT f.category_id,f.brand_id,b.name brand FROM twin_brand_preferences f JOIN brands"
                + " b ON b.id=f.brand_id WHERE f.user_id=?",
            user));
    profile.put(
        "observedPatterns",
        db.rows(
            "SELECT e.category_id,b.name"
                + " brand,p.dietary_tags,p.package_amount,p.package_unit,COUNT(DISTINCT"
                + " e.receipt_id) receipts,SUM(e.amount) spending,MIN(e.amount/e.quantity)"
                + " lowest_paid,MAX(e.amount/e.quantity) highest_paid,SUM(m.status='SUBSTITUTION')"
                + " accepted_substitutions FROM purchase_events e JOIN products p ON"
                + " p.id=e.product_id JOIN brands b ON b.id=p.brand_id JOIN receipts r ON"
                + " r.id=e.receipt_id JOIN receipt_item_matches m ON"
                + " m.receipt_item_id=e.receipt_item_id JOIN digital_twins t ON t.user_id=e.user_id"
                + " WHERE e.user_id=? AND (t.reset_at IS NULL OR r.confirmed_at>t.reset_at) GROUP"
                + " BY e.category_id,b.name,p.dietary_tags,p.package_amount,p.package_unit ORDER BY"
                + " receipts DESC LIMIT 30",
            user));
    profile.put(
        "coPurchases",
        db.rows(
            "SELECT a.product_id,b.product_id paired_product_id,COUNT(DISTINCT a.receipt_id)"
                + " receipts FROM purchase_events a JOIN purchase_events b ON"
                + " b.receipt_id=a.receipt_id AND a.product_id<b.product_id JOIN receipts r ON"
                + " r.id=a.receipt_id JOIN digital_twins t ON t.user_id=a.user_id WHERE a.user_id=?"
                + " AND (t.reset_at IS NULL OR r.confirmed_at>t.reset_at) GROUP BY"
                + " a.product_id,b.product_id HAVING COUNT(DISTINCT a.receipt_id)>=2 ORDER BY"
                + " receipts DESC LIMIT 10",
            user));
  }
}
