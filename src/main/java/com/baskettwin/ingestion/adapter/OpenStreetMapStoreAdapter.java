package com.baskettwin.ingestion.adapter;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.SourceHttp;
import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class OpenStreetMapStoreAdapter implements StoreLocationAdapter {
  private final Db db;
  private final SourceHttp http;
  private final boolean enabled;
  private final String endpoint;
  private final TransactionTemplate tx;

  public OpenStreetMapStoreAdapter(
      Db db,
      SourceHttp http,
      TransactionTemplate tx,
      @Value("${app.osm-enabled}") boolean enabled,
      @Value("${app.overpass-url}") String endpoint) {
    this.db = db;
    this.http = http;
    this.tx = tx;
    this.enabled = enabled;
    this.endpoint = endpoint;
  }

  public String id() {
    return "osm";
  }

  public Set<String> capabilities() {
    return Set.of("BOUNDED_STORE_DISCOVERY", "PERSISTENT_CACHE");
  }

  public String scope() {
    return "STORE_LOCATIONS";
  }

  public boolean enabled() {
    return enabled;
  }

  public synchronized int discover(double lat, double lon, double radius) {
    Db.require(enabled, "OSM discovery is disabled");
    Db.require(
        Double.isFinite(lat)
            && Double.isFinite(lon)
            && lat >= -90
            && lat <= 90
            && lon >= -180
            && lon <= 180
            && radius >= .1
            && radius <= 5,
        "Discovery is limited to 0.1–5 km");
    Db.require(
        !Objects.toString(URI.create(endpoint).getHost(), "").equals("overpass-api.de"),
        "Configure a permitted Overpass instance; the main public instance restricts consumer"
            + " application use");
    String key = String.format(Locale.ROOT, "%.3f:%.3f:%.1f", lat, lon, radius);
    if (!db.rows(
            "SELECT cache_key FROM store_discovery_cache WHERE cache_key=? AND"
                + " refreshed_at>DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 DAY)",
            key)
        .isEmpty()) return 0;
    String query =
        String.format(
            Locale.ROOT,
            "[out:json][timeout:25];nwr[shop~\"^(supermarket|grocery|convenience)$\"](around:%.0f,%.5f,%.5f);out"
                + " center tags;",
            radius * 1000,
            lat,
            lon);
    var result =
        http.post(
            id(),
            endpoint,
            "data=" + java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8),
            10000);
    Db.require(
        result.path("elements").isArray() && !result.has("remark"), "Incomplete Overpass response");
    return Objects.requireNonNull(
        tx.execute(
            status -> {
              int count = 0;
              for (JsonNode n : result.path("elements")) {
                JsonNode t = n.path("tags");
                double y =
                    n.has("lat")
                        ? n.path("lat").asDouble()
                        : n.path("center").path("lat").asDouble(Double.NaN);
                double x =
                    n.has("lon")
                        ? n.path("lon").asDouble()
                        : n.path("center").path("lon").asDouble(Double.NaN);
                if (!Double.isFinite(x) || !Double.isFinite(y)) continue;
                String external = n.path("type").asText() + "/" + n.path("id").asText();
                var old =
                    db.rows(
                        "SELECT store_id FROM external_store_mappings WHERE source_id='osm' AND"
                            + " external_id=?",
                        external);
                String name = t.path("name").asText(t.path("brand").asText("Grocery store"));
                if (name.length() > 150) name = name.substring(0, 150);
                String address =
                    (t.path("addr:street").asText() + " " + t.path("addr:housenumber").asText())
                        .trim();
                if (address.isBlank()) address = "Address not provided in OSM";
                if (address.length() > 300) address = address.substring(0, 300);
                String brand = t.path("brand").asText();
                Long chain = null;
                if (!brand.isBlank() && brand.length() <= 100) {
                  db.update("INSERT IGNORE INTO retail_chains(name) VALUES(?)", brand);
                  chain = Db.id(db.one("SELECT id FROM retail_chains WHERE name=?", brand), "id");
                }
                long store;
                if (old.isEmpty()) {
                  store =
                      db.insert(
                          "INSERT INTO"
                              + " stores(chain_id,name,address,city,postal_code,latitude,longitude,last_synced_at)"
                              + " VALUES(?,?,?,?,?,?,?,CURRENT_TIMESTAMP(6))",
                          chain,
                          name,
                          address,
                          t.path("addr:city").asText(""),
                          t.path("addr:postcode").asText(""),
                          y,
                          x);
                  db.update(
                      "INSERT INTO external_store_mappings(source_id,external_id,store_id)"
                          + " VALUES('osm',?,?)",
                      external,
                      store);
                  count++;
                } else {
                  store = Db.id(old.getFirst(), "storeId");
                  db.update(
                      "UPDATE stores SET"
                          + " chain_id=?,name=?,address=?,latitude=?,longitude=?,last_synced_at=CURRENT_TIMESTAMP(6)"
                          + " WHERE id=?",
                      chain,
                      name,
                      address,
                      y,
                      x,
                      store);
                }
              }
              db.update(
                  "INSERT INTO store_discovery_cache(cache_key) VALUES(?) ON DUPLICATE KEY UPDATE"
                      + " refreshed_at=CURRENT_TIMESTAMP(6)",
                  key);
              return count;
            }));
  }

  public int sync() {
    return discover(47.4979, 19.0402, 3);
  }
}
