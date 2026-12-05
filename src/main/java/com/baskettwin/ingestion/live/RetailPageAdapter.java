package com.baskettwin.ingestion.live;

import com.baskettwin.ingestion.adapter.SourceAdapter;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import org.jsoup.Jsoup;

public class RetailPageAdapter implements SourceAdapter {
  private final String id, scope;
  private final List<String> seeds;
  private final RetailHttp http;
  private final RetailParser parser;
  private final LiveCatalog catalog;
  private final LiveSettings config;

  public RetailPageAdapter(
      String id,
      String scope,
      List<String> seeds,
      RetailHttp http,
      RetailParser parser,
      LiveCatalog catalog,
      LiveSettings config) {
    this.id = id;
    this.scope = scope;
    this.seeds = seeds;
    this.http = http;
    this.parser = parser;
    this.catalog = catalog;
    this.config = config;
  }

  public String id() {
    return id;
  }

  public String scope() {
    return scope;
  }

  public boolean enabled() {
    return config.sourceEnabled(id);
  }

  public Set<String> capabilities() {
    return Set.of(
        "PUBLIC_STRUCTURED_DATA",
        "DAILY",
        id.equals("spar") ? "DOCUMENT_DISCOVERY" : "FULL_CATALOG",
        "SOURCE_LINKS",
        "SAMPLE_REFRESH");
  }

  public int sync() {
    return sync(false);
  }

  @org.springframework.beans.factory.annotation.Autowired private FullCatalogCollector full;

  public int sync(boolean sample) {
    if (!enabled()) throw new IllegalStateException("Retailer source is disabled");
    config.validate();
    if (!sample && full != null) return full.sync(id());
    var queue = new ArrayDeque<>(seeds);
    var seen = new HashSet<String>();
    var records = new HashSet<String>();
    var documents = new HashSet<String>();
    int count = 0;
    int pages = sample ? Math.min(2, seeds.size()) : config.maxPages;
    while (!queue.isEmpty() && seen.size() < pages && records.size() < config.maxProducts) {
      String url = queue.removeFirst();
      if (!seen.add(url)) continue;
      String html = http.text(url);
      var doc = Jsoup.parse(html, url);
      for (var row : parser.parse(id, html, url, Instant.now())) {
        if (records.size() >= config.maxProducts) break;
        if (records.add(row.externalId()) && catalog.listing(id, row)) count++;
      }
      for (var link : doc.select("a[href]")) {
        String next = link.absUrl("href");
        if (next.isEmpty() || !sameHost(url, next)) continue;
        if (leafletLink(id, next) && documents.add(next)) {
          catalog.document(
              id, next, link.text().isBlank() ? "Published retailer leaflet" : link.text());
          if (scope.equals("DOCUMENT_DISCOVERY")) count++;
        } else if (crawlable(next) && queue.size() < 1000 && !seen.contains(next))
          queue.addLast(next);
      }
    }
    if (count == 0)
      throw new IllegalStateException(
          "No structured offers or leaflet links found; upstream markup may have changed");
    return count;
  }

  /** A privacy-policy PDF is not a sales leaflet. Keep only identifiable offer documents. */
  public static boolean leafletLink(String source, String url) {
    try {
      String path = URI.create(url).getPath().toLowerCase(Locale.ROOT);
      if (source.equals("spar"))
        return path.matches("/ajanlatok/(spar|interspar|cityspar|egyeb)/[^/]+");
      return path.endsWith(".pdf") && path.matches(".*(szorolap|flyer|leaflet|akcio|katalogus).*");
    } catch (IllegalArgumentException ex) {
      return false;
    }
  }

  private boolean crawlable(String url) {
    String path = URI.create(url).getPath();
    return switch (id) {
      case "auchan" -> path.contains(".p-");
      case "coop-online" -> path.matches("/[A-Z0-9][A-Z0-9-]{8,}");
      case "groby" -> path.matches("/[0-9]+-[^/]+\\.html");
      case "lidl" -> path.startsWith("/p/");
      case "penny" -> path.startsWith("/products/");
      default -> false;
    };
  }

  private static boolean sameHost(String a, String b) {
    try {
      return URI.create(a).getHost().equals(URI.create(b).getHost())
          && URI.create(b).getScheme().equals("https");
    } catch (Exception e) {
      return false;
    }
  }
}
