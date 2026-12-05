package com.baskettwin.ingestion.adapter;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.SourceHttp;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class OpenFoodFactsAdapter implements ProductCatalogAdapter {
  private final Db db;
  private final SourceHttp http;
  private final ObjectMapper json;
  private final boolean enabled;

  public OpenFoodFactsAdapter(
      Db db, SourceHttp http, ObjectMapper json, @Value("${app.off-enabled}") boolean enabled) {
    this.db = db;
    this.http = http;
    this.json = json;
    this.enabled = enabled;
  }

  public String id() {
    return "off";
  }

  public Set<String> capabilities() {
    return Set.of("BARCODE_METADATA", "LOCAL_CACHE");
  }

  public String scope() {
    return "PRODUCT_METADATA";
  }

  public boolean enabled() {
    return enabled;
  }

  public synchronized JsonNode lookup(String barcode) {
    Db.require(enabled, "Open Food Facts is disabled");
    Db.require(barcode.matches("[0-9]{8,14}"), "Invalid barcode");
    var cache =
        db.rows(
            "SELECT raw_data FROM external_product_mappings WHERE source_id='off' AND external_id=?"
                + " AND updated_at>DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 DAY)",
            barcode);
    if (!cache.isEmpty()) {
      try {
        return json.readTree(Db.str(cache.getFirst(), "rawData"));
      } catch (Exception ignored) {
      }
    }
    var result =
        http.get(
            id(),
            "https://world.openfoodfacts.org/api/v2/product/"
                + barcode
                + "?fields=code,product_name,brands,quantity,categories_tags,labels_tags,image_front_url",
            5000);
    db.update(
        "INSERT INTO external_product_mappings(source_id,external_id,raw_data) VALUES('off',?,?) ON"
            + " DUPLICATE KEY UPDATE raw_data=VALUES(raw_data),updated_at=CURRENT_TIMESTAMP(6)",
        barcode,
        result.toString());
    return result;
  }

  public int sync() {
    int count = 0;
    for (var p :
        db.rows(
            "SELECT i.value FROM product_identifiers i JOIN products p ON p.id=i.product_id WHERE"
                + " p.synthetic=false LIMIT 10")) {
      lookup(Db.str(p, "value"));
      count++;
    }
    return count;
  }
}
