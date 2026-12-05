package com.baskettwin.ingestion.adapter;

import com.fasterxml.jackson.databind.JsonNode;

public interface ProductCatalogAdapter extends SourceAdapter {
  JsonNode lookup(String barcode);
}
