package com.baskettwin.ingestion.live;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.PriceImportService;
import com.baskettwin.ingestion.adapter.GVHArfigyeloAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * National discovery and exact-shop quotes are independent; only chosen basket products need
 * quotes.
 */
@Service
public class ShopQuoteRefresh {
  private final Db db;
  private final RetailHttp http;
  private final PriceImportService importer;
  private final LiveSettings config;
  private final ObjectMapper json;

  public ShopQuoteRefresh(
      Db d, RetailHttp h, PriceImportService i, LiveSettings c, ObjectMapper j) {
    db = d;
    http = h;
    importer = i;
    config = c;
    json = j;
  }

  public List<String> refresh(List<Long> products, List<Long> shops) {
    if (!config.catalog || !config.sourceEnabled("gvh") || products.isEmpty() || shops.isEmpty())
      return List.of();
    var warnings = new ArrayList<String>();
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
    var mappings =
        db
            .rows("SELECT external_id,store_id FROM external_store_mappings WHERE source_id='gvh'")
            .stream()
            .filter(m -> shops.contains(Db.id(m, "storeId")))
            .toList();
    for (long product : products.stream().distinct().toList()) {
      var source =
          db.rows(
              "SELECT external_id,raw_data FROM external_product_mappings WHERE source_id='gvh' AND"
                  + " product_id=?",
              product);
      if (source.isEmpty()) continue;
      for (int offset = 0; offset < mappings.size(); offset += 100) {
        var group = mappings.subList(offset, Math.min(offset + 100, mappings.size()));
        var external = group.stream().map(m -> Db.str(m, "externalId")).sorted().toList();
        String key = LiveCatalog.hash(String.join(",", external));
        var checked =
            db.rows(
                "SELECT checked_at FROM shop_quote_checks WHERE product_id=? AND shops_hash=? AND"
                    + " checked_at>DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 15 MINUTE)",
                product,
                key);
        if (!checked.isEmpty()) continue;
        try {
          if (System.nanoTime() >= deadline)
            throw new IllegalStateException("Quote refresh deadline");
          String productExternal = Db.str(source.getFirst(), "externalId"),
              base =
                  "https://arfigyelo.gvh.hu/api/product/"
                      + URLEncoder.encode(productExternal, StandardCharsets.UTF_8)
                      + "/shop/";
          Instant snapshotStarted = Instant.now();
          var quotes =
              http.interactiveJson(
                      base + URLEncoder.encode(String.join(",", external), StandardCharsets.UTF_8),
                      deadline)
                  .path("shops");
          if (!quotes.isArray()) throw new IllegalStateException("Invalid GVH quote response");
          GVHArfigyeloAdapter.validateQuotes(quotes, external);
          var raw = json.readTree(Db.str(source.getFirst(), "rawData"));
          String deposit = raw.path("returnFee").asText("0");
          Instant now = Instant.now();
          var day = LocalDate.now(ZoneId.of("Europe/Budapest"));
          Instant from = day.atStartOfDay(ZoneId.of("Europe/Budapest")).toInstant(),
              until = day.plusDays(1).atStartOfDay(ZoneId.of("Europe/Budapest")).toInstant();
          var rows = new ArrayList<Map<String, String>>();
          for (var shop : quotes) {
            String externalShop = shop.path("shopUuid").asText();
            var mapped =
                group.stream()
                    .filter(m -> Db.str(m, "externalId").equals(externalShop))
                    .findFirst();
            if (mapped.isEmpty()) continue;
            for (var price : shop.path("prices")) {
              String type =
                  switch (price.path("type").asText()) {
                    case "NORMAL" -> "REGULAR";
                    case "DISCOUNTED" -> "PROMOTION";
                    case "LOYALTY" -> "LOYALTY";
                    default -> throw new IllegalStateException("Unknown quote type");
                  };
              var row = new LinkedHashMap<String, String>();
              row.put(
                  "externalId",
                  LiveCatalog.hash(
                      productExternal
                          + ":"
                          + externalShop
                          + ":"
                          + day
                          + ":"
                          + type
                          + ":"
                          + price.path("amount").asText()
                          + ":"
                          + deposit));
              row.put("productId", Long.toString(product));
              row.put("storeId", mapped.get().get("storeId").toString());
              row.put("amount", price.path("amount").asText());
              row.put("deposit", deposit);
              row.put("currency", "HUF");
              row.put("scope", "PHYSICAL_STORE");
              row.put("priceType", type);
              row.put("membershipRequired", Boolean.toString(type.equals("LOYALTY")));
              row.put("observedAt", now.toString());
              row.put("validFrom", from.toString());
              row.put("validUntil", until.toString());
              row.put("sourceUrl", base + externalShop);
              row.put("quality", "VERIFIED");
              row.put("synthetic", "false");
              row.put("availability", "UNKNOWN");
              rows.add(row);
            }
          }
          importer.reconcileSnapshot(
              "gvh",
              product,
              group.stream().map(m -> Db.id(m, "storeId")).toList(),
              rows,
              snapshotStarted);
          db.update(
              "INSERT INTO shop_quote_checks(product_id,shops_hash) VALUES(?,?) ON DUPLICATE KEY"
                  + " UPDATE checked_at=CURRENT_TIMESTAMP(6)",
              product,
              key);
        } catch (Exception ex) {
          warnings.add(
              "Exact shop quotes could not be refreshed for a selected product; existing valid"
                  + " observations remain usable.");
          return warnings;
        }
      }
    }
    return warnings.stream().distinct().toList();
  }
}
