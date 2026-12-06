package com.baskettwin.shopping;

import com.baskettwin.ai.contract.ShoppingRecommendationProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.common.Db;
import com.baskettwin.store.StoreService;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ComparisonService {
  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.product.CanonicalCatalog canonical;

  private final Db db;
  private final ShoppingService shopping;
  private final StoreService stores;
  private final ShoppingRecommendationProvider recommendation;

  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.ingestion.live.ShopQuoteRefresh quoteRefresh;

  @org.springframework.beans.factory.annotation.Autowired
  private org.springframework.transaction.support.TransactionTemplate tx;

  @org.springframework.beans.factory.annotation.Autowired private StoreBaskets engine;
  @org.springframework.beans.factory.annotation.Autowired private BasketRanking ranking;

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
  }

  public Map<String, Object> create(long user, long list, double lat, double lon, double radius) {
    return createProgressive(user, list, lat, lon, radius, ignored -> {});
  }

  public Map<String, Object> createProgressive(long user, long list, double lat, double lon,
      double radius, java.util.function.Consumer<Map<String, Object>> progress) {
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
    return calculate(user, id, true, progress);
  }

  public Map<String, Object> get(long user, long id) {
    return calculate(user, id, false);
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> calculate(long user, long id, boolean refresh) {
    return calculate(user, id, refresh, ignored -> {});
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> calculate(long user, long id, boolean refresh,
      java.util.function.Consumer<Map<String, Object>> progress) {
    var c = db.one("SELECT * FROM shopping_comparisons WHERE id=? AND user_id=?", id, user);
    var list = shopping.get(user, Db.id(c, "listId"));
    var items = (List<Map<String, Object>>) list.get("items");
    Db.require(!items.isEmpty(), "Shopping list is empty");
    var nearby =
        new ArrayList<>(
            stores.nearby(
                Db.money(c, "latitude").doubleValue(),
                Db.money(c, "longitude").doubleValue(),
                Db.money(c, "radiusKm").doubleValue()));
    var prefs =
        db.rows(
            "SELECT chains,ranking FROM shopping_preferences WHERE list_id=?", Db.id(c, "listId"));
    String mode = prefs.isEmpty() ? "balance" : Db.str(prefs.getFirst(), "ranking");
    if (!prefs.isEmpty() && !Db.str(prefs.getFirst(), "chains").isBlank()) {
      var selected = Arrays.asList(Db.str(prefs.getFirst(), "chains").split("\\|"));
      nearby.removeIf(s -> !selected.contains(Db.str(s, "chain")));
    }
    c.put("shoppingList", list);
    c.put("rankingMode", mode);
    c.put("baskets", List.of());
    progress.accept(new LinkedHashMap<>(c));
    var warnings = new ArrayList<String>();
    var pool = engine.load(items, nearby);
    if (refresh) {
      warnings.addAll(
          quoteRefresh.refresh(
              engine.quoteCandidates(user, items, pool),
              nearby.stream().map(s -> Db.id(s, "id")).toList()));
      pool = engine.load(items, nearby);
    }
    var completed = new ArrayList<Map<String, Object>>();
    var baskets = engine.build(user, id, items, nearby, pool, refresh, warnings, basket -> {
      completed.add(basket);
      // Ranking mutates basket-level fields. Publish independent snapshots, never a live list.
      var ranked = new ArrayList<Map<String, Object>>();
      completed.forEach(b -> ranked.add(new LinkedHashMap<>(b)));
      ranking.rank(ranked, mode);
      var partial = new LinkedHashMap<>(c);
      partial.put("baskets", List.copyOf(ranked));
      partial.put("quoteWarnings", List.copyOf(warnings));
      progress.accept(partial);
    });
    ranking.rank(baskets, mode);
    var full =
        baskets.stream()
            .filter(b -> "FULL_MATCH".equals(b.get("coverage")))
            .sorted(Comparator.comparing(b -> Db.money(b, "total")))
            .toList();
    var baseline = full.isEmpty() ? null : full.getLast();
    var cheapest = full.isEmpty() ? null : full.getFirst();
    for (var b : baskets)
      b.put(
          "savings",
          baseline != null && "FULL_MATCH".equals(b.get("coverage")) && sameProducts(b, baseline)
              ? Db.money(baseline, "total").subtract(Db.money(b, "total")).max(BigDecimal.ZERO)
              : null);
    c.put("shoppingList", list);
    c.put("baskets", baskets);
    c.put("rankingMode", mode);
    c.put("quoteWarnings", warnings);
    c.put("bestTotal", cheapest == null ? null : cheapest.get("total"));
    c.put(
        "bestVerifiedPriceStoreId",
        cheapest == null ? null : ((Map<String, Object>) cheapest.get("store")).get("id"));
    c.put(
        "recommendedStoreId",
        baskets.isEmpty()
            ? null
            : ((Map<String, Object>) baskets.getFirst().get("store")).get("id"));
    c.put("savings", cheapest == null ? null : cheapest.get("savings"));
    c.put("baselineStore", baseline == null ? null : baseline.get("store"));
    c.put(
        "calculation",
        Map.of(
            "candidateProducts",
            pool.products().size(),
            "boundedCandidatesPerIntent",
            256,
            "semanticMaxCalls",
            2,
            "priceEvidenceSeparateFromSemanticCache",
            true));
    c.put(
        "recommendation",
        recommendation.recommend(
            new RecommendationInput(
                full.size(),
                cheapest == null ? null : Db.id((Map<String, Object>) cheapest.get("store"), "id"),
                cheapest == null ? null : (BigDecimal) cheapest.get("savings"))));
    return c;
  }

  @SuppressWarnings("unchecked")
  private boolean sameProducts(Map<String, Object> a, Map<String, Object> b) {
    return ((List<Map<String, Object>>) a.get("lines"))
        .stream()
            .map(l -> l.get("productId"))
            .toList()
            .equals(
                ((List<Map<String, Object>>) b.get("lines"))
                    .stream().map(l -> l.get("productId")).toList());
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> choose(
      long user, long comparison, long store, long item, long product, String action) {
    Db.require(Set.of("ACCEPT", "REJECT").contains(action), "Invalid substitution action");
    var c = get(user, comparison);
    var baskets = (List<Map<String, Object>>) c.get("baskets");
    var basket =
        baskets.stream()
            .filter(b -> Db.id((Map<String, Object>) b.get("store"), "id") == store)
            .findFirst()
            .orElseThrow(
                () ->
                    new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND));
    var line =
        ((List<Map<String, Object>>) basket.get("lines"))
            .stream()
                .filter(l -> Db.id(l, "itemId") == item)
                .findFirst()
                .orElseThrow(
                    () ->
                        new org.springframework.web.server.ResponseStatusException(
                            org.springframework.http.HttpStatus.NOT_FOUND));
    Db.require(
        ((List<Map<String, Object>>) line.get("storeAlternatives"))
            .stream().anyMatch(a -> Db.id(a, "productId") == product),
        "Product is not an eligible store alternative");
    tx.executeWithoutResult(
        status -> {
          db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
          long selectedProduct = canonical.canonical(product);
          if (action.equals("ACCEPT"))
            db.update(
                "DELETE FROM comparison_choices WHERE comparison_id=? AND store_id=? AND item_id=?"
                    + " AND action='ACCEPT'",
                comparison,
                store,
                item);
          db.update(
              "INSERT INTO comparison_choices(comparison_id,store_id,item_id,product_id,action)"
                  + " VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE action=VALUES(action)",
              comparison,
              store,
              item,
              selectedProduct,
              action);
        });
    return get(user, comparison);
  }

  /** Legacy preference replacement remains explicit; store choices use choose(). */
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
          db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
          long selectedProduct = canonical.canonical(product);
          db.update(
              "UPDATE shopping_list_items SET"
                  + " product_id=?,explicit_choice=TRUE,substitution_allowed=FALSE WHERE id=?",
              selectedProduct,
              item);
          db.update("UPDATE shopping_lists SET version=version+1 WHERE id=?", list);
        });
    shopping.resolve(user, list);
    return calculate(user, comparison, true);
  }

  public Map<String, Object> refresh(long user, long id) {
    return calculate(user, id, true);
  }
}
