package com.baskettwin.product;

import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class CatalogService {
  private final Db db;

  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.digitaltwin.ProfileService profiles;

  @org.springframework.beans.factory.annotation.Autowired
  private ProductEligibilityService eligibility;

  @org.springframework.beans.factory.annotation.Value("${app.ai.candidate-limit:24}")
  private int candidateLimit = 24;

  @org.springframework.beans.factory.annotation.Value("${app.live.catalog:false}")
  private boolean live;

  public CatalogService(Db db) {
    this.db = db;
  }

  public static final String PRODUCTS =
      "SELECT p.*,b.name brand,(SELECT value FROM product_identifiers WHERE product_id=p.id LIMIT"
          + " 1) barcode FROM products p JOIN brands b ON b.id=p.brand_id ";

  public Map<String, Object> product(long id) {
    return eligibility.decorate(db.one(PRODUCTS + " WHERE p.id=?", id));
  }

  public List<Map<String, Object>> search(String query, int page) {
    Db.require(query.length() <= 100 && page >= 0, "Invalid search");
    return db
        .rows(
            PRODUCTS
                + " WHERE "
                + ProductEligibilityService.FILTER
                + " AND "
                + (live ? "p.synthetic=false AND p.catalog_active=true AND " : "")
                + " (p.name LIKE ? OR (?<>'other' AND p.category_id=?) OR p.id IN (SELECT"
                + " product_id FROM product_aliases WHERE alias LIKE ?)) ORDER BY p.id LIMIT 50"
                + " OFFSET ?",
            "%" + query + "%",
            ProductNormalizer.category(query),
            ProductNormalizer.category(query),
            "%" + query + "%",
            page * 50)
        .stream()
        .map(eligibility::decorate)
        .toList();
  }

  public List<Candidate> candidates(long user, String category, String intent) {
    return candidates(user, category, intent, intent, null, java.math.BigDecimal.ONE, "PIECE");
  }

  public List<Candidate> candidates(
      long user,
      String category,
      String intent,
      String description,
      Long selected,
      java.math.BigDecimal quantity,
      String unit) {
    return candidates(
        user, category, intent, description, selected, quantity, unit, null, List.of());
  }

  public List<Candidate> candidates(
      long user,
      String category,
      String intent,
      String description,
      Long selected,
      java.math.BigDecimal quantity,
      String unit,
      String brand,
      List<String> constraints) {
    var input =
        new MatchingInput(
            intent,
            brand,
            constraints,
            List.of(),
            selected,
            description,
            quantity,
            unit,
            null,
            List.of());
    var pool = pool(user, category, intent, selected, true);
    var exactIdentifiers =
        db.rows("SELECT product_id FROM product_identifiers WHERE value=?", intent).stream()
            .map(r -> Db.id(r, "productId"))
            .collect(java.util.stream.Collectors.toSet());
    var anchors =
        personalContext(user, category).stream()
            .filter(c -> !c.rejected() && (c.explicitPreference() || c.observationCount() > 0))
            .toList();
    var ranked =
        pool.stream()
            .filter(
                c ->
                    (category.equals("other") || category.equals(c.category()))
                        && com.baskettwin.ai.rules.CatalogMatchingRules.eligible(c, input)
                        && (exactIdentifiers.contains(c.productId())
                            || c.explicitPreference()
                            || c.historyScore() > 0
                            || Objects.equals(selected, c.productId())
                            || ProductIntent.relevance(
                                    description + " " + intent, c.name(), c.category())
                                > 0))
            .sorted(
                Comparator.<Candidate>comparingDouble(
                        c ->
                            retrievalScore(c, description, quantity, unit, selected)
                                + contextSimilarity(c, anchors))
                    .reversed()
                    .thenComparingLong(Candidate::productId))
            .limit(Math.max(10, Math.min(30, candidateLimit)))
            .toList();
    var offers = eligibility.offers(ranked.stream().map(Candidate::productId).toList());
    return ranked.stream().map(c -> c.withOffer(offers.get(c.productId()))).toList();
  }

  public List<Candidate> personalContext(long user, String category) {
    return pool(user, category, "", null, false).stream()
        .filter(c -> !c.rejected() && (c.explicitPreference() || c.observationCount() > 0))
        .sorted(
            Comparator.<Candidate>comparingDouble(
                    c -> c.explicitPreference() ? 1e9 : c.historyScore())
                .reversed())
        .limit(8)
        .toList();
  }

  private List<Candidate> pool(
      long user, String category, String intent, Long selected, boolean priced) {
    var exact =
        db.rows(
            "SELECT product_id FROM product_identifiers i JOIN products p ON p.id=i.product_id"
                + " WHERE value=?"
                + (live ? " AND p.synthetic=false AND p.catalog_active=true" : ""),
            intent);
    if (priced)
      exact = exact.stream().filter(r -> eligibility.eligible(Db.id(r, "productId"))).toList();
    var associations = profiles.associations(user);
    String associationIds =
        associations.stream()
            .filter(
                a ->
                    ProductNormalizer.normalize(intent)
                        .equals(ProductNormalizer.normalize(Db.str(a, "intent"))))
            .map(a -> Long.toString(Db.id(a, "productId")))
            .collect(java.util.stream.Collectors.joining(","));
    if (associationIds.isBlank()) associationIds = "-1";
    var products =
        exact.isEmpty()
            ? db.rows(
                PRODUCTS
                    + " WHERE "
                    + (priced ? ProductEligibilityService.FILTER + " AND " : "")
                    + (live ? "p.synthetic=false AND p.catalog_active=true AND " : "")
                    + " (p.category_id=? OR p.id IN (SELECT product_id FROM product_aliases WHERE"
                    + " alias=?) OR p.id IN (SELECT product_id FROM user_intent_aliases WHERE"
                    + " user_id=? AND intent=? ) OR p.id=? OR p.id IN (SELECT product_id FROM"
                    + " twin_preferences WHERE user_id=? AND category_id=?) OR p.id IN ("
                    + associationIds
                    + ")) ORDER BY p.id",
                category,
                intent,
                user,
                intent,
                selected == null ? -1 : selected,
                user,
                category)
            : List.of(product(Db.id(exact.getFirst(), "productId")));
    var brands =
        db.rows("SELECT brand_id,category_id FROM twin_brand_preferences WHERE user_id=?", user);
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
            "SELECT e.product_id,e.receipt_id FROM purchase_events e JOIN receipt_item_matches m ON"
                + " m.receipt_item_id=e.receipt_item_id AND m.status<>'SUBSTITUTION' AND"
                + " e.contextual_substitution=FALSE JOIN receipts r ON r.id=e.receipt_id JOIN"
                + " digital_twins t ON t.user_id=e.user_id WHERE e.user_id=? AND (t.reset_at IS"
                + " NULL OR r.confirmed_at>t.reset_at)",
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
                  score
                      + associations.stream()
                          .filter(
                              a ->
                                  Db.id(a, "productId") == id
                                      && ProductNormalizer.normalize(intent)
                                          .equals(ProductNormalizer.normalize(Db.str(a, "intent"))))
                          .mapToDouble(
                              a ->
                                  "EXPLICIT".equals(a.get("source"))
                                      ? 2000
                                      : Math.min(
                                          50, 5 + ((Number) a.get("observations")).intValue() * 3))
                          .sum(),
                  count,
                  evidence.stream()
                      .filter(e -> Db.id(e, "productId") == id)
                      .map(e -> Db.id(e, "receiptId"))
                      .distinct()
                      .toList(),
                  prefs.stream().anyMatch(t -> "EXPLICIT".equals(t.get("source")))
                      || associations.stream()
                          .anyMatch(
                              a ->
                                  Db.id(a, "productId") == id
                                      && "EXPLICIT".equals(a.get("source"))
                                      && ProductNormalizer.normalize(intent)
                                          .equals(ProductNormalizer.normalize(Db.str(a, "intent"))))
                      || brands.stream()
                          .anyMatch(
                              b ->
                                  Db.id(b, "brandId") == Db.id(p, "brandId")
                                      && Objects.equals(b.get("categoryId"), p.get("categoryId"))),
                  rejected.contains(id),
                  !p.containsKey("packageKnown") || Db.bool(p, "packageKnown"));
            })
        .toList();
  }

  // Retrieval brings habitual brand/variant in other package sizes into the AI shortlist.
  // This is a soft lexical score; current brand/dietary constraints were already enforced.
  private static double contextSimilarity(Candidate candidate, List<Candidate> anchors) {
    String name = ProductNormalizer.normalize(candidate.name());
    double best = 0;
    for (var anchor : anchors) {
      String a = ProductNormalizer.normalize(anchor.name());
      String brand =
          anchor.brand().equals("Not specified by source")
              ? a.split(" ")[0]
              : ProductNormalizer.normalize(anchor.brand());
      if (brand.length() < 3 || !(" " + name + " ").contains(" " + brand + " ")) continue;
      double score =
          anchor.explicitPreference() ? 5000 : Math.min(500, 80 + anchor.historyScore() * 5);
      if (anchor.dietaryTags().equals(candidate.dietaryTags())) score += 20;
      var terms = new HashSet<>(Arrays.asList(a.split(" ")));
      terms.removeIf(t -> t.length() < 3 || t.matches(".*[0-9].*"));
      for (String term : terms) if ((" " + name + " ").contains(" " + term + " ")) score += 2;
      best = Math.max(best, score);
    }
    return best;
  }

  public static double retrievalScore(
      Candidate c, String description, java.math.BigDecimal quantity, String unit, Long selected) {
    if (Objects.equals(selected, c.productId())) return 1e9;
    String name = ProductNormalizer.normalize(c.name()),
        query = ProductNormalizer.normalize(description);
    double score =
        (c.explicitPreference() ? 10000 : c.historyScore() * 20)
            + ProductIntent.relevance(description, c.name(), c.category());
    for (String token : query.split(" "))
      if (token.length() > 2
          && !Set.of("piece", "requested", "milk", "bread", "cola").contains(token)) {
        if ((" " + name + " ").contains(" " + token + " ")) score += 30;
        else if (name.contains(token)) score += 10;
      }
    if (c.packageKnown()) {
      double desired = quantity.doubleValue(),
          actual = c.packageAmount().doubleValue() * c.multipack();
      String a = c.packageUnit(), b = unit;
      if (a.equals("G")) {
        actual /= 1000;
        a = "KG";
      }
      if (a.equals("ML")) {
        actual /= 1000;
        a = "L";
      }
      if (b.equals("G")) {
        desired /= 1000;
        b = "KG";
      }
      if (b.equals("ML")) {
        desired /= 1000;
        b = "L";
      }
      if (a.equals(b)) score += 20 / (1 + Math.abs(actual - desired));
      if (b.equals("PIECE") && c.category().equals("milk") && a.equals("L"))
        score += 20 / (1 + Math.abs(actual - 1));
    }
    return score;
  }
}
