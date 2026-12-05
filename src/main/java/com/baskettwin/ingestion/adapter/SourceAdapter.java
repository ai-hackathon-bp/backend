package com.baskettwin.ingestion.adapter;

import java.util.Set;

public interface SourceAdapter {
  String id();

  Set<String> capabilities();

  String scope();

  boolean enabled();

  int sync();
}
