package com.baskettwin.ingestion.adapter;

import java.util.Set;

public record DisabledSourceAdapter(String id, String scope, String reason)
    implements PriceSourceAdapter {
  public Set<String> capabilities() {
    return Set.of("DISABLED_PENDING_AUTHORIZATION");
  }

  public boolean enabled() {
    return false;
  }

  public int sync() {
    throw new IllegalStateException(reason);
  }
}
