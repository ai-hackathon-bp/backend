package com.baskettwin.ingestion.live;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LiveSettings {
  @Value("${app.live.enabled:false}")
  public boolean enabled;

  @Value("${app.live.catalog:false}")
  public boolean catalog;

  @Value("${app.live.dev-tools:false}")
  public boolean devTools;

  @Value("${app.live.sources:gvh,lidl,penny,auchan,coop-online,groby,spar}")
  public String sources;

  @Value("${app.live.max-products:400}")
  public int maxProducts;

  @Value("${app.live.max-stores:60}")
  public int maxStores;

  @Value("${app.live.max-pages:12}")
  public int maxPages;

  @Value("${app.live.latitude:47.4979}")
  public double latitude;

  @Value("${app.live.longitude:19.0402}")
  public double longitude;

  @Value("${app.live.radius-km:5}")
  public double radius;

  @Value("${app.live.cron:0 15 6 * * *}")
  public String cron;

  @Value("${app.live.on-startup:false}")
  public boolean onStartup;

  public boolean sourceEnabled(String id) {
    return enabled
        && java.util.Arrays.stream(sources.split(",")).map(String::trim).anyMatch(id::equals);
  }

  public void validate() {
    if (maxProducts < 1
        || maxProducts > 10000
        || maxStores < 1
        || maxStores > 300
        || maxPages < 1
        || maxPages > 100
        || !Double.isFinite(latitude)
        || !Double.isFinite(longitude)
        || latitude < 45
        || latitude > 49
        || longitude < 16
        || longitude > 23
        || !Double.isFinite(radius)
        || radius < .1
        || radius > 20)
      throw new IllegalStateException("Invalid live-source crawl bounds (Hungary, radius <=20 km)");
  }
}
