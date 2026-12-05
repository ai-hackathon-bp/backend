package com.baskettwin.ingestion.live;

import com.baskettwin.common.Db;
import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.net.URI;
import java.time.*;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.springframework.stereotype.Service;

@Service
public class FullCatalogCollector {
  @org.springframework.beans.factory.annotation.Autowired private Db db;
  @org.springframework.beans.factory.annotation.Autowired private LiveSettings settings;
  private final RetailHttp http;
  private final RetailParser parser;
  private final LiveCatalog catalog;
  private final CatalogCrawl crawl;
  private final ObjectMapper json;

  public FullCatalogCollector(
      RetailHttp h, RetailParser p, LiveCatalog c, CatalogCrawl q, ObjectMapper j) {
    http = h;
    parser = p;
    catalog = c;
    crawl = q;
    json = j;
    db = q.database();
    settings = new LiveSettings();
  }

  private static final String GVH = "https://arfigyelo.gvh.hu";

  public int sync(String source) {
    try (var budget = new CrawlBudget(db, source, settings, () -> crawl.begin(source))) {
      long run = budget.crawlId();
      try {
        switch (source) {
          case "gvh" -> seedGvh(run);
          case "groby" -> crawl.add(run, "https://api.groby.hu/graphql?page=1", "GROBY");
          case "lidl" -> crawl.add(run, "https://www.lidl.hu/static/sitemap.xml", "SITEMAP");
          case "penny" -> crawl.add(run, "https://www.penny.hu/sitemap.xml", "SITEMAP");
          case "auchan" -> {
            crawl.add(run, "https://auchan.hu/sitemap.xml", "SITEMAP");
            crawl.add(run, "https://auchan.hu/api/v2/products?itemsPerPage=100&page=1", "AUCHAN");
          }
          case "coop-online" -> {
            crawl.add(run, "https://www.cooponline.hu/sitemap.xml", "SITEMAP");
            crawl.add(run, "https://www.cooponline.hu/", "DISCOVERY");
          }
          case "spar" -> crawl.add(run, "https://www.spar.hu/", "DISCOVERY");
          default -> throw new IllegalArgumentException("Unknown full catalog source");
        }
        Map<String, Object> page;
        while ((page = crawl.next(run)) != null) {
          if (Thread.currentThread().isInterrupted())
            throw new IllegalStateException(
                "Catalog paused by shutdown; durable frontier will resume");
          try {
            process(source, run, page);
          } catch (CrawlBudget.Stop ex) {
            if (Set.of(
                    "MAX_RUNTIME_REACHED",
                    "MAX_REQUESTS_REACHED",
                    "MAX_PAGES_REACHED",
                    "CANCELLED",
                    "NO_NEW_PRODUCTS",
                    "RATE_LIMITED")
                .contains(ex.reason)) crawl.paused(page);
            else crawl.failed(run, page, ex);
            throw ex;
          } catch (RetailHttp.MissingResource ex) {
            if (Db.str(page, "kind").equals("PRODUCT")) crawl.unavailable(page, ex.getMessage());
            else crawl.failed(run, page, ex);
          } catch (RetailHttp.TransientFailure ex) {
            crawl.failed(run, page, ex);
            break;
          } catch (Exception ex) {
            crawl.failed(run, page, ex);
          }
        }
        int count = crawl.finish(run);
        budget.stopped("COMPLETED");
        return count;
      } catch (RuntimeException ex) {
        budget.stopped(
            ex instanceof CrawlBudget.Stop stop
                ? stop.reason
                : Thread.currentThread().isInterrupted() ? "CANCELLED" : "SOURCE_ERROR");
        crawl.interrupted(run, ex);
        throw ex;
      }
    }
  }

  private void seedGvh(long run) {
    var chains = new HashMap<String, String>();
    for (var c : http.json(GVH + "/api/chain-stores").path("chainStores"))
      chains.put(c.path("uuid").asText(), c.path("name").asText());
    var shops = http.json(GVH + "/api/shops").path("shops");
    if (!shops.isArray() || shops.isEmpty())
      throw new IllegalStateException("GVH shops unavailable");
    for (var shop : shops) {
      String chain = chains.get(shop.path("chainStoreUuid").asText());
      if (chain != null) catalog.store(shop, chain);
    }
    seedCategories(run, http.json(GVH + "/api/categories").path("categories"));
  }

  private void seedCategories(long run, JsonNode nodes) {
    if (!nodes.isArray()) throw new IllegalStateException("GVH categories schema changed");
    for (var c : nodes)
      if (c.path("categoryNodes").isEmpty())
        crawl.add(
            run,
            GVH + "/api/products-by-category/" + c.path("id").asText() + "?limit=100&offset=0",
            "GVH");
      else seedCategories(run, c.path("categoryNodes"));
  }

  private void process(String source, long run, Map<String, Object> task) throws Exception {
    String url = Db.str(task, "url"), kind = Db.str(task, "kind");
    if (url.contains("#")) {
      String target =
          kind.equals("COOP") ? url.replace("#?", "?").split("#", 2)[0] : url.split("#", 2)[0];
      crawl.canonicalize(run, task, target);
      return;
    }
    if (kind.equals("AUCHAN")) {
      auchan(run, task, url);
      return;
    }
    if (kind.equals("GROBY")) {
      groby(run, task, url);
      return;
    }
    String content = http.text(url);
    if (kind.equals("GVH")) {
      gvh(run, task, url, content);
      return;
    }
    if (kind.equals("SITEMAP")) {
      var doc = Jsoup.parse(content, "", Parser.xmlParser());
      if (doc.select("sitemapindex,urlset").isEmpty())
        throw new IllegalStateException("Invalid sitemap document");
      var locations = doc.select("sitemap > loc,url > loc");
      crawl.commit(
          run,
          task,
          content,
          0,
          locations.size(),
          () -> {
            for (var loc : locations) {
              String target = loc.text().trim();
              if (!sameHost(url, target)) continue;
              if (loc.parent().tagName().equals("sitemap")) {
                if (!target.contains("content-sitemap") && !target.contains("cms-sitemap"))
                  crawl.add(run, target, "SITEMAP");
              } else if (productUrl(source, target)
                  || (source.equals("coop-online")
                      && loc.parent().children().stream()
                          .anyMatch(child -> child.tagName().equals("image:image"))))
                crawl.add(run, target, "PRODUCT");
              else if (source.equals("coop-online")) crawl.add(run, target, "DISCOVERY");
            }
          });
      return;
    }
    if (kind.equals("COOP")) {
      coop(run, task, url, content);
      return;
    }
    html(source, run, task, url, content);
  }

  private void gvh(long run, Map<String, Object> task, String url, String content)
      throws Exception {
    var body = json.readTree(content);
    var products = body.path("products");
    if (!products.isArray() || !body.path("count").canConvertToInt())
      throw new IllegalStateException("GVH pagination schema changed");
    int offset = Integer.parseInt(url.substring(url.lastIndexOf("offset=") + 7)),
        total = body.path("count").asInt();
    if (products.isEmpty() && offset < total)
      throw new IllegalStateException("GVH returned an empty page before its reported total");
    Instant now = Instant.now(),
        until =
            LocalDate.now(ZoneId.of("Europe/Budapest"))
                .plusDays(1)
                .atStartOfDay(ZoneId.of("Europe/Budapest"))
                .toInstant();
    crawl.commit(
        run,
        task,
        content,
        products.size(),
        total,
        () -> {
          for (var p : products) {
            long id = catalog.product(p);
            String external = p.path("id").asText();
            crawl.product(run, external, id);
            crawl.streamProduct(run, url.substring(0, url.lastIndexOf("&offset=")), external);
            for (var chain : p.path("pricesOfChainStores"))
              for (var price : chain.path("prices")) {
                if (!price.path("amount").isNumber()
                    || price.path("amount").decimalValue().signum() <= 0) continue;
                String type =
                    price.path("type").asText().equals("LOYALTY")
                        ? "LOYALTY"
                        : price.path("type").asText().equals("NORMAL") ? "REGULAR" : "PROMOTION";
                var row =
                    new LiveCatalog.Listing(
                        external + ":" + chain.path("id").asText() + ":" + type,
                        p.path("name").asText(),
                        price.path("amount").decimalValue(),
                        type,
                        "RETAIL_CHAIN",
                        p.path("packaging").asText() + " " + p.path("unit").asText(),
                        url,
                        now,
                        until,
                        "Chain minimum for "
                            + chain.path("name").asText()
                            + "; exact shop quote required. Stock unknown.");
                catalog.linkListing("gvh", row, id);
              }
          }
          if (offset + products.size() < total)
            crawl.add(
                run,
                url.substring(0, url.lastIndexOf("offset="))
                    + "offset="
                    + (offset + products.size()),
                "GVH");
        });
  }

  private void groby(long run, Map<String, Object> task, String url) throws Exception {
    int page = Integer.parseInt(url.substring(url.lastIndexOf('=') + 1));
    String query =
        "query { products(page: "
            + page
            + ", first: 100) { paginatorInfo { total currentPage lastPage hasMorePages } products {"
            + " id name status smarturl url_key price special_price special_from_date"
            + " special_to_date price_unit price_per_unit default_quantity_name package_official_g"
            + " package_official_ml } } }";
    var body = http.postJson("https://api.groby.hu/graphql", Map.of("query", query));
    var products = body.path("data").path("products").path("products");
    if (body.has("errors") || !products.isArray())
      throw new IllegalStateException("GRoby public catalog query failed");
    var info = body.path("data").path("products").path("paginatorInfo");
    if (!info.path("total").canConvertToInt() || info.path("currentPage").asInt() != page)
      throw new IllegalStateException("GRoby pagination metadata mismatch");
    if (products.isEmpty() && info.path("hasMorePages").asBoolean())
      throw new IllegalStateException("Empty GRoby page before source total");
    crawl.commit(
        run,
        task,
        products.toString(),
        products.size(),
        info.path("total").asInt(),
        () -> {
          var unique = new HashSet<String>();
          for (var p : products) {
            String external = p.path("id").asText();
            if (!unique.add(external))
              throw new IllegalStateException("Duplicate GRoby page identity");
            String productUrl = "https://www.groby.hu/termekek/" + p.path("url_key").asText();
            String label =
                p.path("package_official_g").isNumber()
                    ? p.path("package_official_g").asText() + " g"
                    : p.path("package_official_ml").isNumber()
                        ? p.path("package_official_ml").asText() + " ml"
                        : p.path("name").asText();
            long id =
                catalog.retailerProduct(
                    "groby", external, p.path("name").asText(), label, productUrl, p);
            crawl.product(run, external, id);
            for (String field : List.of("price", "special_price"))
              if (p.path(field).isNumber() && p.path(field).decimalValue().signum() > 0) {
                Instant now = Instant.now();
                Instant from =
                    field.equals("price")
                        ? now
                        : RetailParser.date(p.path("special_from_date").asText(), now, false);
                Instant until =
                    field.equals("price")
                        ? now.plusSeconds(86400)
                        : RetailParser.date(
                            p.path("special_to_date").asText(), now.plusSeconds(86400), true);
                if (until.isAfter(now.plusSeconds(86400))) until = now.plusSeconds(86400);
                var row =
                    new LiveCatalog.Listing(
                        external + (field.equals("price") ? ":regular" : ":promotion"),
                        p.path("name").asText(),
                        p.path(field).decimalValue(),
                        field.equals("price") ? "REGULAR" : "PROMOTION",
                        "ONLINE_STORE",
                        label,
                        productUrl,
                        from,
                        until,
                        "GRoby webshop quote; source status: "
                            + p.path("status").asText()
                            + ". Delivery and deposits require checking.");
                catalog.linkListing("groby", row, id);
              }
          }
          if (info.path("hasMorePages").asBoolean())
            crawl.add(run, "https://api.groby.hu/graphql?page=" + (page + 1), "GROBY");
        });
  }

  private void auchan(long run, Map<String, Object> task, String url) throws Exception {
    int page = queryInt(url, "page");
    var body = http.auchanProducts(page);
    var products = body.path("results");
    if (!products.isArray()
        || !body.path("itemCount").isNumber()
        || body.path("currentPage").asInt() != page
        || body.path("pageCount").asInt() < page)
      throw new IllegalStateException("Auchan public pagination schema changed");
    if (products.isEmpty() && body.path("itemCount").asInt() > 0)
      throw new IllegalStateException("Auchan empty page before catalog exhaustion");
    crawl.commit(
        run,
        task,
        products.toString(),
        products.size(),
        body.path("itemCount").asInt(),
        () -> {
          var covered = new HashSet<String>();
          for (var p : products) {
            var variant = p.path("defaultVariant");
            String external = variant.path("sku").asText();
            if (external.isBlank() || !covered.add(external) || !variant.hasNonNull("name"))
              throw new IllegalStateException("Auchan missing or duplicate product identity");
            String productUrl = "https://auchan.hu/shop/-.p-" + external,
                name = variant.path("name").asText();
            var pack = variant.path("packageInfo");
            String label =
                pack.path("packageSize").asText() + " " + pack.path("packageUnit").asText();
            long id = catalog.retailerProduct("auchan", external, name, label, productUrl, p);
            crawl.product(run, external, id);
            crawl.streamProduct(run, "auchan-products", p.path("id").asText());
            var price = variant.path("price");
            if (!price.path("currency").asText().equals("HUF")) continue;
            for (String field : List.of("gross", "grossDiscounted")) {
              boolean special = field.equals("grossDiscounted");
              if (special && !price.path("isDiscounted").asBoolean()) continue;
              if (!price.path(field).isNumber() || price.path(field).decimalValue().signum() <= 0)
                continue;
              Instant now = Instant.now(),
                  from =
                      special
                          ? RetailParser.date(price.path("discountValidFrom").asText(), now, false)
                          : now,
                  until =
                      special
                          ? RetailParser.date(
                              price.path("discountValidTo").asText(), now.plusSeconds(86400), true)
                          : now.plusSeconds(86400);
              if (until.isAfter(now.plusSeconds(86400))) until = now.plusSeconds(86400);
              boolean loyalty = special && variant.path("isLoyaltyPriceValid").asBoolean();
              String type = loyalty ? "LOYALTY" : special ? "PROMOTION" : "REGULAR";
              catalog.linkListing(
                  "auchan",
                  new LiveCatalog.Listing(
                      external + ":" + type.toLowerCase(Locale.ROOT),
                      name,
                      price.path(field).decimalValue(),
                      type,
                      "ONLINE_STORE",
                      label,
                      productUrl,
                      from,
                      until,
                      "Anonymous webshop quote; delivery area, deposits and availability require"
                          + " checking."
                          + (loyalty ? " Loyalty membership required." : "")),
                  id);
            }
          }
          crawl.coveredAuchan(run, covered);
          if (page < body.path("pageCount").asInt())
            crawl.add(
                run,
                "https://auchan.hu/api/v2/products?itemsPerPage=100&page=" + (page + 1),
                "AUCHAN");
        });
  }

  private void html(String source, long run, Map<String, Object> task, String url, String content)
      throws Exception {
    var doc = Jsoup.parse(content, url);
    var rows = parser.parse(source, content, url, Instant.now());
    var catalogNodes = new ArrayList<JsonNode>();
    for (var script : doc.select("script[type=application/ld+json]")) {
      try {
        structuredProducts(json.readTree(script.data()), catalogNodes);
      } catch (Exception ignored) {
      }
    }
    for (var card : doc.select("[data-grid-data]")) {
      var raw = json.readTree(card.attr("data-grid-data"));
      if (raw.hasNonNull("productId"))
        catalogNodes.add(
            json.createObjectNode()
                .put("sku", raw.path("productId").asText())
                .put("name", raw.path("fullTitle").asText(raw.path("title").asText())));
    }
    if (Db.str(task, "kind").equals("PRODUCT") && rows.isEmpty() && catalogNodes.isEmpty())
      throw new IllegalStateException(
          "Product page has no parseable catalog metadata; retained as incomplete");
    crawl.commit(
        run,
        task,
        content,
        Math.max(rows.size(), catalogNodes.size()),
        null,
        () -> {
          for (var p : catalogNodes) {
            String external =
                p.path("sku").asText(p.path("productID").asText(LiveCatalog.hash(url)));
            String name = p.path("name").asText();
            if (name.isBlank()) continue;
            long id = catalog.retailerProduct(source, external, name, name, url, p);
            crawl.product(run, external, id);
          }
          for (var row : rows) {
            String external = row.externalId().replaceFirst(":(?:regular|promotion|loyalty)$", "");
            if (source.equals("lidl")) external = external.split(":")[0];
            long id =
                catalog.retailerProduct(
                    source, external, row.name(), row.packageLabel(), row.url(), null);
            catalog.linkListing(source, row, id);
            crawl.product(run, external, id);
            crawl.covered(run, row.url());
          }
          if (source.equals("coop-online") && content.contains("action: 'cat_art_list'"))
            crawl.add(
                run,
                url
                    + "?action=cat_art_list&ajax=1&prefix=false&source_is_cat_page=1&page=1&cat_art_list_filter_loaded=0",
                "COOP");
          for (var a : doc.select("a[href]")) {
            String next = a.absUrl("href");
            if (!sameHost(url, next)) continue;
            if (RetailPageAdapter.leafletLink(source, next))
              catalog.document(source, next, a.text().isBlank() ? "Official leaflet" : a.text());
            if (source.equals("coop-online") && categoryUrl(next) && !next.contains("?"))
              crawl.add(run, next, "DISCOVERY");
          }
        });
  }

  private void coop(long run, Map<String, Object> task, String url, String content)
      throws Exception {
    var response = json.readTree(content);
    if (!response.path("product_list_content").isTextual())
      throw new IllegalStateException("Coop category response schema changed");
    var doc = Jsoup.parse(response.path("product_list_content").asText(), url);
    var products = doc.select(".product[data-sku]");
    String base = url.substring(0, url.indexOf('?'));
    int current = queryInt(url, "page");
    int pages =
        doc.select(".page-item__last-page-text").stream()
            .mapToInt(
                e -> {
                  try {
                    return Integer.parseInt(e.text());
                  } catch (Exception ex) {
                    return current;
                  }
                })
            .max()
            .orElse(current);
    if (products.isEmpty() && current < pages)
      throw new IllegalStateException("Coop empty page before final page");
    var totalNode = doc.selectFirst(".product-num");
    if (totalNode == null || !totalNode.ownText().trim().matches("[0-9]+"))
      throw new IllegalStateException("Coop category total missing");
    int total = Integer.parseInt(totalNode.ownText().trim());
    crawl.commit(
        run,
        task,
        content,
        products.size(),
        total,
        () -> {
          for (var p : products) {
            var link = p.selectFirst(".product__name a");
            if (link == null) throw new IllegalStateException("Coop product name missing");
            String external = p.attr("data-sku"),
                name = link.text(),
                productUrl = link.absUrl("href");
            long id =
                catalog.retailerProduct("coop-online", external, name, name, productUrl, null);
            crawl.product(run, external, id);
            crawl.streamProduct(run, base, external);
            crawl.covered(run, productUrl);
            var price = p.selectFirst(".product__price-base .price-gross");
            if (price == null) price = p.selectFirst(".product__price-base-value");
            if (price != null) {
              String text = price.text().replaceAll("[^0-9,.-]", "").replace(',', '.');
              if (!text.isBlank()) {
                Instant now = Instant.now();
                var row =
                    new LiveCatalog.Listing(
                        external + ":regular",
                        name,
                        new BigDecimal(text),
                        "REGULAR",
                        "ONLINE_STORE",
                        name,
                        productUrl,
                        now,
                        now.plusSeconds(86400),
                        "Coop Online public catalog price; delivery, deposits and loyalty"
                            + " conditions require checking.");
                catalog.linkListing("coop-online", row, id);
              }
            }
          }
          if (current < pages)
            crawl.add(
                run,
                base
                    + "?action=cat_art_list&ajax=1&prefix=false&source_is_cat_page=1&page="
                    + (current + 1)
                    + "&cat_art_list_filter_loaded=0",
                "COOP");
        });
  }

  private static void structuredProducts(JsonNode n, List<JsonNode> out) {
    if (n == null) return;
    if (n.isObject() && "Product".equals(n.path("@type").asText())) out.add(n);
    else if (n.isContainerNode()) for (var c : n) structuredProducts(c, out);
  }

  private static int queryInt(String url, String key) {
    for (var part : URI.create(url).getQuery().split("&"))
      if (part.startsWith(key + "=")) return Integer.parseInt(part.substring(key.length() + 1));
    throw new IllegalArgumentException("Missing page");
  }

  public static boolean productUrl(String source, String url) {
    try {
      String p = URI.create(url).getPath();
      return switch (source) {
        case "auchan" -> p.contains(".p-");
        case "lidl" -> p.startsWith("/p/") && !p.contains("/export/");
        case "penny" -> p.startsWith("/products/");
        case "coop-online" -> p.startsWith("/spd/") || p.matches("/[A-Z0-9][A-Z0-9-]{8,}");
        default -> false;
      };
    } catch (Exception ex) {
      return false;
    }
  }

  private static boolean categoryUrl(String url) {
    try {
      String p = URI.create(url).getPath();
      return URI.create(url).getQuery() == null
          && p.matches("/[A-Z][A-Za-z0-9-]+")
          && !p.matches("/[A-Z0-9-]{9,}");
    } catch (Exception ex) {
      return false;
    }
  }

  private static boolean sameHost(String a, String b) {
    try {
      return URI.create(a).getHost().equals(URI.create(b).getHost())
          && "https".equals(URI.create(b).getScheme());
    } catch (Exception ex) {
      return false;
    }
  }
}
