package com.baskettwin.shopping;

import com.baskettwin.ai.ollama.SubstitutionSemantics;
import com.baskettwin.common.Db;
import com.baskettwin.pricing.*;
import com.baskettwin.product.*;
import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class StoreBaskets {
  private final Db db;
  private final PriceEstimator prices;
  private final SubstitutionSemantics semantics;
  @org.springframework.beans.factory.annotation.Autowired private IntentProductSearch intentSearch;
  @org.springframework.beans.factory.annotation.Autowired private PlanningPriceModel planning;

  @org.springframework.beans.factory.annotation.Value("${app.live.catalog:false}")
  private boolean live;

  public StoreBaskets(Db db, PriceEstimator prices, SubstitutionSemantics semantics) {
    this.db = db;
    this.prices = prices;
    this.semantics = semantics;
  }

  private static String marks(int n) {
    return String.join(",", Collections.nCopies(n, "?"));
  }

  public record Pool(
      List<Map<String, Object>> products,
      Map<Long, Map<String, Object>> byId,
      List<Map<String, Object>> presence,
      List<Map<String, Object>> observations,
      Map<String, Long> policy) {}

  public Pool load(List<Map<String, Object>> items, List<Map<String, Object>> stores) {
    var categories = items.stream().map(i -> Db.str(i, "categoryId")).distinct().toList();
    var preferred =
        items.stream()
            .filter(i -> i.get("productId") != null)
            .map(i -> Db.id(i, "productId"))
            .distinct()
            .toList();
    var shops = stores.stream().map(s -> Db.id(s, "id")).toList();
    if (shops.isEmpty()) return new Pool(List.of(), Map.of(), List.of(), List.of(), Map.of());
    var args = new ArrayList<Object>(shops);
    args.addAll(categories);
    args.addAll(preferred);
    args.addAll(preferred);
    String selected = preferred.isEmpty() ? "FALSE" : "p.id IN (" + marks(preferred.size()) + ")";
    var products =
        db.rows(
            "SELECT * FROM (SELECT p.*,b.name brand,EXISTS(SELECT 1 FROM external_product_mappings"
                + " gm WHERE gm.product_id=p.id AND gm.source_id='gvh') gvh_quoteable,ROW_NUMBER()"
                + " OVER(PARTITION BY p.category_id ORDER BY EXISTS(SELECT 1 FROM"
                + " store_product_presence sp WHERE sp.product_id=p.id AND sp.store_id IN ("
                + marks(shops.size())
                + ") AND sp.valid_until>CURRENT_TIMESTAMP(6)) DESC,p.price_eligible DESC,p.id)"
                + " candidate_rank FROM products p JOIN brands b ON b.id=p.brand_id WHERE"
                + " p.catalog_active=TRUE AND p.merged_into_product_id IS NULL "
                + (live ? " AND p.synthetic=FALSE " : "")
                + " AND (p.category_id IN ("
                + marks(categories.size())
                + ") OR "
                + selected
                + ")) p WHERE candidate_rank<=120 OR "
                + selected,
            args.toArray());
    var localArgs = new ArrayList<Object>(shops);
    localArgs.addAll(categories);
    var local =
        db.rows(
            "SELECT p.*,b.name brand,EXISTS(SELECT 1 FROM external_product_mappings gm WHERE"
                + " gm.product_id=p.id AND gm.source_id='gvh') gvh_quoteable FROM products p JOIN"
                + " brands b ON b.id=p.brand_id WHERE p.catalog_active=TRUE AND"
                + " p.merged_into_product_id IS NULL "
                + (live ? " AND p.synthetic=FALSE " : "")
                + " AND p.id IN (SELECT id FROM (SELECT p.id,ROW_NUMBER() OVER(PARTITION BY"
                + " s.id,p.category_id ORDER BY p.price_eligible DESC,p.id) local_rank FROM"
                + " store_product_presence sp JOIN stores s ON (s.id=sp.store_id OR"
                + " s.chain_id=sp.chain_id) JOIN products p ON p.id=sp.product_id WHERE s.id IN ("
                + marks(shops.size())
                + ") AND p.category_id IN ("
                + marks(categories.size())
                + ") AND sp.valid_until>CURRENT_TIMESTAMP(6)) ranked WHERE local_rank<=120) LIMIT"
                + " 6000",
            localArgs.toArray());
    var combined = new LinkedHashMap<Long, Map<String, Object>>();
    products.forEach(p -> combined.put(Db.id(p, "id"), p));
    local.forEach(p -> combined.putIfAbsent(Db.id(p, "id"), p));
    for (var item : items) {
      intentSearch
          .search(
              Db.str(item, "rawText") + " " + Db.str(item, "intent"), Db.str(item, "categoryId"))
          .forEach(p -> combined.putIfAbsent(Db.id(p, "id"), p));
    }
    products = new ArrayList<>(combined.values());
    var byId = new LinkedHashMap<Long, Map<String, Object>>();
    products.forEach(p -> byId.put(Db.id(p, "id"), p));
    if (products.isEmpty()) return new Pool(products, byId, List.of(), List.of(), Map.of());
    var ids = new ArrayList<Object>(byId.keySet());
    var presence =
        db.rows(
            "SELECT * FROM store_product_presence WHERE product_id IN ("
                + marks(ids.size())
                + ") AND valid_until>CURRENT_TIMESTAMP(6) ORDER BY observed_at DESC,id DESC",
            ids.toArray());
    // Bound historical evidence per product/store; no product/store HTTP or DB calls in basket
    // loops.
    var observations =
        db.rows(
            "SELECT * FROM (SELECT o.*,s.chain_id,c.id IS NOT NULL current,ROW_NUMBER()"
                + " OVER(PARTITION BY o.product_id,o.store_id ORDER BY o.observed_at DESC,o.id"
                + " DESC) history_rank FROM price_observations o JOIN stores s ON s.id=o.store_id"
                + " LEFT JOIN current_offers c ON c.observation_id=o.id AND"
                + " c.product_id=o.product_id AND c.store_id=o.store_id WHERE o.product_id IN ("
                + marks(ids.size())
                + ") AND o.observed_at>CURRENT_TIMESTAMP(6)-INTERVAL 90 DAY) x WHERE"
                + " history_rank<=12",
            ids.toArray());
    // Chain prices require an explicit applicability record. National minima/online listings never
    // qualify.
    var chain =
        db.rows(
            "SELECT l.id,l.product_id,s.id"
                + " store_id,s.chain_id,l.amount,l.currency,l.deposit,l.price_type,'PHYSICAL_STORE'"
                + " price_scope,FALSE membership_required,l.conditions,sp.availability,l.fetched_at"
                + " observed_at,l.valid_from,l.valid_until,l.source_id,l.source_url,'VERIFIED'"
                + " quality,FALSE synthetic,FALSE quarantined,TRUE current,TRUE chain_applied FROM"
                + " store_product_presence sp JOIN retail_listings l ON l.id=sp.listing_id AND"
                + " l.product_id=sp.product_id JOIN stores s ON (s.id=sp.store_id OR"
                + " s.chain_id=sp.chain_id) WHERE sp.product_id IN ("
                + marks(ids.size())
                + ") AND sp.price_applies=TRUE AND sp.reliable=TRUE AND"
                + " sp.valid_until>CURRENT_TIMESTAMP(6) AND sp.scope IN"
                + " ('PHYSICAL_STORE','RETAIL_CHAIN') AND l.price_scope='RETAIL_CHAIN' AND"
                + " l.deposit IS NOT NULL AND COALESCE(l.conditions,'')=''",
            ids.toArray());
    var all = new ArrayList<>(observations);
    all.addAll(chain);
    var policies = new HashMap<String, Long>();
    db.rows("SELECT * FROM catalog_price_policy")
        .forEach(p -> policies.put(Db.str(p, "sourceId"), Db.id(p, "staleHours")));
    return new Pool(products, byId, presence, all, policies);
  }

  public List<Long> quoteCandidates(long user, List<Map<String, Object>> items, Pool pool) {
    var ids = new LinkedHashSet<Long>();
    items.stream()
        .filter(
            i ->
                i.get("productId") != null
                    && pool.byId().containsKey(Db.id(i, "productId"))
                    && Db.bool(pool.byId().get(Db.id(i, "productId")), "gvhQuoteable"))
        .forEach(i -> ids.add(Db.id(i, "productId")));
    var ranked = new ArrayList<List<Map<String, Object>>>();
    for (var item : items) {
      var preferred =
          item.get("productId") == null ? null : pool.byId().get(Db.id(item, "productId"));
      ranked.add(
          pool.products().stream()
              .filter(p -> Db.bool(p, "gvhQuoteable"))
              .filter(p -> SubstitutionRules.match(item, preferred, p, "") != null)
              .sorted(
                  Comparator.comparingInt(
                          (Map<String, Object> p) ->
                              SubstitutionRules.match(item, preferred, p, "").score())
                      .reversed()
                      .thenComparing(
                          Comparator.<Map<String, Object>>comparingDouble(
                                  p ->
                                      ProductIntent.relevance(
                                          Db.str(item, "rawText"),
                                          Db.str(p, "name"),
                                          Db.str(p, "categoryId")))
                              .reversed()))
              .limit(12)
              .toList());
    }
    // Alternate intentions so a large first category cannot consume the entire quote deadline.
    for (int rank = 0; rank < 12; rank++)
      for (var candidates : ranked)
        if (rank < candidates.size()) ids.add(Db.id(candidates.get(rank), "id"));
    return ids.stream().limit(40).toList();
  }

  private record Candidate(
      Map<String, Object> product, SubstitutionRules.Match match, String key) {}

  public List<Map<String, Object>> build(
      long user,
      long comparison,
      List<Map<String, Object>> items,
      List<Map<String, Object>> stores,
      Pool pool,
      boolean fetch,
      List<String> warnings) {
    return build(user, comparison, items, stores, pool, fetch, warnings, ignored -> {});
  }

  public List<Map<String, Object>> build(long user, long comparison,
      List<Map<String, Object>> items, List<Map<String, Object>> stores, Pool pool,
      boolean fetch, List<String> warnings,
      java.util.function.Consumer<Map<String, Object>> progress) {
    long twin = Db.id(db.one("SELECT version FROM digital_twins WHERE user_id=?", user), "version"),
        catalog = Db.id(db.one("SELECT version FROM catalog_revision WHERE id=1"), "version");
    String global =
        Db.str(
            db.one("SELECT dietary_constraints FROM user_settings WHERE user_id=?", user),
            "dietaryConstraints");
    var rejected = new HashSet<Long>();
    db.rows(
            "SELECT product_id FROM user_product_feedback WHERE user_id=? AND feedback='REJECTED'",
            user)
        .forEach(p -> rejected.add(Db.id(p, "productId")));
    var blocked =
        db.rows(
            "SELECT intent,product_id FROM twin_association_overrides WHERE user_id=? AND"
                + " blocked=TRUE",
            user);
    var acceptedHistory =
        db.rows(
            "SELECT e.intent,e.preferred_product_id,e.product_id,COUNT(*) accepted_count FROM"
                + " purchase_events e JOIN receipts r ON r.id=e.receipt_id JOIN digital_twins t ON"
                + " t.user_id=e.user_id WHERE e.user_id=? AND e.contextual_substitution=TRUE AND"
                + " e.substitute_accepted=TRUE AND r.status='CONFIRMED' AND (t.reset_at IS NULL OR"
                + " r.confirmed_at>t.reset_at) GROUP BY"
                + " e.intent,e.preferred_product_id,e.product_id",
            user);
    if (pool.products().size() >= 6000)
      warnings.add(
          "Candidate search reached its safety bound; some store alternatives may remain"
              + " undiscovered.");
    var choices = db.rows("SELECT * FROM comparison_choices WHERE comparison_id=?", comparison);
    var listedByStore = new HashMap<Long, Set<Long>>();
    for (var presence : pool.presence()) {
      for (var store : stores)
        if (Objects.equals(presence.get("storeId"), store.get("id"))
            || presence.get("chainId") != null
                && Objects.equals(presence.get("chainId"), store.get("chainId")))
          listedByStore
              .computeIfAbsent(Db.id(store, "id"), k -> new HashSet<>())
              .add(Db.id(presence, "productId"));
    }
    var matches = new HashMap<Long, List<Candidate>>();
    var pairs = new ArrayList<SubstitutionSemantics.Pair>();
    for (var item : items) {
      var preferred =
          item.get("productId") == null ? null : pool.byId().get(Db.id(item, "productId"));
      var candidates = new ArrayList<Candidate>();
      for (var p : pool.products()) {
        if (rejected.contains(Db.id(p, "id"))
            || blocked.stream()
                .anyMatch(
                    b ->
                        Db.id(b, "productId") == Db.id(p, "id")
                            && ProductNormalizer.normalize(Db.str(b, "intent"))
                                .equals(ProductNormalizer.normalize(Db.str(item, "intent")))))
          continue;
        var match = SubstitutionRules.match(item, preferred, p, global);
        if (match == null) continue;
        String key = semantics.key(user, twin, catalog, item, preferred, p, global);
        candidates.add(new Candidate(p, match, key));
      }
      candidates.sort(
          Comparator.comparingInt((Candidate p) -> p.match().score())
              .reversed()
              .thenComparing(
                  Comparator.<Candidate>comparingDouble(
                          p ->
                              ProductIntent.relevance(
                                  Db.str(item, "rawText"),
                                  Db.str(p.product(), "name"),
                                  Db.str(p.product(), "categoryId")))
                      .reversed())
              .thenComparingLong(p -> Db.id(p.product(), "id")));
      // A bounded intent candidate set is shared by every shop.
      var shortlisted = new LinkedHashMap<Long, Candidate>();
      candidates.stream().limit(12).forEach(p -> shortlisted.put(Db.id(p.product(), "id"), p));
      for (var store : stores)
        candidates.stream()
            .filter(
                p ->
                    listedByStore
                        .getOrDefault(Db.id(store, "id"), Set.of())
                        .contains(Db.id(p.product(), "id")))
            .limit(6)
            .forEach(p -> shortlisted.putIfAbsent(Db.id(p.product(), "id"), p));
      if (shortlisted.size() > 256)
        warnings.add(
            "This intent reached the store-candidate safety bound; narrow the search to review more"
                + " alternatives.");
      candidates = new ArrayList<>(shortlisted.values().stream().limit(256).toList());
      matches.put(Db.id(item, "id"), candidates);
      for (var p : candidates)
        if (p.match().score() < 100)
          pairs.add(
              new SubstitutionSemantics.Pair(
                  p.key(), item, preferred, p.product(), p.match().needsSemantic()));
    }
    if (pairs.stream().map(SubstitutionSemantics.Pair::key).distinct().count() > 48 && fetch)
      warnings.add(
          "Some alternatives still need checking. Only compatible, reviewed suggestions are"
              + " shown.");
    var semantic = new HashMap<String, SubstitutionSemantics.Decision>();
    // Interleave intentions before the shared semantic budget: every item gets a turn.
    var pairGroups = new LinkedHashMap<Long, List<SubstitutionSemantics.Pair>>();
    for (var pair : pairs)
      pairGroups.computeIfAbsent(Db.id(pair.item(), "id"), k -> new ArrayList<>()).add(pair);
    pairs.clear();
    for (int position = 0; position < 256; position++)
      for (var group : pairGroups.values())
        if (position < group.size()) pairs.add(group.get(position));
    try {
      semantic.putAll(semantics.evaluate(user, twin, catalog, pairs, fetch));
    } catch (RuntimeException e) {
      warnings.add(
          "Semantic substitution review unavailable; only deterministic compatible products are"
              + " included.");
      semantic.putAll(semantics.evaluate(user, twin, catalog, pairs, false));
    }
    Instant now = Instant.now();
    var planningContext = planning.load(pool.byId().keySet());
    var baskets = new ArrayList<Map<String, Object>>();
    var observationsByProduct = new HashMap<Long, List<Map<String, Object>>>();
    pool.observations()
        .forEach(
            o ->
                observationsByProduct
                    .computeIfAbsent(Db.id(o, "productId"), k -> new ArrayList<>())
                    .add(o));
    var presenceByProduct = new HashMap<Long, List<Map<String, Object>>>();
    pool.presence()
        .forEach(
            o ->
                presenceByProduct
                    .computeIfAbsent(Db.id(o, "productId"), k -> new ArrayList<>())
                    .add(o));
    for (var store : stores) {
      var lines = new ArrayList<Map<String, Object>>();
      for (var item : items) {
        var preferred =
            item.get("productId") == null ? null : pool.byId().get(Db.id(item, "productId"));
        var alternatives = new ArrayList<Map<String, Object>>();
        for (var candidate : matches.get(Db.id(item, "id"))) {
          var p = candidate.product();
          var decision = semantic.get(candidate.key());
          if (decision != null && !decision.compatible()
              || decision == null && candidate.match().needsSemantic()) continue;
          var itemChoices =
              choices.stream()
                  .filter(
                      c ->
                          Db.id(c, "storeId") == Db.id(store, "id")
                              && Db.id(c, "itemId") == Db.id(item, "id"))
                  .toList();
          if (itemChoices.stream()
              .anyMatch(
                  c -> Db.id(c, "productId") == Db.id(p, "id") && "REJECT".equals(c.get("action"))))
            continue;
          var presence =
              effectivePresence(
                  presenceByProduct.getOrDefault(Db.id(p, "id"), List.of()),
                  store,
                  now,
                  pool.policy());
          boolean missing =
              presence != null
                  && Db.bool(presence, "reliable")
                  && List.of("CONFIRMED_MISSING", "OUT_OF_STOCK")
                      .contains(Db.str(presence, "availability"))
                  && PriceEstimator.time(presence, "observedAt")
                      .isAfter(
                          now.minus(
                              Duration.ofHours(
                                  pool.policy().getOrDefault(Db.str(presence, "sourceId"), 48L))));
          if (missing) continue;
          var quote =
              prices.quote(
                  p,
                  store,
                  observationsByProduct.getOrDefault(Db.id(p, "id"), List.of()),
                  presence,
                  now,
                  pool.policy());
          if (quote == null && PriceEstimator.validListing(presence, now)) {
            var compatibleIds =
                matches.get(Db.id(item, "id")).stream()
                    .filter(
                        a ->
                            a.match().score() >= 75
                                && (semantic.get(a.key()) == null
                                    ? !a.match().needsSemantic()
                                    : semantic.get(a.key()).compatible()))
                    .map(a -> Db.id(a.product(), "id"))
                    .toList();
            quote =
                prices.comparable(
                    p,
                    pool.observations().stream()
                        .filter(o -> compatibleIds.contains(Db.id(o, "productId")))
                        .toList(),
                    pool.byId(),
                    now);
          }
          PlanningPriceModel.Result modeled = null;
          if (quote == null) {
            modeled = planning.estimate(p, store, planningContext, now);
            if (modeled != null) quote = modeled.quote();
          }
          if (quote == null) continue;
          var option = new LinkedHashMap<String, Object>();
          option.put(
              "assortmentUnconfirmed",
              modeled != null && !PriceEstimator.validListing(presence, now));
          option.put("planningEstimate", modeled != null);
          option.put("depositUnconfirmed", modeled != null && modeled.depositUnconfirmed());
          option.put(
              "referenceOfferKeys", modeled == null ? List.of() : modeled.referenceOfferKeys());
          option.put("chainPriceFactor", modeled == null ? null : modeled.chainFactor());
          var packages =
              BasketCalculator.quantityMultiplier(
                  Db.money(item, "quantity"),
                  Db.str(item, "unit"),
                  Db.money(p, "packageAmount"),
                  Db.str(p, "packageUnit"),
                  ((Number) p.get("multipack")).intValue(),
                  Db.bool(p, "variableWeight"));
          option.put("product", p);
          option.put("productId", p.get("id"));
          option.put("packages", packages);
          option.put("unitPrice", quote.amount());
          option.put("deposit", quote.deposit().multiply(packages));
          option.put(
              "lineTotal",
              quote
                  .amount()
                  .add(quote.deposit())
                  .multiply(packages)
                  .setScale(2, RoundingMode.HALF_UP));
          option.put(
              "priceLow",
              quote
                  .low()
                  .add(quote.deposit())
                  .multiply(packages)
                  .setScale(2, RoundingMode.HALF_UP));
          option.put(
              "priceHigh",
              quote
                  .high()
                  .add(quote.deposit())
                  .multiply(packages)
                  .setScale(2, RoundingMode.HALF_UP));
          option.put("priceStatus", quote.status().equals("VERIFIED") ? "CURRENT" : "ESTIMATED");
          option.put("priceType", quote.status());
          option.put("estimateMethod", quote.method());
          option.put("priceConfidence", quote.confidence());
          option.put("evidenceIds", quote.evidenceIds());
          option.put("observedAt", quote.observed());
          option.put("validUntil", quote.validUntil());
          option.put("source", quote.source());
          option.put("sourceUrl", quote.url());
          option.put("synthetic", quote.synthetic());
          option.put("matchType", candidate.match().type());
          option.put("compatibilityScore", candidate.match().score());
          option.put(
              "explanation", decision == null ? candidate.match().reason() : decision.reason());
          option.put(
              "matchingProvider",
              decision == null ? "DETERMINISTIC_COMPATIBILITY" : decision.provider());
          option.put("availability", presence == null ? "UNKNOWN" : presence.get("availability"));
          option.put("listingEvidenceId", presence == null ? null : presence.get("id"));
          option.put(
              "acceptedAlternativeCount",
              acceptedHistory.stream()
                  .filter(
                      e ->
                          Db.id(e, "productId") == Db.id(p, "id")
                              && Objects.equals(e.get("preferredProductId"), item.get("productId"))
                              && ProductNormalizer.normalize(Db.str(e, "intent"))
                                  .equals(ProductNormalizer.normalize(Db.str(item, "intent"))))
                  .mapToLong(e -> Db.id(e, "acceptedCount"))
                  .sum());
          option.put(
              "accepted",
              itemChoices.stream()
                  .anyMatch(
                      c ->
                          Db.id(c, "productId") == Db.id(p, "id")
                              && "ACCEPT".equals(c.get("action"))));
          alternatives.add(option);
        }
        alternatives.sort(
            Comparator.<Map<String, Object>, Boolean>comparing(o -> !Db.bool(o, "accepted"))
                .thenComparing(o -> Db.bool(o, "planningEstimate"))
                .thenComparing(
                    Comparator.comparingInt(
                            (Map<String, Object> o) ->
                                ((Number) o.get("compatibilityScore")).intValue())
                        .reversed())
                .thenComparing(
                    Comparator.comparingLong(
                            (Map<String, Object> o) -> Db.id(o, "acceptedAlternativeCount"))
                        .reversed())
                .thenComparing(o -> !"CURRENT".equals(o.get("priceStatus")))
                .thenComparing(o -> Db.money(o, "lineTotal")));
        var line = new LinkedHashMap<String, Object>();
        line.put("itemId", item.get("id"));
        line.put("intent", item.get("intent"));
        line.put("rawText", item.get("rawText"));
        line.put("quantity", item.get("quantity"));
        line.put("unit", item.get("unit"));
        line.put("preferredProduct", preferred);
        line.put("substitutionAllowed", SubstitutionRules.allowed(item));
        if (!alternatives.isEmpty()) line.putAll(alternatives.getFirst());
        else {
          line.put("product", null);
          line.put("lineTotal", null);
          line.put("unitPrice", null);
          line.put("deposit", BigDecimal.ZERO);
          line.put("priceStatus", "UNKNOWN");
          line.put("priceType", "UNKNOWN");
          line.put("matchType", "MISSING");
          line.put("compatibilityScore", 0);
          line.put("priceConfidence", 0);
          line.put("availability", "UNKNOWN");
          line.put(
              "explanation", "No compatible product with sufficient store and price evidence.");
          if (preferred != null
              && !SubstitutionRules.allowed(item)
              && presenceByProduct.getOrDefault(Db.id(preferred, "id"), List.of()).stream()
                  .anyMatch(
                      sp ->
                          Objects.equals(sp.get("storeId"), store.get("id"))
                              && Db.bool(sp, "reliable")
                              && "CONFIRMED_MISSING".equals(sp.get("availability"))
                              && PriceEstimator.time(sp, "observedAt")
                                  .isAfter(now.minus(Duration.ofHours(48)))))
            line.put("availability", "CONFIRMED_MISSING");
        }
        line.put("storeAlternatives", alternatives.stream().limit(8).toList());
        line.put(
            "alternatives", alternatives.stream().limit(8).map(o -> o.get("product")).toList());
        lines.add(line);
      }
      var basket = summarize(store, lines);
      baskets.add(basket);
      progress.accept(basket);
    }
    return baskets;
  }

  static Map<String, Object> effectivePresence(
      List<Map<String, Object>> input,
      Map<String, Object> store,
      Instant now,
      Map<String, Long> policy) {
    var applicable =
        input.stream()
            .filter(
                sp ->
                    PriceEstimator.time(sp, "validUntil").isAfter(now)
                        && !PriceEstimator.time(sp, "observedAt").isAfter(now.plusSeconds(60)))
            .filter(
                sp ->
                    Objects.equals(sp.get("storeId"), store.get("id"))
                        || sp.get("chainId") != null
                            && Objects.equals(sp.get("chainId"), store.get("chainId")))
            .toList();
    var physical = applicable.stream().filter(sp -> sp.get("storeId") != null).toList();
    var specific = physical.isEmpty() ? applicable : physical;
    var reliable =
        specific.stream()
            .filter(
                sp ->
                    Db.bool(sp, "reliable")
                        && !"UNKNOWN".equals(sp.get("availability"))
                        && PriceEstimator.time(sp, "observedAt")
                            .isAfter(
                                now.minus(
                                    Duration.ofHours(
                                        policy.getOrDefault(Db.str(sp, "sourceId"), 48L)))))
            .max(Comparator.comparing(sp -> PriceEstimator.time(sp, "observedAt")));
    return reliable.orElseGet(
        () ->
            specific.stream()
                .max(Comparator.comparing(sp -> PriceEstimator.time(sp, "observedAt")))
                .orElse(null));
  }

  public static Map<String, Object> summarize(
      Map<String, Object> store, List<Map<String, Object>> lines) {
    var b = new LinkedHashMap<String, Object>();
    b.put("store", store);
    b.put("lines", lines);
    int n = lines.size(), exact = 0, sub = 0, verified = 0, estimated = 0, missing = 0, red = 0;
    double score = 0, reliability = 0;
    BigDecimal v = BigDecimal.ZERO,
        e = BigDecimal.ZERO,
        low = BigDecimal.ZERO,
        high = BigDecimal.ZERO,
        deposit = BigDecimal.ZERO;
    for (var line : lines) {
      score += Db.money(line, "compatibilityScore").doubleValue();
      reliability += Db.money(line, "priceConfidence").doubleValue();
      if (line.get("lineTotal") == null) missing++;
      else {
        if ("EXACT_PRODUCT".equals(line.get("matchType"))) exact++;
        else sub++;
        if ("CURRENT".equals(line.get("priceStatus"))) {
          verified++;
          v = v.add(Db.money(line, "lineTotal"));
        } else {
          estimated++;
          e = e.add(Db.money(line, "lineTotal"));
        }
        low = low.add(Db.money(line, "priceLow"));
        high = high.add(Db.money(line, "priceHigh"));
        deposit = deposit.add(Db.money(line, "deposit"));
      }
      if ("CONFIRMED_MISSING".equals(line.get("availability"))) red++;
    }
    b.put("exactMatches", exact);
    b.put("substituteMatches", sub);
    b.put("estimatedPriceItems", estimated);
    b.put("verifiedPriceItems", verified);
    b.put("missingItems", missing);
    long planningCount = lines.stream().filter(l -> Db.bool(l, "planningEstimate")).count();
    long assumedCount = lines.stream().filter(l -> Db.bool(l, "assortmentUnconfirmed")).count();
    b.put("planningEstimateItems", planningCount);
    b.put("assortmentUnconfirmedItems", assumedCount);
    b.put("depositUnconfirmed", lines.stream().anyMatch(l -> Db.bool(l, "depositUnconfirmed")));
    b.put("verifiedSubtotal", v);
    b.put("estimatedSubtotal", e);
    b.put("projectedTotal", missing == 0 ? v.add(e) : null);
    b.put("total", missing == 0 ? v.add(e) : null);
    b.put("priceLow", missing == 0 ? low : null);
    b.put("priceHigh", missing == 0 ? high : null);
    b.put("knownSubtotal", v.add(e));
    b.put("confirmedSubtotal", v);
    b.put("depositTotal", deposit);
    b.put(
        "coverage",
        red > 0
            ? "CONFIRMED_MISSING"
            : missing > 0
                ? "PARTIAL_OR_UNKNOWN"
                : estimated > 0 ? "ESTIMATED_COMPLETE" : "FULL_MATCH");
    b.put("complete", missing == 0);
    b.put("matchedItems", n - missing);
    b.put("unmatchedItems", missing);
    b.put("uncertainItems", estimated + missing);
    b.put("pricedItems", verified + estimated);
    b.put("itemCount", n);
    b.put("preferenceMatches", exact);
    b.put("coveragePercent", n == 0 ? 0 : Math.round((n - missing) * 100.0 / n));
    b.put("compatibilityScore", n == 0 ? 0 : score / n);
    b.put("reliabilityScore", n == 0 ? 0 : reliability / n);
    b.put(
        "stockCertainty",
        red > 0
            ? "Reliable evidence of unavailable required product"
            : assumedCount > 0
                ? "Planning suggestions include products whose availability at this shop is"
                    + " unconfirmed."
                : "Listing evidence does not guarantee current shelf stock.");
    b.put(
        "priceFreshness",
        estimated > 0
            ? "Includes estimated prices"
            : missing > 0
                ? "Some prices or listings unknown"
                : "All selected prices currently verified");
    return b;
  }
}
