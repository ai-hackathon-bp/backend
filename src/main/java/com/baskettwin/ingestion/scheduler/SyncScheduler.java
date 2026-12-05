package com.baskettwin.ingestion.scheduler;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.SourceRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SyncScheduler {
  private final SourceRegistry registry;
  private final Db db;
  private final boolean enabled;
  private final long staleHours;

  public SyncScheduler(
      SourceRegistry registry,
      Db db,
      @Value("${app.sync-enabled}") boolean enabled,
      @Value("${app.stale-hours}") long staleHours) {
    this.registry = registry;
    this.db = db;
    this.enabled = enabled;
    this.staleHours = staleHours;
  }

  private void sync(String id) {
    if (enabled && registry.enabled(id))
      try {
        registry.sync(id);
      } catch (RuntimeException ignored) {
        /* Registry persists failure; retain last good data. */
      }
  }

  @Scheduled(cron = "${app.store-cron}", zone = "Europe/Budapest")
  public void stores() {
    sync("osm");
  }

  @Scheduled(cron = "${app.product-cron}", zone = "Europe/Budapest")
  public void products() {
    sync("off");
  }

  @Scheduled(cron = "${app.price-cron}", zone = "Europe/Budapest")
  public void prices() {
    sync("open-prices");
  }

  @Scheduled(cron = "0 0 * * * *", zone = "Europe/Budapest")
  public void stale() {
    long count =
        ((Number)
                db.one(
                        "SELECT COUNT(*) count FROM current_offers c JOIN price_observations p ON"
                            + " p.id=c.observation_id WHERE"
                            + " p.observed_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL ? HOUR) OR"
                            + " p.valid_until<CURRENT_TIMESTAMP(6)",
                        staleHours)
                    .get("count"))
            .longValue();
    org.slf4j.LoggerFactory.getLogger(SyncScheduler.class)
        .info("stale_check observations={}", count);
  }
}
