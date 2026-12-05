package com.baskettwin.ingestion.adapter;

import com.baskettwin.ingestion.PriceImportService;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class JsonPriceImportAdapter implements PriceSourceAdapter {
  private final PriceImportService imports;
  private final ObjectMapper json;

  public JsonPriceImportAdapter(PriceImportService imports, ObjectMapper json) {
    this.imports = imports;
    this.json = json;
  }

  public String id() {
    return "json";
  }

  public String scope() {
    return "PHYSICAL_STORE";
  }

  public Set<String> capabilities() {
    return Set.of("VALIDATED_IMPORT", "ROW_ERRORS");
  }

  public boolean enabled() {
    return true;
  }

  public int sync() {
    throw new IllegalArgumentException("Upload an authorized JSON file to import");
  }

  public PriceImportService.ImportResult parse(byte[] bytes) {
    try {
      var node = json.readTree(bytes);
      if (!node.isArray()) throw new IllegalArgumentException("Expected a JSON array");
      var rows = new ArrayList<Map<String, String>>();
      for (var n : node) {
        var row = new LinkedHashMap<String, String>();
        n.fields()
            .forEachRemaining(
                e -> row.put(e.getKey(), e.getValue().isNull() ? null : e.getValue().asText()));
        rows.add(row);
      }
      return imports.importRows(id(), rows);
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("Invalid JSON document");
    }
  }
}
