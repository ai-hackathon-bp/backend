package com.baskettwin.pricing;

import com.baskettwin.common.Db;
import java.math.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Observations in, derived quote out. This class never persists prices or asserts assortment. */
@Service
public class PriceEstimator {
  @Value("${app.baskets.estimate-days:30}")
  private int historyDays = 30;

  @Value("${app.baskets.estimate-min-evidence:2}")
  private int minimum = 2;

  @Value("${app.baskets.same-store-min-evidence:1}")
  private int storeMinimum = 1;

  public record Quote(
      BigDecimal amount,
      BigDecimal deposit,
      BigDecimal low,
      BigDecimal high,
      String status,
      String method,
      double confidence,
      List<Long> evidenceIds,
      String source,
      String url,
      Instant observed,
      Instant validUntil,
      boolean synthetic) {}

  public static Instant time(Map<String, Object> row, String key) {
    Object value = row.get(key);
    return value instanceof java.sql.Timestamp t
        ? t.toInstant()
        : value instanceof Instant i ? i : Instant.EPOCH;
  }

  public static boolean validListing(Map<String, Object> presence, Instant now) {
    return presence != null
        && time(presence, "validUntil").isAfter(now)
        && !time(presence, "observedAt").isAfter(now.plusSeconds(60))
        && time(presence, "observedAt").isAfter(now.minus(Duration.ofDays(30)))
        && !List.of("CONFIRMED_MISSING", "OUT_OF_STOCK").contains(Db.str(presence, "availability"));
  }

  public Quote quote(
      Map<String, Object> product,
      Map<String, Object> store,
      List<Map<String, Object>> observations,
      Map<String, Object> presence,
      Instant now,
      Map<String, Long> policies) {
    long id = Db.id(product, "id"), shop = Db.id(store, "id");
    var exact =
        observations.stream()
            .filter(o -> Db.id(o, "productId") == id)
            .filter(o -> safe(o, now))
            .toList();
    var verified =
        exact.stream()
            .filter(
                o ->
                    Db.id(o, "storeId") == shop
                        && Db.bool(o, "current")
                        && time(o, "validFrom").compareTo(now) <= 0
                        && time(o, "validUntil").isAfter(now)
                        && time(o, "observedAt")
                            .isAfter(
                                now.minus(
                                    Duration.ofHours(
                                        policies.getOrDefault(
                                            Db.str(o, "sourceId"),
                                            policies.getOrDefault("*", 48L))))))
            .min(
                Comparator.<Map<String, Object>, Boolean>comparing(o -> Db.bool(o, "chainApplied"))
                    .thenComparing(o -> Db.money(o, "amount").add(Db.money(o, "deposit"))));
    if (verified.isPresent()) {
      var o = verified.get();
      return new Quote(
          Db.money(o, "amount"),
          Db.money(o, "deposit"),
          Db.money(o, "amount"),
          Db.money(o, "amount"),
          "VERIFIED",
          Db.bool(o, "chainApplied") ? "APPLICABLE_CHAIN" : "CURRENT_STORE",
          1,
          List.of(Db.id(o, "id")),
          Db.str(o, "sourceId"),
          Db.str(o, "sourceUrl"),
          time(o, "observedAt"),
          time(o, "validUntil"),
          Db.bool(o, "synthetic"));
    }
    if (!validListing(presence, now)) return null;
    var recent =
        exact.stream()
            .filter(o -> time(o, "observedAt").isAfter(now.minus(Duration.ofDays(historyDays))))
            .toList();
    var sameStore = recent.stream().filter(o -> Db.id(o, "storeId") == shop).toList();
    Quote q = estimate(sameStore, "RECENT_SAME_STORE", .8, storeMinimum, now);
    if (q != null) return q;
    var sameChain =
        recent.stream()
            .filter(o -> Objects.equals(o.get("chainId"), store.get("chainId")))
            .toList();
    q = estimate(sameChain, "SAME_CHAIN_EXACT_PRODUCT", .7, minimum, now);
    if (q != null) return q;
    q = estimate(recent, "MARKET_EXACT_PRODUCT", .6, minimum, now);
    if (q != null) return q;
    return null;
  }

  /** Only prevalidated, compatible package peers can reach normalized estimates. */
  public Quote comparable(
      Map<String, Object> target,
      List<Map<String, Object>> rows,
      Map<Long, Map<String, Object>> products,
      Instant now) {
    var normalized = new ArrayList<Map<String, Object>>();
    var knownFees =
        rows.stream()
            .filter(r -> Db.id(r, "productId") == Db.id(target, "id") && safe(r, now))
            .map(r -> Db.money(r, "deposit"))
            .distinct()
            .toList();
    BigDecimal targetFee =
        target.get("packageDeposit") != null
            ? Db.money(target, "packageDeposit")
            : knownFees.size() == 1 ? knownFees.getFirst() : null;
    if (targetFee == null) return null;
    BigDecimal targetSize =
        BasketCalculator.base(Db.money(target, "packageAmount"), Db.str(target, "packageUnit"))
            .multiply(Db.money(target, "multipack"));
    for (var row : rows) {
      var source = products.get(Db.id(row, "productId"));
      if (source == null
          || Db.id(source, "id") == Db.id(target, "id")
          || !safe(row, now)
          || !time(row, "observedAt").isAfter(now.minus(Duration.ofDays(historyDays)))) continue;
      if (!Objects.equals(source.get("categoryId"), target.get("categoryId"))
          || !com.baskettwin.shopping.SubstitutionRules.features(source)
              .equals(com.baskettwin.shopping.SubstitutionRules.features(target))
          || !Db.bool(source, "packageKnown")
          || Db.bool(source, "variableWeight") != Db.bool(target, "variableWeight")) continue;
      if (!BasketCalculator.dimension(Db.str(source, "packageUnit"))
          .equals(BasketCalculator.dimension(Db.str(target, "packageUnit")))) continue;
      BigDecimal sourceSize =
          BasketCalculator.base(Db.money(source, "packageAmount"), Db.str(source, "packageUnit"))
              .multiply(Db.money(source, "multipack"));
      var copy = new HashMap<>(row);
      copy.put(
          "amount",
          Db.money(row, "amount").multiply(targetSize).divide(sourceSize, 2, RoundingMode.HALF_UP));
      // Refundable fee belongs to the target package; never scale another product's deposit.
      copy.put("deposit", targetFee);
      normalized.add(copy);
    }
    return estimate(normalized, "NORMALIZED_COMPARABLE_PRODUCTS", .4, minimum, now);
  }

  private Quote estimate(
      List<Map<String, Object>> input, String method, double confidence, int min, Instant now) {
    var distinct = new LinkedHashMap<String, Map<String, Object>>();
    input.stream()
        .sorted(Comparator.comparing((Map<String, Object> o) -> time(o, "observedAt")).reversed())
        .forEach(
            o ->
                distinct.putIfAbsent(
                    o.get("productId")
                        + ":"
                        + o.get("storeId")
                        + ":"
                        + time(o, "observedAt").atZone(ZoneOffset.UTC).toLocalDate(),
                    o));
    var rows = distinct.values().stream().limit(30).toList();
    if (rows.size() < min) return null;
    // Mixed return fees imply uncertain packaging: do not synthesize a fee.
    var deposits = rows.stream().map(o -> Db.money(o, "deposit")).distinct().toList();
    if (deposits.size() != 1) return null;
    var amounts = rows.stream().map(o -> Db.money(o, "amount")).sorted().toList();
    int n = amounts.size();
    BigDecimal median =
        n % 2 == 1
            ? amounts.get(n / 2)
            : amounts
                .get(n / 2 - 1)
                .add(amounts.get(n / 2))
                .divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
    BigDecimal low = amounts.getFirst().min(median.multiply(new BigDecimal("0.90"))),
        high = amounts.getLast().max(median.multiply(new BigDecimal("1.10")));
    var latest = rows.getFirst();
    return new Quote(
        median,
        deposits.getFirst(),
        low.setScale(2, RoundingMode.HALF_UP),
        high.setScale(2, RoundingMode.HALF_UP),
        "ESTIMATED",
        method,
        confidence,
        rows.stream().map(o -> Db.id(o, "id")).toList(),
        Db.str(latest, "sourceId"),
        Db.str(latest, "sourceUrl"),
        time(latest, "observedAt"),
        now.plus(Duration.ofHours(1)),
        rows.stream().anyMatch(o -> Db.bool(o, "synthetic")));
  }

  private static boolean safe(Map<String, Object> o, Instant now) {
    return Db.money(o, "amount").signum() > 0
        && Db.money(o, "deposit").signum() >= 0
        && !Db.bool(o, "quarantined")
        && "HUF".equals(o.get("currency"))
        && "PHYSICAL_STORE".equals(o.get("priceScope"))
        && !Db.bool(o, "membershipRequired")
        && Db.str(o, "conditions").isBlank()
        && List.of("REGULAR", "PROMOTION").contains(Db.str(o, "priceType"))
        && !List.of("CONFIRMED_MISSING", "OUT_OF_STOCK").contains(Db.str(o, "availability"))
        && ("VERIFIED".equals(o.get("quality")) || Db.bool(o, "synthetic"))
        && !time(o, "observedAt").isAfter(now.plusSeconds(60));
  }
}
