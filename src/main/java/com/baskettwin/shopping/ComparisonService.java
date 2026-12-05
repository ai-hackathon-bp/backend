package com.baskettwin.shopping;

import com.baskettwin.ai.contract.ShoppingRecommendationProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.common.Db;
import com.baskettwin.pricing.BasketCalculator;
import com.baskettwin.pricing.BasketCalculator.Offer;
import com.baskettwin.store.StoreService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ComparisonService {
  private final Db db;

  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.ingestion.live.ShopQuoteRefresh quoteRefresh;

  @org.springframework.beans.factory.annotation.Autowired
  private org.springframework.transaction.support.TransactionTemplate tx;

  private final ShoppingService shopping;
  private final StoreService stores;
  private final ShoppingRecommendationProvider recommendation;
  private final long staleHours;
  private final Map<String, Long> sourceHours = new HashMap<>();

  public ComparisonService(
      Db db,
      ShoppingService shopping,
      StoreService stores,
      ShoppingRecommendationProvider recommendation,
      @Value("${app.stale-hours}") long staleHours,
      @Value("${app.source-stale-hours:}") String overrides) {
    this.db = db;
    this.shopping = shopping;
    this.stores = stores;
    this.recommendation = recommendation;
    this.staleHours = staleHours;
    for (String entry : overrides.split(",")) {
      if (entry.isBlank()) continue;
      String[] parts = entry.trim().split("=");
      if (parts.length != 2 || Long.parseLong(parts[1]) < 1)
        throw new IllegalArgumentException("Invalid source freshness override");
      sourceHours.put(parts[0], Long.parseLong(parts[1]));
    }
  }

  public Map<String, Object> create(long user, long list, double lat, double lon, double radius) {
    var l = shopping.get(user, list);
    Db.require("RESOLVED".equals(l.get("status")), "Resolve products before comparing");
    stores.nearby(lat, lon, radius);
    long id =
        db.insert(
            "INSERT INTO shopping_comparisons(user_id,list_id,latitude,longitude,radius_km)"
                + " VALUES(?,?,?,?,?)",
            user,
            list,
            lat,
            lon,
            radius);
    return refresh(user, id);
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> get(long user, long id) {
    var c = db.one("SELECT * FROM shopping_comparisons WHERE id=? AND user_id=?", id, user);
    var list = shopping.get(user, Db.id(c, "listId"));
    var items = (List<Map<String, Object>>) list.get("items");
    Db.require(!items.isEmpty(), "Shopping list is empty");
    var nearby =
        stores.nearby(
            ((Number) c.get("latitude")).doubleValue(),
            ((Number) c.get("longitude")).doubleValue(),
            ((Number) c.get("radiusKm")).doubleValue());
    var allOffers =
        db.rows(
            "SELECT o.* FROM current_offers c JOIN price_observations o ON o.id=c.observation_id"
                + " WHERE c.product_id=o.product_id AND c.store_id=o.store_id AND o.amount>0 AND"
                + " o.quarantined=FALSE AND o.currency='HUF' AND c.product_id IN (SELECT product_id"
                + " FROM shopping_list_items WHERE list_id=?)",
            Db.id(c, "listId"));
    var baskets = new ArrayList<Map<String, Object>>();
    Instant now = Instant.now();
    for (var store : nearby) {
      var lines = new ArrayList<Map<String, Object>>();
      BigDecimal known = BigDecimal.ZERO, confirmed = BigDecimal.ZERO, deposits = BigDecimal.ZERO;
      int matched = 0, priced = 0, uncertain = 0, missing = 0, personal = 0;
      for (var item : items) {
        var line = new LinkedHashMap<String, Object>();
        line.put("itemId", item.get("id"));
        line.put("intent", item.get("intent"));
        line.put("rawText", item.get("rawText"));
        line.put("quantity", item.get("quantity"));
        line.put("unit", item.get("unit"));
        line.put("product", item.get("product"));
        line.put("alternatives", item.get("alternatives"));
        line.put("matchConfidence", item.get("confidence"));
        line.put("explanation", item.get("explanation"));
        line.put("unitPrice", null);
        line.put("lineTotal", null);
        line.put("availability", "UNKNOWN");
        line.put("priceStatus", "UNKNOWN");
        line.put("deposit", BigDecimal.ZERO);
        if (item.get("productId") != null) {
          matched++;
          if ("PURCHASE_HISTORY".equals(item.get("matchType"))
              || "EXPLICIT".equals(item.get("matchType"))
              || "LOCAL_AI_PERSONALIZED".equals(item.get("matchType"))
              || "CLOUD_AI_PERSONALIZED".equals(item.get("matchType"))) personal++;
          var p = (Map<String, Object>) item.get("product");
          if (p.containsKey("packageKnown") && !Db.bool(p, "packageKnown")) {
            line.put("priceStatus", "UNKNOWN_PACKAGE");
            lines.add(line);
            uncertain++;
            continue;
          }
          BigDecimal packages;
          try {
            packages =
                BasketCalculator.quantityMultiplier(
                    Db.money(item, "quantity"),
                    Db.str(item, "unit"),
                    Db.money(p, "packageAmount"),
                    Db.str(p, "packageUnit"),
                    ((Number) p.get("multipack")).intValue(),
                    Db.bool(p, "variableWeight"));
          } catch (IllegalArgumentException ex) {
            line.put("priceStatus", "INCOMPATIBLE_UNIT");
            lines.add(line);
            uncertain++;
            continue;
          }
          line.put("packages", packages);
          line.put("variableWeight", Db.bool(p, "variableWeight"));
          var eligible =
              allOffers.stream()
                  .filter(
                      o ->
                          Db.id(o, "storeId") == Db.id(store, "id")
                              && Db.id(o, "productId") == Db.id(item, "productId"))
                  .filter(
                      o ->
                          BasketCalculator.eligible(offer(o), now)
                              && !List.of("LOYALTY", "COUPON", "MULTIBUY")
                                  .contains(Db.str(o, "priceType")))
                  .sorted(
                      Comparator.<Map<String, Object>, Boolean>comparing(
                              o ->
                                  !BasketCalculator.fresh(
                                      offer(o),
                                      now,
                                      sourceHours.getOrDefault(Db.str(o, "sourceId"), staleHours)))
                          .thenComparing(o -> BasketCalculator.lineTotal(offer(o), packages)))
                  .toList();
          if (!eligible.isEmpty()) {
            var data = eligible.getFirst();
            var o = offer(data);
            boolean fresh =
                BasketCalculator.fresh(
                    o, now, sourceHours.getOrDefault(Db.str(data, "sourceId"), staleHours));
            boolean unavailable =
                fresh && o.reliable() && "CONFIRMED_MISSING".equals(o.availability());
            boolean valid = fresh && !unavailable;
            BigDecimal total = BasketCalculator.lineTotal(o, packages);
            BigDecimal deposit = o.deposit().multiply(packages);
            known = known.add(total);
            deposits = deposits.add(deposit);
            if (valid) {
              priced++;
              confirmed = confirmed.add(total);
            } else uncertain++;
            if (unavailable) missing++;
            line.put("unitPrice", o.price());
            line.put("lineTotal", total);
            line.put("deposit", deposit);
            line.put("priceStatus", fresh ? "CURRENT" : "STALE");
            line.put("availability", unavailable ? "CONFIRMED_MISSING" : "UNKNOWN");
            line.put("observedAt", data.get("observedAt"));
            line.put("validUntil", data.get("validUntil"));
            line.put("source", data.get("sourceId"));
            line.put("sourceUrl", data.get("sourceUrl"));
            line.put("synthetic", data.get("synthetic"));
          } else uncertain++;
        } else uncertain++;
        lines.add(line);
      }
      String coverage =
          missing > 0
              ? "CONFIRMED_MISSING"
              : priced == items.size() ? "FULL_MATCH" : "PARTIAL_OR_UNKNOWN";
      var basket = new LinkedHashMap<String, Object>();
      basket.put("store", store);
      basket.put("lines", lines);
      basket.put("coverage", coverage);
      basket.put("total", coverage.equals("FULL_MATCH") ? known : null);
      basket.put("knownSubtotal", known);
      basket.put("confirmedSubtotal", confirmed);
      basket.put("depositTotal", deposits);
      basket.put("matchedItems", matched);
      basket.put("unmatchedItems", items.size() - matched);
      basket.put("uncertainItems", uncertain);
      basket.put("pricedItems", priced);
      basket.put("itemCount", items.size());
      basket.put("preferenceMatches", personal);
      basket.put("coveragePercent", Math.round(priced * 100.0 / items.size()));
      basket.put(
          "stockCertainty",
          missing > 0 ? "Synthetic missing-stock fixture" : "Stock not verified.");
      basket.put(
          "priceFreshness",
          lines.stream().anyMatch(l -> "STALE".equals(l.get("priceStatus")))
              ? "Includes stale observations"
              : priced == items.size()
                  ? "All prices within freshness threshold"
                  : "Some prices unknown");
      baskets.add(basket);
    }
    var prefs =
        db.rows(
            "SELECT chains,ranking FROM shopping_preferences WHERE list_id=?", Db.id(c, "listId"));
    String ranking = prefs.isEmpty() ? "price" : Db.str(prefs.getFirst(), "ranking");
    if (!prefs.isEmpty() && !Db.str(prefs.getFirst(), "chains").isBlank()) {
      var selected = Arrays.asList(Db.str(prefs.getFirst(), "chains").split("\\|"));
      baskets.removeIf(
          b -> !selected.contains(Db.str((Map<String, Object>) b.get("store"), "chain")));
    }
    baskets.sort(
        Comparator.<Map<String, Object>, Boolean>comparing(
                b -> !"FULL_MATCH".equals(b.get("coverage")))
            .thenComparing(
                b ->
                    b.get("total") == null
                        ? new BigDecimal("999999999999999999999")
                        : Db.money(b, "total"))
            .thenComparingDouble(
                b ->
                    ((Number) ((Map<String, Object>) b.get("store")).get("distanceKm"))
                        .doubleValue()));
    var full = baskets.stream().filter(b -> "FULL_MATCH".equals(b.get("coverage"))).toList();
    Map<String, Object> baseline =
        full.stream()
            .filter(b -> Db.id((Map<String, Object>) b.get("store"), "id") == 1)
            .findFirst()
            .orElse(full.isEmpty() ? null : full.getLast());
    BigDecimal savings =
        full.size() > 1
            ? Db.money(baseline, "total")
                .subtract(Db.money(full.getFirst(), "total"))
                .max(BigDecimal.ZERO)
            : null;
    for (var b : baskets)
      b.put(
          "savings",
          full.size() > 1 && "FULL_MATCH".equals(b.get("coverage"))
              ? Db.money(baseline, "total").subtract(Db.money(b, "total")).max(BigDecimal.ZERO)
              : null);
    if (!ranking.equals("price")) {
      double maxPrice =
          full.stream().mapToDouble(b -> Db.money(b, "total").doubleValue()).max().orElse(1);
      double maxDistance =
          baskets.stream()
              .mapToDouble(
                  b ->
                      ((Number) ((Map<String, Object>) b.get("store")).get("distanceKm"))
                          .doubleValue())
              .max()
              .orElse(1);
      baskets.sort(
          Comparator.<Map<String, Object>, Boolean>comparing(
                  b -> !"FULL_MATCH".equals(b.get("coverage")))
              .thenComparingDouble(
                  b -> {
                    double distance =
                        ((Number) ((Map<String, Object>) b.get("store")).get("distanceKm"))
                            .doubleValue();
                    return ranking.equals("nearest")
                        ? distance
                        : distance / Math.max(0.001, maxDistance)
                            + (b.get("total") == null
                                ? 1
                                : Db.money(b, "total").doubleValue() / Math.max(1, maxPrice));
                  }));
    }
    c.put("shoppingList", list);
    c.put("baskets", baskets);
    c.put("bestTotal", full.isEmpty() ? null : full.getFirst().get("total"));
    c.put("savings", savings);
    c.put("baselineStore", baseline == null ? null : baseline.get("store"));
    c.put(
        "recommendation",
        recommendation.recommend(
            new RecommendationInput(
                full.size(),
                full.isEmpty()
                    ? null
                    : Db.id((Map<String, Object>) full.getFirst().get("store"), "id"),
                savings)));
    return c;
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> refresh(long user, long id) {
    var c = db.one("SELECT * FROM shopping_comparisons WHERE id=? AND user_id=?", id, user);
    var list = shopping.get(user, Db.id(c, "listId"));
    var items = (List<Map<String, Object>>) list.get("items");
    var nearby =
        stores.nearby(
            ((Number) c.get("latitude")).doubleValue(),
            ((Number) c.get("longitude")).doubleValue(),
            ((Number) c.get("radiusKm")).doubleValue());
    var warnings =
        quoteRefresh.refresh(
            items.stream()
                .filter(i -> i.get("productId") != null)
                .map(i -> Db.id(i, "productId"))
                .toList(),
            nearby.stream().map(store -> Db.id(store, "id")).toList());
    var result = get(user, id);
    result.put("quoteWarnings", warnings);
    return result;
  }

  private Offer offer(Map<String, Object> o) {
    return new Offer(
        Db.money(o, "amount"),
        Db.money(o, "deposit"),
        ((java.sql.Timestamp) o.get("observedAt")).toInstant(),
        ((java.sql.Timestamp) o.get("validFrom")).toInstant(),
        ((java.sql.Timestamp) o.get("validUntil")).toInstant(),
        Db.bool(o, "membershipRequired"),
        Db.str(o, "conditions"),
        Db.str(o, "priceScope"),
        Db.str(o, "availability"),
        Db.bool(o, "synthetic") || "VERIFIED".equals(o.get("quality")));
  }

  public Map<String, Object> recalculate(long user, long comparison, long item, long product) {
    var c = db.one("SELECT * FROM shopping_comparisons WHERE id=? AND user_id=?", comparison, user);
    long list = Db.id(c, "listId");
    db.one("SELECT id FROM shopping_list_items WHERE id=? AND list_id=?", item, list);
    db.one(
        "SELECT product_id FROM shopping_item_candidates WHERE item_id=? AND product_id=?",
        item,
        product);
    tx.executeWithoutResult(
        status -> {
          db.update(
              "UPDATE shopping_list_items SET product_id=?,explicit_choice=true WHERE id=?",
              product,
              item);
          db.update(
              "UPDATE shopping_lists SET version=version+1 WHERE id=? AND user_id=?", list, user);
        });
    shopping.resolve(user, list);
    return refresh(user, comparison);
  }
}
