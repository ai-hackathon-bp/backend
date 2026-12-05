package com.baskettwin.ingestion.live;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Component;

@Component
public class RetailParser {
  private final ObjectMapper json;

  public RetailParser(ObjectMapper json) {
    this.json = json;
  }

  public List<LiveCatalog.Listing> parse(String source, String html, String url, Instant now) {
    Document doc = Jsoup.parse(html, url);
    var rows = new ArrayList<LiveCatalog.Listing>();
    try {
      if (source.equals("lidl"))
        for (var element : doc.select("[data-grid-data]"))
          lidl(json.readTree(element.attr("data-grid-data")), rows, url, now);
      else if (source.equals("penny")) {
        var script = doc.selectFirst("script#__NUXT_DATA__");
        if (script != null) {
          JsonNode pool = json.readTree(script.data());
          for (int i = 0; i < pool.size(); i++)
            if (pool.get(i).has("productId") && pool.get(i).has("price"))
              penny(resolve(pool, i, new HashSet<>(), 0), rows, now);
        }
      } else if (source.equals("groby")) {
        for (var script : doc.select("script"))
          if (script.data().stripLeading().startsWith("__NEXT_DATA__ =")) {
            var value = json.readTree(script.data().substring(script.data().indexOf('=') + 1));
            groby(value, rows, now);
          }
      } else
        for (var script : doc.select("script[type=application/ld+json]")) {
          structured(json.readTree(script.data()), rows, url, now);
        }
    } catch (java.io.IOException | IllegalArgumentException ex) {
      throw new IllegalStateException(
          "Retailer structured-data schema changed; no guessed prices imported");
    }
    return rows;
  }

  private void lidl(JsonNode p, List<LiveCatalog.Listing> rows, String page, Instant now) {
    String name = p.path("fullTitle").asText(p.path("title").asText()),
        id = p.path("productId").asText();
    if (id.isBlank() || name.isBlank()) return;
    String url = safeUrl("https://www.lidl.hu", p.path("canonicalUrl").asText(), page);
    p.path("regionsPrices")
        .fields()
        .forEachRemaining(
            region -> {
              JsonNode normal = region.getValue().path("currentPrice"),
                  loyal = region.getValue().path("currentLidlPlusPrice").path("price");
              addLidl(
                  rows,
                  p,
                  normal,
                  id + ":" + region.getKey() + ":regular",
                  name,
                  url,
                  "PROMOTION",
                  region.getKey(),
                  now);
              addLidl(
                  rows,
                  p,
                  loyal,
                  id + ":" + region.getKey() + ":loyalty",
                  name,
                  url,
                  "LOYALTY",
                  region.getKey(),
                  now);
            });
  }

  private void addLidl(
      List<LiveCatalog.Listing> rows,
      JsonNode product,
      JsonNode price,
      String id,
      String name,
      String url,
      String type,
      String region,
      Instant now) {
    if (!price.path("currencyCode").asText().equals("HUF") || !price.path("price").isNumber())
      return;
    String label =
        price
            .path("packaging")
            .path("text")
            .asText(product.path("packaging").path("text").asText());
    rows.add(
        new LiveCatalog.Listing(
            id,
            name,
            price.path("price").decimalValue(),
            type,
            "PROMOTION_REGION",
            label,
            url,
            date(price.path("startDate").asText(), now, false),
            date(
                price.path("endDateExclusive").asText(price.path("endDate").asText()),
                now.plusSeconds(86400),
                true),
            "Lidl published region "
                + region
                + "; participating stores and stock require checking"
                + (type.equals("LOYALTY") ? "; Lidl Plus required" : "")));
  }

  private void penny(JsonNode p, List<LiveCatalog.Listing> rows, Instant now) {
    var price = p.path("price");
    String id = p.path("sku").asText();
    if (id.isBlank()) return;
    for (String kind : List.of("regular", "loyalty")) {
      var amount = price.path(kind).path("value");
      if (!amount.isNumber()) continue;
      rows.add(
          new LiveCatalog.Listing(
              id + ":" + kind,
              p.path("name").asText(),
              amount.decimalValue().movePointLeft(2),
              kind.equals("loyalty") ? "LOYALTY" : "PROMOTION",
              "PROMOTION_REGION",
              p.path("amount").asText() + " " + p.path("volumeLabelShort").asText(),
              "https://www.penny.hu/products/" + p.path("slug").asText(),
              date(price.path("validityStart").asText(), now, false),
              date(price.path("validityEnd").asText(), now.plusSeconds(86400), true),
              "Published promotional offer; participating stores and stock require checking"
                  + (kind.equals("loyalty") ? "; PENNY card required" : "")));
    }
  }

  private void groby(JsonNode value, List<LiveCatalog.Listing> rows, Instant now) {
    if (value.isObject() && value.has("smarturl") && value.has("price") && value.has("name")) {
      String id = value.path("id").asText(),
          url =
              safeUrl(
                  "https://www.groby.hu", value.path("smarturl").asText(), "https://www.groby.hu/");
      if (value.path("price").isNumber())
        rows.add(
            new LiveCatalog.Listing(
                id + ":regular",
                value.path("name").asText(),
                value.path("price").decimalValue(),
                "REGULAR",
                "ONLINE_STORE",
                "",
                url,
                now,
                now.plusSeconds(86400),
                "Online price; delivery/address and bottle-return charges must be checked"));
      if (value.path("special_price").isNumber())
        rows.add(
            new LiveCatalog.Listing(
                id + ":promotion",
                value.path("name").asText(),
                value.path("special_price").decimalValue(),
                "PROMOTION",
                "ONLINE_STORE",
                "",
                url,
                date(value.path("special_from_date").asText(), now, false),
                date(value.path("special_to_date").asText(), now.plusSeconds(86400), true),
                "Online promotion; delivery/address and bottle-return charges must be checked"));
    } else if (value.isContainerNode()) for (JsonNode child : value) groby(child, rows, now);
  }

  private void structured(JsonNode p, List<LiveCatalog.Listing> rows, String url, Instant now) {
    if (p.isArray()) {
      p.forEach(n -> structured(n, rows, url, now));
      return;
    }
    if (p.has("@graph")) structured(p.path("@graph"), rows, url, now);
    if (!"Product".equals(p.path("@type").asText())) return;
    JsonNode offers = p.path("offers");
    if (!offers.isArray()) offers = json.createArrayNode().add(offers);
    for (var offer : offers) {
      if (!"HUF".equals(offer.path("priceCurrency").asText()) || !offer.hasNonNull("price"))
        continue;
      String id = p.path("sku").asText(LiveCatalog.hash(url));
      BigDecimal amount = new BigDecimal(offer.path("price").asText());
      // Do not infer in-store availability or long validity from webshop metadata.
      Instant until = date(offer.path("priceValidUntil").asText(), now.plusSeconds(86400), true);
      if (until.isAfter(now.plusSeconds(86400))) until = now.plusSeconds(86400);
      rows.add(
          new LiveCatalog.Listing(
              id + ":regular",
              p.path("name").asText(),
              amount,
              "REGULAR",
              "ONLINE_STORE",
              "",
              url,
              now,
              until,
              "Webshop price only; delivery, address, deposits and any conditions require"
                  + " checking"));
    }
  }

  private JsonNode resolve(JsonNode pool, int index, Set<Integer> seen, int depth) {
    if (index < 0 || index >= pool.size() || depth > 20 || !seen.add(index))
      return NullNode.instance;
    JsonNode value = pool.get(index), result = value;
    if (value.isObject()) {
      ObjectNode out = json.createObjectNode();
      value
          .fields()
          .forEachRemaining(
              e ->
                  out.set(
                      e.getKey(),
                      e.getValue().isIntegralNumber()
                          ? resolve(pool, e.getValue().asInt(), new HashSet<>(seen), depth + 1)
                          : e.getValue()));
      result = out;
    } else if (value.isArray()) {
      if (value.size() == 2
          && List.of("Ref", "Reactive", "ShallowRef").contains(value.get(0).asText()))
        return resolve(pool, value.get(1).asInt(), seen, depth + 1);
      ArrayNode out = json.createArrayNode();
      for (var v : value)
        out.add(
            v.isIntegralNumber() ? resolve(pool, v.asInt(), new HashSet<>(seen), depth + 1) : v);
      result = out;
    }
    return result;
  }

  public static Instant date(String text, Instant fallback, boolean end) {
    if (text == null || text.isBlank() || text.equals("null")) return fallback;
    try {
      return Instant.parse(text);
    } catch (Exception ignored) {
    }
    try {
      return OffsetDateTime.parse(text).toInstant();
    } catch (Exception ignored) {
    }
    try {
      var d = LocalDate.parse(text.substring(0, 10));
      return (end ? d.plusDays(1) : d).atStartOfDay(ZoneId.of("Europe/Budapest")).toInstant();
    } catch (Exception ignored) {
      return fallback;
    }
  }

  private static String safeUrl(String origin, String path, String fallback) {
    try {
      var url = java.net.URI.create(origin + "/").resolve(path);
      return url.getHost().equals(java.net.URI.create(origin).getHost())
              && url.getScheme().equals("https")
          ? url.toString()
          : fallback;
    } catch (Exception e) {
      return fallback;
    }
  }
}
