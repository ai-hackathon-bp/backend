package com.baskettwin.ingestion.adapter;

import com.baskettwin.ingestion.*;
import com.baskettwin.ingestion.live.*;
import com.baskettwin.pricing.BasketCalculator;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class GVHArfigyeloAdapter implements PriceSourceAdapter {
  private static final String BASE = "https://arfigyelo.gvh.hu";
  private final RetailHttp http;
  private final LiveCatalog catalog;
  private final PriceImportService importer;
  private final LiveSettings config;

  public GVHArfigyeloAdapter(
      RetailHttp http, LiveCatalog catalog, PriceImportService importer, LiveSettings config) {
    this.http = http;
    this.catalog = catalog;
    this.importer = importer;
    this.config = config;
  }

  public String id() {
    return "gvh";
  }

  public String scope() {
    return "PHYSICAL_STORE";
  }

  public Set<String> capabilities() {
    return Set.of(
        "REAL_SHOPS",
        "REAL_CATALOG",
        "SHOP_SPECIFIC_PRICES",
        "DAILY",
        "BOUNDED_REGION",
        "SAMPLE_REFRESH",
        "FULL_CATALOG",
        "RESUMABLE");
  }

  public boolean enabled() {
    return config.sourceEnabled(id());
  }

  public int sync() {
    return sync(false);
  }

  @org.springframework.beans.factory.annotation.Autowired private FullCatalogCollector full;

  public int sync(boolean sample) {
    if (!enabled()) throw new IllegalStateException("GVH live source is disabled");
    config.validate();
    if (!sample && full != null) return full.sync(id());
    var chains = new HashMap<String, String>();
    for (var c : http.json(BASE + "/api/chain-stores").path("chainStores"))
      chains.put(c.path("uuid").asText(), c.path("name").asText());
    var shops = http.json(BASE + "/api/shops").path("shops");
    if (chains.isEmpty() || !shops.isArray() || shops.isEmpty())
      throw new IllegalStateException("GVH shop schema changed or returned empty data");
    var nearby = new ArrayList<JsonNode>();
    var storeIds = new HashMap<String, Long>();
    for (var shop : shops) {
      String chain = chains.get(shop.path("chainStoreUuid").asText());
      if (chain == null) continue;
      if (distance(shop) <= config.radius) nearby.add(shop);
    }
    nearby.sort(Comparator.comparingDouble(this::distance));
    var selected =
        nearby.stream()
            .limit(sample ? Math.min(5, config.maxStores) : config.maxStores)
            .map(s -> s.path("uuid").asText())
            .toList();
    for (var shop : nearby)
      if (selected.contains(shop.path("uuid").asText()))
        storeIds.put(
            shop.path("uuid").asText(),
            catalog.store(shop, chains.get(shop.path("chainStoreUuid").asText())));
    if (selected.isEmpty())
      throw new IllegalStateException(
          "No GVH shops inside configured area; adjust coordinates/radius");
    var categories = new ArrayList<JsonNode>();
    leaves(http.json(BASE + "/api/categories").path("categories"), categories);
    if (categories.isEmpty()) throw new IllegalStateException("GVH category schema changed");
    categories.sort(Comparator.comparingInt(c -> priority(c.path("path").asText())));
    var seen = new HashSet<String>();
    int imported = 0, limit = sample ? 3 : config.maxProducts;
    var discovered = new LinkedHashMap<Long, Map<String, LiveCatalog.GvhSku>>();
    String selectedParam = URLEncoder.encode(String.join(",", selected), StandardCharsets.UTF_8);
    Instant now = Instant.now();
    LocalDate today = LocalDate.now(ZoneId.of("Europe/Budapest"));
    Instant from = today.atStartOfDay(ZoneId.of("Europe/Budapest")).toInstant(),
        until = today.plusDays(1).atStartOfDay(ZoneId.of("Europe/Budapest")).toInstant();
    int pages = 0;
    outer:
    for (var category : categories)
      for (int offset = 0; offset < 10000; offset += 100) {
        if (++pages > config.maxPages) break outer;
        var response =
            http.json(
                BASE
                    + "/api/products-by-category/"
                    + category.path("id").asText()
                    + "?limit=100&offset="
                    + offset
                    + "&shopIds="
                    + selectedParam);
        var products = response.path("products");
        if (!products.isArray()) throw new IllegalStateException("GVH product schema changed");
        if (products.isEmpty()) break;
        for (var p : products) {
          String external = p.path("id").asText();
          if (!seen.add(external)) continue;
          long product = catalog.product(p);
          discovered
              .computeIfAbsent(product, k -> new LinkedHashMap<>())
              .put(external, new LiveCatalog.GvhSku(external, p.path("returnFee").asText("0")));
          if (seen.size() >= limit) break outer;
        }
        if (offset + products.size() >= response.path("count").asInt(products.size())) break;
      }
    if (seen.isEmpty())
      throw new IllegalStateException("GVH returned no products in the configured region");
    for (var entry : discovered.entrySet()) {
      long product = entry.getKey();
      var skus = entry.getValue();
      for (var known : catalog.gvhSkus(product)) skus.putIfAbsent(known.externalId(), known);
      Instant snapshotStarted = Instant.now();
      var rows = new ArrayList<Map<String, String>>();
      for (var sku : skus.values()) {
        String external = sku.externalId();
        String url =
            BASE
                + "/api/product/"
                + URLEncoder.encode(external, StandardCharsets.UTF_8)
                + "/shop/"
                + selectedParam;
        var quotes = http.json(url).path("shops");
        if (!quotes.isArray()) throw new IllegalStateException("GVH shop-price schema changed");
        validateQuotes(quotes, selected);
        for (var shop : quotes) {
          String shopId = shop.path("shopUuid").asText();
          if (!selected.contains(shopId)) continue;
          for (var price : shop.path("prices")) {
            String type =
                switch (price.path("type").asText()) {
                  case "NORMAL" -> "REGULAR";
                  case "DISCOUNTED" -> "PROMOTION";
                  case "LOYALTY" -> "LOYALTY";
                  default -> "";
                };
            if (type.isEmpty()
                || !price.path("amount").isNumber()
                || price.path("amount").decimalValue().signum() <= 0) continue;
            var row = new LinkedHashMap<String, String>();
            row.put(
                "externalId",
                LiveCatalog.hash(
                    external
                        + ":"
                        + product
                        + ":"
                        + shopId
                        + ":"
                        + today
                        + ":"
                        + type
                        + ":"
                        + price.path("amount").asText()
                        + ":"
                        + sku.deposit()));
            row.put("productId", Long.toString(product));
            row.put("storeId", Long.toString(storeIds.get(shopId)));
            row.put("amount", price.path("amount").asText());
            row.put("deposit", sku.deposit());
            row.put("currency", "HUF");
            row.put("scope", "PHYSICAL_STORE");
            row.put("priceType", type);
            row.put("membershipRequired", Boolean.toString(type.equals("LOYALTY")));
            row.put("observedAt", now.toString());
            row.put("validFrom", from.toString());
            row.put("validUntil", until.toString());
            row.put(
                "sourceUrl",
                BASE
                    + "/api/product/"
                    + URLEncoder.encode(external, StandardCharsets.UTF_8)
                    + "/shop/"
                    + URLEncoder.encode(shopId, StandardCharsets.UTF_8));
            row.put("quality", "VERIFIED");
            row.put("synthetic", "false");
            row.put("availability", "UNKNOWN");
            rows.add(row);
          }
        }
      }
      var result =
          importer.reconcileSnapshot(
              id(), product, selected.stream().map(storeIds::get).toList(), rows, snapshotStarted);
      if (!result.errors().isEmpty())
        throw new IllegalStateException(
            "GVH rows failed validation: " + result.errors().getFirst().message());
      imported += result.imported();
    }
    return imported;
  }

  public static void validateQuotes(JsonNode quotes, List<String> selected) {
    var seen = new HashSet<String>();
    for (var shop : quotes) {
      var identifier = shop.path("shopUuid");
      if (!identifier.isTextual() || identifier.asText().isBlank())
        throw new IllegalStateException(
            "GVH shop-price identity schema changed; previous offers retained");
      if (!selected.contains(identifier.asText())) continue;
      if (!seen.add(identifier.asText()) || !shop.path("prices").isArray())
        throw new IllegalStateException(
            "GVH shop-price list schema changed; previous offers retained");
      for (var price : shop.path("prices")) {
        if (!List.of("NORMAL", "DISCOUNTED", "LOYALTY").contains(price.path("type").asText())
            || !price.path("amount").isNumber()
            || price.path("amount").decimalValue().signum() <= 0)
          throw new IllegalStateException("GVH price schema changed; previous offers retained");
      }
    }
  }

  private double distance(JsonNode s) {
    return BasketCalculator.distance(
        config.latitude,
        config.longitude,
        s.path("location").path("latitude").asDouble(),
        s.path("location").path("longitude").asDouble());
  }

  private static void leaves(JsonNode nodes, List<JsonNode> result) {
    for (var n : nodes)
      if (n.path("categoryNodes").isEmpty()) result.add(n);
      else leaves(n.path("categoryNodes"), result);
  }

  private static int priority(String path) {
    if (path.contains("uht_28")) return 0;
    if (path.contains("/tojasok/")) return 1;
    if (path.contains("kenyer")) return 2;
    if (path.contains("kola")) return 3;
    return 4;
  }
}
