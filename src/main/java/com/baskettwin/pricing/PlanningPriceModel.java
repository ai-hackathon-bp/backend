package com.baskettwin.pricing;

import com.baskettwin.common.Db;
import com.baskettwin.product.*;
import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

/** Planning-only estimates. Never writes an observed price or product/store presence. */
@Service
public class PlanningPriceModel {
  private final Db db;

  @org.springframework.beans.factory.annotation.Value("${app.baskets.planning-estimates:false}")
  private boolean enabled;

  public PlanningPriceModel(Db db) {
    this.db = db;
  }

  public record Context(
      Map<Long, List<Map<String, Object>>> references,
      Map<Long, Double> factors,
      Map<Long, Set<BigDecimal>> knownDeposits) {}

  public record Result(
      PriceEstimator.Quote quote,
      List<String> referenceOfferKeys,
      boolean depositUnconfirmed,
      double chainFactor) {}

  public Context load(Collection<Long> ids) {
    if (!enabled || ids.isEmpty()) return new Context(Map.of(), Map.of(), Map.of());
    var rows =
        db.rows(
            "SELECT e.*,l.deposit actual_deposit,COALESCE(rc.name,e.retailer) reference_retailer"
                + " FROM eligible_product_offers e LEFT JOIN retail_listings l ON"
                // Keep the listing primary key bare so MariaDB can use an indexed lookup.
                // The namespace guard prevents an observation ID from matching a listing ID.
                + " l.id=CASE WHEN e.offer_key LIKE 'listing:%' THEN"
                + " CAST(SUBSTRING(e.offer_key,9) AS UNSIGNED) END"
                + " LEFT JOIN stores s ON s.id=e.store_id LEFT"
                + " JOIN retail_chains rc ON rc.id=s.chain_id WHERE e.product_id IN ("
                + String.join(",", Collections.nCopies(ids.size(), "?"))
                + ")",
            ids.toArray());
    var byProduct = new LinkedHashMap<Long, List<Map<String, Object>>>();
    rows.forEach(
        r -> byProduct.computeIfAbsent(Db.id(r, "productId"), k -> new ArrayList<>()).add(r));
    // Independent retailer medians, not one vote for each outlet in a large chain.
    var references = new LinkedHashMap<Long, List<Map<String, Object>>>();
    byProduct.forEach((id, offers) -> references.put(id, deduplicate(offers)));
    var shops = db.rows("SELECT id,chain_id FROM stores WHERE chain_id IS NOT NULL");
    var chainByShop = new HashMap<Long, Long>();
    shops.forEach(s -> chainByShop.put(Db.id(s, "id"), Db.id(s, "chainId")));
    var ratios = new HashMap<Long, List<Double>>();
    byProduct.forEach(
        (id, offers) -> {
          var base =
              median(references.get(id).stream().map(r -> Db.money(r, "amount")).toList())
                  .doubleValue();
          var perChain = new HashMap<Long, List<BigDecimal>>();
          for (var row : offers)
            if ("PHYSICAL_STORE".equals(row.get("priceScope")) && row.get("storeId") != null) {
              Long chain = chainByShop.get(Db.id(row, "storeId"));
              if (chain != null)
                perChain
                    .computeIfAbsent(chain, k -> new ArrayList<>())
                    .add(Db.money(row, "amount"));
            }
          perChain.forEach(
              (chain, amounts) ->
                  ratios
                      .computeIfAbsent(chain, k -> new ArrayList<>())
                      .add(median(amounts).doubleValue() / base));
        });
    var factors = new HashMap<Long, Double>();
    ratios.forEach((chain, values) -> factors.put(chain, calibratedFactor(values)));
    var knownDeposits = new HashMap<Long, Set<BigDecimal>>();
    byProduct.forEach(
        (id, offers) ->
            knownDeposits.put(
                id,
                offers.stream()
                    .map(
                        r ->
                            "PHYSICAL_STORE".equals(r.get("priceScope"))
                                ? r.get("deposit")
                                : r.get("actualDeposit"))
                    .filter(Objects::nonNull)
                    .map(v -> new BigDecimal(v.toString()).stripTrailingZeros())
                    .collect(java.util.stream.Collectors.toSet())));
    return new Context(references, factors, knownDeposits);
  }

  public static double calibratedFactor(List<Double> ratios) {
    var safe = ratios.stream().filter(r -> Double.isFinite(r) && r > 0).sorted().toList();
    if (safe.size() < 3) return 1;
    double ratio =
        safe.size() % 2 == 1
            ? safe.get(safe.size() / 2)
            : (safe.get(safe.size() / 2 - 1) + safe.get(safe.size() / 2)) / 2;
    double weight = safe.size() / (safe.size() + 10.0);
    return Math.max(.75, Math.min(1.35, 1 + (ratio - 1) * weight));
  }

  private static List<Map<String, Object>> deduplicate(List<Map<String, Object>> rows) {
    var retailers = new TreeMap<String, List<Map<String, Object>>>();
    for (var r : rows)
      retailers
          .computeIfAbsent(
              ProductNormalizer.normalize(Db.str(r, "referenceRetailer")), k -> new ArrayList<>())
          .add(r);
    var result = new ArrayList<Map<String, Object>>();
    for (var group : retailers.values()) {
      group.sort(
          Comparator.<Map<String, Object>, BigDecimal>comparing(r -> Db.money(r, "amount"))
              .thenComparing(r -> PriceEstimator.time(r, "observedAt"))
              .thenComparing(r -> Db.str(r, "offerKey")));
      result.add(group.get(group.size() / 2));
    }
    return result;
  }

  public Result estimate(
      Map<String, Object> product, Map<String, Object> store, Context context, Instant now) {
    var refs = context.references().getOrDefault(Db.id(product, "id"), List.of());
    if (refs.isEmpty() || !compatibleChain(product, store)) return null;
    var fees = new HashSet<>(context.knownDeposits().getOrDefault(Db.id(product, "id"), Set.of()));
    if (product.get("packageDeposit") != null)
      fees.add(Db.money(product, "packageDeposit").stripTrailingZeros());
    BigDecimal deposit = fees.size() == 1 ? fees.iterator().next() : null;
    boolean unknownDeposit = deposit == null;
    if (deposit == null) deposit = BigDecimal.ZERO;
    double factor =
        store.get("chainId") == null
            ? 1
            : context.factors().getOrDefault(Db.id(store, "chainId"), 1.0);
    BigDecimal amount =
        median(refs.stream().map(r -> Db.money(r, "amount")).toList())
            .multiply(BigDecimal.valueOf(factor))
            .setScale(0, RoundingMode.HALF_UP)
            .max(BigDecimal.ONE);
    BigDecimal
        low =
            amount
                .multiply(new BigDecimal("0.70"))
                .setScale(0, RoundingMode.FLOOR)
                .max(BigDecimal.ONE),
        high = amount.multiply(new BigDecimal("1.35")).setScale(0, RoundingMode.CEILING);
    var latest =
        refs.stream()
            .max(
                Comparator.<Map<String, Object>, Instant>comparing(
                        r -> PriceEstimator.time(r, "observedAt"))
                    .thenComparing(r -> Db.str(r, "offerKey")))
            .orElseThrow();
    Instant until =
        refs.stream()
            .map(r -> PriceEstimator.time(r, "validUntil"))
            .min(Comparator.naturalOrder())
            .orElse(now);
    if (!until.isAfter(now)) return null;
    var quote =
        new PriceEstimator.Quote(
            amount,
            deposit,
            low,
            high,
            "ESTIMATED",
            "PLANNING_MARKET_MEDIAN",
            .3,
            List.of(),
            Db.str(latest, "sourceId"),
            Db.str(latest, "sourceUrl"),
            PriceEstimator.time(latest, "observedAt"),
            until,
            refs.stream().anyMatch(r -> Db.bool(r, "synthetic")));
    return new Result(
        quote,
        refs.stream().map(r -> Db.str(r, "offerKey")).distinct().sorted().toList(),
        unknownDeposit,
        factor);
  }

  public static boolean compatibleChain(Map<String, Object> product, Map<String, Object> store) {
    if (Db.bool(product, "retailerSpecific") && product.get("owningRetailChainId") != null)
      return Objects.equals(product.get("owningRetailChainId"), store.get("chainId"));
    String chain = ProductIdentity.privateChain(Db.str(product, "brand"));
    // Old catalog rows may have no brand/ownership metadata. Recognize known private-label title
    // prefixes.
    if (chain == null) {
      String name = ProductNormalizer.searchText(Db.str(product, "name"));
      for (String brand :
          List.of(
              "pilos",
              "milbona",
              "pikok",
              "freeway",
              "milfina",
              "sissy",
              "tesco",
              "spar",
              "s budget"))
        if (name.startsWith(brand + " ")) {
          chain = ProductIdentity.privateChain(brand);
          break;
        }
    }
    return chain == null
        ? !Db.bool(product, "retailerSpecific")
        : ProductNormalizer.normalize(chain)
            .equals(ProductNormalizer.normalize(Db.str(store, "chain")));
  }

  static BigDecimal median(List<BigDecimal> values) {
    var sorted = values.stream().sorted().toList();
    int n = sorted.size();
    return n % 2 == 1
        ? sorted.get(n / 2)
        : sorted
            .get(n / 2 - 1)
            .add(sorted.get(n / 2))
            .divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
  }
}
