package com.baskettwin.shopping;

import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class BasketRanking {
  @Value("${app.baskets.weight.preference:0.40}")
  private double preference = .40;

  @Value("${app.baskets.weight.cost:0.35}")
  private double cost = .35;

  @Value("${app.baskets.weight.distance:0.15}")
  private double distance = .15;

  @Value("${app.baskets.weight.reliability:0.10}")
  private double reliability = .10;

  @SuppressWarnings("unchecked")
  private static double distance(Map<String, Object> b) {
    return Db.money((Map<String, Object>) b.get("store"), "distanceKm").doubleValue();
  }

  public void rank(List<Map<String, Object>> baskets, String mode) {
    var complete = baskets.stream().filter(b -> Db.bool(b, "complete")).toList();
    double
        min =
            complete.stream().mapToDouble(b -> Db.money(b, "total").doubleValue()).min().orElse(0),
        max =
            complete.stream().mapToDouble(b -> Db.money(b, "total").doubleValue()).max().orElse(0),
        far = baskets.stream().mapToDouble(BasketRanking::distance).max().orElse(1);
    double weights = preference + cost + distance + reliability;
    if (weights <= 0 || Math.min(Math.min(preference, cost), Math.min(distance, reliability)) < 0)
      throw new IllegalStateException("Invalid basket ranking weights");
    for (var b : baskets) {
      double cheap =
          b.get("total") == null
              ? 0
              : max == min ? 1 : 1 - (Db.money(b, "total").doubleValue() - min) / (max - min);
      double score =
          (preference * Db.money(b, "compatibilityScore").doubleValue() / 100
                  + cost * cheap
                  + distance * (1 - distance(b) / Math.max(far, .001))
                  + reliability * Db.money(b, "reliabilityScore").doubleValue())
              / weights;
      b.put("rankingScore", score);
      b.put("rankingMode", mode);
    }
    Comparator<Map<String, Object>> order = Comparator.comparing(b -> !Db.bool(b, "complete"));
    if (mode.equals("match"))
      order =
          order
              .thenComparing(
                  Comparator.comparingDouble(
                          (Map<String, Object> b) ->
                              Db.money(b, "compatibilityScore").doubleValue())
                      .reversed())
              .thenComparing(b -> Db.id(b, "estimatedPriceItems"));
    else if (mode.equals("price"))
      order =
          order
              .thenComparing(
                  b ->
                      b.get("total") == null
                          ? new java.math.BigDecimal("1e20")
                          : Db.id(b, "estimatedPriceItems") > 0
                              ? Db.money(b, "priceHigh")
                              : Db.money(b, "total"))
              .thenComparing(b -> Db.id(b, "estimatedPriceItems") > 0);
    else if (mode.equals("nearest")) order = order.thenComparingDouble(BasketRanking::distance);
    else
      order =
          order.thenComparing(
              Comparator.comparingDouble(
                      (Map<String, Object> b) -> Db.money(b, "rankingScore").doubleValue())
                  .reversed());
    baskets.sort(order.thenComparingDouble(BasketRanking::distance));
  }
}
