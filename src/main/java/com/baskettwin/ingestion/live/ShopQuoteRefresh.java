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
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(ShopQuoteRefresh.class);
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
            .rows(
                "SELECT external_id,store_id,r.name chain FROM external_store_mappings m JOIN"
                    + " stores s ON s.id=m.store_id LEFT JOIN retail_chains r ON r.id=s.chain_id"
                    + " WHERE m.source_id='gvh'")
            .stream()
            .filter(m -> shops.contains(Db.id(m, "storeId")))
            .toList();
    for (long product : products.stream().distinct().limit(40).toList()) {
      var source =
          db.rows(
              "SELECT external_id,raw_data FROM external_product_mappings WHERE source_id='gvh' AND"
                  + " product_id=?",
              product);
      if (source.isEmpty()) continue;
      // Chain metadata narrows quote requests only; it is never promoted to physical price/stock.
      var declaredChains = new HashSet<String>();
      boolean completeChainMetadata = true;
      var aliasChains = new HashMap<String, Set<String>>();
      for (var mapping : source) {
        try {
          var metadata = json.readTree(Db.str(mapping, "rawData"));
          var chains =
              metadata.has("pricesOfChainStores")
                  ? metadata.path("pricesOfChainStores")
                  : metadata.path("chainStores");
          boolean known = chains.isArray() && !chains.isEmpty();
          var names = new HashSet<String>();
          for (var chain : chains) {
            String name =
                com.baskettwin.product.ProductNormalizer.normalize(chain.path("name").asText());
            if (name.isBlank()) known = false;
            else {
              declaredChains.add(name);
              names.add(name);
            }
          }
          if (known) aliasChains.put(Db.str(mapping, "externalId"), names);
          else completeChainMetadata = false;
        } catch (Exception ex) {
          completeChainMetadata = false;
        }
      }
      var productMappings =
          completeChainMetadata
              ? mappings.stream()
                  .filter(
                      m ->
                          Db.str(m, "chain").isBlank()
                              || declaredChains.contains(
                                  com.baskettwin.product.ProductNormalizer.normalize(
                                      Db.str(m, "chain"))))
                  .toList()
              : mappings;
      for (int offset = 0; offset < productMappings.size(); offset += 100) {
        var group = productMappings.subList(offset, Math.min(offset + 100, productMappings.size()));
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
          Instant snapshotStarted = Instant.now();
          var rows = new ArrayList<Map<String, String>>();
          for (var sourceMapping : source) {
            if (System.nanoTime() >= deadline)
              throw new IllegalStateException("Quote refresh deadline");
            var names = aliasChains.get(Db.str(sourceMapping, "externalId"));
            var aliasGroup =
                names == null
                    ? group
                    : group.stream()
                        .filter(
                            m ->
                                Db.str(m, "chain").isBlank()
                                    || names.contains(
                                        com.baskettwin.product.ProductNormalizer.normalize(
                                            Db.str(m, "chain"))))
                        .toList();
            if (aliasGroup.isEmpty()) continue;
            var aliasExternal =
                aliasGroup.stream().map(m -> Db.str(m, "externalId")).sorted().toList();
            String productExternal = Db.str(sourceMapping, "externalId"),
                base =
                    "https://arfigyelo.gvh.hu/api/product/"
                        + URLEncoder.encode(productExternal, StandardCharsets.UTF_8)
                        + "/shop/";
            var quotes =
                http.interactiveJson(
                        base
                            + URLEncoder.encode(
                                String.join(",", aliasExternal), StandardCharsets.UTF_8),
                        deadline)
                    .path("shops");
            if (!quotes.isArray()) throw new IllegalStateException("Invalid GVH quote response");
            GVHArfigyeloAdapter.validateQuotes(quotes, aliasExternal);
            var raw = json.readTree(Db.str(sourceMapping, "rawData"));
            String deposit = raw.path("returnFee").asText("0");
            Instant now = Instant.now();
            var day = LocalDate.now(ZoneId.of("Europe/Budapest"));
            Instant from = day.atStartOfDay(ZoneId.of("Europe/Budapest")).toInstant(),
                until = day.plusDays(1).atStartOfDay(ZoneId.of("Europe/Budapest")).toInstant();
            for (var shop : quotes) {
              String externalShop = shop.path("shopUuid").asText();
              var mapped =
                  aliasGroup.stream()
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
                            + product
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
          log.warn(
              "quote_refresh product={} shops={} failure={}",
              product,
              group.size(),
              ex.getClass().getSimpleName());
          warnings.add(
              "Exact shop quotes could not be refreshed for a selected product; existing valid"
                  + " observations remain usable.");
          if (System.nanoTime() >= deadline) return warnings.stream().distinct().toList();
          // A failed product/shop group must not prevent other intentions receiving valid quotes.
        }
      }
    }
    return warnings.stream().distinct().toList();
  }
}
