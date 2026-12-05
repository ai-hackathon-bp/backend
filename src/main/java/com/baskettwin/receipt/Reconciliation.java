package com.baskettwin.receipt;

import java.util.Objects;

public final class Reconciliation {
  private Reconciliation() {}

  public static String classify(
      Long purchased, Long recommended, String purchasedCategory, String requestedCategory) {
    if (purchased == null) return "UNKNOWN";
    if (recommended == null) return "UNPLANNED_PURCHASE";
    if (Objects.equals(purchased, recommended)) return "EXACT_MATCH";
    if (Objects.equals(purchasedCategory, requestedCategory)) return "SUBSTITUTION";
    return "UNKNOWN";
  }
}
