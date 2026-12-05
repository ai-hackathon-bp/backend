package com.baskettwin.config;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.adapter.DemoPriceSourceAdapter;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(100)
public class DemoRefresh implements ApplicationRunner {
  private final Db db;
  private final DemoPriceSourceAdapter demo;

  public DemoRefresh(Db db, DemoPriceSourceAdapter demo) {
    this.db = db;
    this.demo = demo;
  }

  public void run(ApplicationArguments args) {
    if (demo.enabled()
        && !db.rows(
                "SELECT c.id FROM current_offers c JOIN price_observations p ON"
                    + " p.id=c.observation_id WHERE p.source_id='demo' AND"
                    + " (p.observed_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 24 HOUR) OR"
                    + " p.valid_until<CURRENT_TIMESTAMP(6)) LIMIT 1")
            .isEmpty()) demo.sync();
  }
}
