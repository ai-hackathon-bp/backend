package com.baskettwin.ingestion.adapter;

import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class GVHArfigyeloAdapter implements PriceSourceAdapter {
  public String id() {
    return "gvh";
  }

  public String scope() {
    return "PHYSICAL_STORE";
  }

  public Set<String> capabilities() {
    return Set.of("DISABLED_PENDING_DOCUMENTED_ACCESS");
  }

  public boolean enabled() {
    return false;
  }

  public int sync() {
    throw new IllegalStateException(
        "No permitted documented GVH API was verified. Use an authorized CSV/JSON export.");
  }
}
