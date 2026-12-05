package com.baskettwin.ingestion.adapter;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.SourceHttp;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class OpenPricesAdapter implements PriceSourceAdapter {
  private final Db db;
  private final SourceHttp http;
  private final boolean enabled;

  public OpenPricesAdapter(
      Db db, SourceHttp http, @Value("${app.open-prices-enabled}") boolean enabled) {
    this.db = db;
    this.http = http;
    this.enabled = enabled;
  }

  public String id() {
    return "open-prices";
  }

  public Set<String> capabilities() {
    return Set.of("COMMUNITY_PRICE_OBSERVATIONS", "ISOLATED_PROVENANCE");
  }

  public String scope() {
    return "COMMUNITY_OBSERVATION";
  }

  public boolean enabled() {
    return enabled;
  }

  public int observations(String barcode) {
    Db.require(enabled, "Open Prices is disabled");
    Db.require(barcode.matches("[0-9]{8,14}"), "Invalid barcode");
    var data =
        http.get(
            id(),
            "https://prices.openfoodfacts.org/api/v1/prices?product_code=" + barcode + "&size=50",
            1500);
    Db.require(data.path("items").isArray(), "Unexpected Open Prices response schema");
    int count = 0;
    for (JsonNode p : data.path("items")) {
      String ext = p.path("id").asText();
      String date = p.path("date").asText();
      Db.require(
          !ext.isBlank() && date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"),
          "Invalid Open Prices observation");
      int n =
          db.update(
              "INSERT IGNORE INTO"
                  + " external_price_records(source_id,external_id,product_code,location_id,observation_date,raw_data)"
                  + " VALUES('open-prices',?,?,?,?,?)",
              ext,
              barcode,
              p.path("location_id").asText(),
              date,
              p.toString());
      count += n;
    }
    // Observations remain isolated until a curator verifies currency, local store/product mapping
    // and licence compatibility.
    return count;
  }

  public int sync() {
    int count = 0;
    for (var p :
        db.rows(
            "SELECT i.value FROM product_identifiers i JOIN products p ON p.id=i.product_id WHERE"
                + " p.synthetic=false LIMIT 10"))
      count += observations(Db.str(p, "value"));
    return count;
  }
}
