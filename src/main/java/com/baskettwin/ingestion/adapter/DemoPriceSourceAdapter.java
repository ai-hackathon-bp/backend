package com.baskettwin.ingestion.adapter;

import com.baskettwin.common.Db;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DemoPriceSourceAdapter implements PriceSourceAdapter {
  private final Db db;
  private final boolean enabled;

  public DemoPriceSourceAdapter(Db db, @Value("${app.demo}") boolean enabled) {
    this.db = db;
    this.enabled = enabled;
  }

  public String id() {
    return "demo";
  }

  public String scope() {
    return "PHYSICAL_STORE";
  }

  public Set<String> capabilities() {
    return Set.of("SYNTHETIC_DETERMINISTIC_FIXTURES", "IMMUTABLE_REFRESH");
  }

  public boolean enabled() {
    return enabled;
  }

  @Transactional
  public int sync() {
    Db.require(enabled, "Demo source is disabled");
    int count = 0;
    String hour =
        java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.HOURS).toString();
    for (var p :
        db.rows(
            "SELECT o.* FROM current_offers c JOIN price_observations o ON o.id=c.observation_id"
                + " WHERE o.source_id='demo'")) {
      String ext =
          "refresh-"
              + hour
              + "-"
              + p.get("productId")
              + "-"
              + p.get("storeId")
              + "-"
              + p.get("membershipRequired")
              + "-"
              + p.get("priceType");
      int added =
          db.update(
              "INSERT IGNORE INTO"
                  + " price_observations(product_id,store_id,source_id,external_id,amount,currency,unit_price,price_type,price_scope,observed_at,valid_from,valid_until,membership_required,conditions,availability,deposit,source_url,quality,synthetic)"
                  + " SELECT"
                  + " product_id,store_id,source_id,?,amount,currency,unit_price,price_type,price_scope,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6),DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL"
                  + " 30 DAY),membership_required,conditions,availability,deposit,source_url,quality,true"
                  + " FROM price_observations WHERE id=?",
              ext,
              Db.id(p, "id"));
      if (added > 0) {
        long fresh =
            Db.id(
                db.one(
                    "SELECT id FROM price_observations WHERE source_id='demo' AND external_id=?",
                    ext),
                "id");
        db.update(
            "UPDATE current_offers SET observation_id=? WHERE observation_id=?",
            fresh,
            Db.id(p, "id"));
        count++;
      }
    }
    return count;
  }
}
