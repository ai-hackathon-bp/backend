package com.baskettwin.pricing;

import java.math.*;
import java.time.*;

public final class BasketCalculator {
  private BasketCalculator() {}

  public record Offer(
      BigDecimal price,
      BigDecimal deposit,
      Instant observedAt,
      Instant validFrom,
      Instant validUntil,
      boolean membership,
      String conditions,
      String scope,
      String availability,
      boolean reliable) {}

  public static int packages(
      BigDecimal quantity,
      String unit,
      BigDecimal packageAmount,
      String packageUnit,
      int multipack) {
    if (quantity == null || quantity.signum() <= 0 || packageAmount.signum() <= 0 || multipack <= 0)
      throw new IllegalArgumentException("Quantity must be positive");
    BigDecimal required;
    BigDecimal size;
    if (unit.equals("PIECE")) {
      required = quantity;
      size =
          packageUnit.equals("PIECE")
              ? packageAmount.multiply(BigDecimal.valueOf(multipack))
              : BigDecimal.valueOf(multipack);
    } else {
      if (!dimension(unit).equals(dimension(packageUnit)))
        throw new IllegalArgumentException("Incompatible package unit");
      required = base(quantity, unit);
      size = base(packageAmount, packageUnit).multiply(BigDecimal.valueOf(multipack));
    }
    return required.divide(size, 0, RoundingMode.CEILING).intValueExact();
  }

  public static String dimension(String u) {
    return switch (u) {
      case "G", "KG" -> "MASS";
      case "ML", "L" -> "VOLUME";
      case "PIECE" -> "COUNT";
      default -> throw new IllegalArgumentException("Unknown unit");
    };
  }

  public static BigDecimal base(BigDecimal q, String u) {
    return u.equals("KG") || u.equals("L") ? q.multiply(BigDecimal.valueOf(1000)) : q;
  }

  public static boolean eligible(Offer o, Instant now) {
    return o.price() != null
        && o.price().signum() > 0
        && !o.membership()
        && (o.conditions() == null || o.conditions().isBlank())
        && "PHYSICAL_STORE".equals(o.scope())
        && !now.isBefore(o.validFrom())
        && now.isBefore(o.validUntil());
  }

  public static boolean fresh(Offer o, Instant now, long hours) {
    return !o.observedAt().isAfter(now.plusSeconds(60))
        && !o.observedAt().isBefore(now.minus(Duration.ofHours(hours)));
  }

  public static BigDecimal quantityMultiplier(
      BigDecimal quantity,
      String unit,
      BigDecimal packageAmount,
      String packageUnit,
      int multipack,
      boolean variableWeight) {
    if (!variableWeight)
      return BigDecimal.valueOf(packages(quantity, unit, packageAmount, packageUnit, multipack));
    if (quantity.signum() <= 0
        || unit.equals("PIECE")
        || !dimension(unit).equals(dimension(packageUnit)))
      throw new IllegalArgumentException("Specify a weight or volume for a weighed product");
    return base(quantity, unit).divide(base(packageAmount, packageUnit), 6, RoundingMode.HALF_UP);
  }

  public static BigDecimal lineTotal(Offer o, int packages) {
    return lineTotal(o, BigDecimal.valueOf(packages));
  }

  public static BigDecimal lineTotal(Offer o, BigDecimal packages) {
    return o.price().add(o.deposit()).multiply(packages).setScale(2, RoundingMode.HALF_UP);
  }

  public static double distance(double lat1, double lon1, double lat2, double lon2) {
    double a =
        Math.pow(Math.sin(Math.toRadians(lat2 - lat1) / 2), 2)
            + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.pow(Math.sin(Math.toRadians(lon2 - lon1) / 2), 2);
    return 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
  }
}
