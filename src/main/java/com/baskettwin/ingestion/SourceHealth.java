package com.baskettwin.ingestion;

import com.baskettwin.common.Db;
import org.springframework.boot.actuate.health.*;
import org.springframework.stereotype.Component;

@Component("sourceSynchronization")
public class SourceHealth implements HealthIndicator {
  private final Db db;

  public SourceHealth(Db db) {
    this.db = db;
  }

  public Health health() {
    return Health.up()
        .withDetail(
            "failedSources",
            db.one("SELECT COUNT(*) count FROM source_sync_state WHERE last_error IS NOT NULL")
                .get("count"))
        .withDetail(
            "note",
            "External failures retain last known good data; admin source status provides"
                + " diagnostics")
        .build();
  }
}
