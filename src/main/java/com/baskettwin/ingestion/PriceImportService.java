package com.baskettwin.ingestion;

import com.baskettwin.common.Db;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PriceImportService {
  public record RowError(int row, String message) {}

  public record ImportResult(int imported, int duplicates, List<RowError> errors) {}

  private final Db db;
  private final TransactionTemplate tx;

  public PriceImportService(Db db, TransactionTemplate tx) {
    this.db = db;
    this.tx = tx;
  }

  public ImportResult importRows(String source, List<Map<String, String>> rows) {
    return importRows(source, rows, false);
  }

  /** A fresh public snapshot may return to a price seen earlier on the same day. */
  public ImportResult importLatestSnapshot(String source, List<Map<String, String>> rows) {
    return importRows(source, rows, true);
  }

  /**
   * Replace the current pointers for a complete authoritative product/shop snapshot. Historical
   * observations remain immutable, including prices that disappeared.
   */
  public ImportResult reconcileSnapshot(
      String source, long product, List<Long> stores, List<Map<String, String>> rows) {
    Db.require(!stores.isEmpty() && stores.size() <= 300, "Invalid snapshot shop bound");
    return Objects.requireNonNull(
        tx.execute(
            status -> {
              var result = importRows(source, rows, true);
              if (!result.errors().isEmpty())
                throw new IllegalStateException(
                    "Snapshot validation failed: " + result.errors().getFirst().message());
              String storePlaceholders = String.join(",", Collections.nCopies(stores.size(), "?"));
              var args = new ArrayList<Object>();
              args.add(source);
              args.add(product);
              args.addAll(stores);
              String keep = "";
              if (!rows.isEmpty()) {
                keep =
                    " AND o.external_id NOT IN ("
                        + String.join(",", Collections.nCopies(rows.size(), "?"))
                        + ")";
                rows.forEach(row -> args.add(row.get("externalId")));
              }
              db.update(
                  "DELETE c FROM current_offers c JOIN price_observations o ON"
                      + " o.id=c.observation_id WHERE o.source_id=? AND o.product_id=? AND"
                      + " o.store_id IN ("
                      + storePlaceholders
                      + ") AND o.price_scope='PHYSICAL_STORE'"
                      + keep,
                  args.toArray());
              return result;
            }));
  }

  private ImportResult importRows(String source, List<Map<String, String>> rows, boolean latest) {
    Db.require(rows.size() <= 10000, "Maximum 10000 rows per import");
    int imported = 0, duplicates = 0, index = 1;
    var errors = new ArrayList<RowError>();
    for (var row : rows) {
      index++;
      try {
        boolean added = Boolean.TRUE.equals(tx.execute(status -> insert(source, row, latest)));
        if (added) imported++;
        else duplicates++;
      } catch (Exception e) {
        String msg =
            e instanceof IllegalArgumentException
                    || e instanceof org.springframework.web.server.ResponseStatusException
                ? e.getMessage()
                : "Invalid reference, duplicate identifier, or database constraint";
        errors.add(new RowError(index, msg));
      }
    }
    return new ImportResult(imported, duplicates, errors);
  }

  private static String value(Map<String, String> r, String key) {
    String v = r.get(key);
    if (v == null || v.isBlank()) throw new IllegalArgumentException("Missing " + key);
    return v.trim();
  }

  private boolean insert(String source, Map<String, String> r, boolean latest) {
    String external = value(r, "externalId");
    Db.require(external.length() <= 120, "externalId too long");
    var existing =
        db.rows(
            "SELECT * FROM price_observations WHERE source_id=? AND external_id=?",
            source,
            external);
    if (!existing.isEmpty()) {
      if (latest) {
        var old = existing.getFirst();
        Instant fetched = Instant.parse(value(r, "observedAt"));
        Db.require(!fetched.isAfter(Instant.now().plusSeconds(60)), "Invalid snapshot time");
        var current =
            db.rows(
                "SELECT o.id,o.observed_at FROM current_offers c JOIN price_observations o ON"
                    + " o.id=c.observation_id WHERE o.source_id=? AND o.product_id=? AND"
                    + " o.store_id=? AND o.price_type=? AND o.membership_required=? AND"
                    + " o.price_scope=?",
                source,
                old.get("productId"),
                old.get("storeId"),
                old.get("priceType"),
                old.get("membershipRequired"),
                old.get("priceScope"));
        boolean newer =
            current.stream()
                .noneMatch(
                    o -> ((java.sql.Timestamp) o.get("observedAt")).toInstant().isAfter(fetched));
        if (newer && current.stream().noneMatch(o -> Db.id(o, "id") == Db.id(old, "id"))) {
          db.update(
              "DELETE c FROM current_offers c JOIN price_observations o ON o.id=c.observation_id"
                  + " WHERE o.source_id=? AND o.product_id=? AND o.store_id=? AND o.price_type=?"
                  + " AND o.membership_required=? AND o.price_scope=?",
              source,
              old.get("productId"),
              old.get("storeId"),
              old.get("priceType"),
              old.get("membershipRequired"),
              old.get("priceScope"));
          db.update(
              "INSERT INTO current_offers(observation_id,product_id,store_id) VALUES(?,?,?)",
              old.get("id"),
              old.get("productId"),
              old.get("storeId"));
        }
      }
      return false;
    }
    long product = Long.parseLong(value(r, "productId")),
        store = Long.parseLong(value(r, "storeId"));
    db.one("SELECT id FROM products WHERE id=?", product);
    db.one("SELECT id FROM stores WHERE id=?", store);
    BigDecimal amount = new BigDecimal(value(r, "amount")),
        deposit = new BigDecimal(r.getOrDefault("deposit", "0"));
    Db.require(
        amount.signum() >= 0
            && deposit.signum() >= 0
            && amount.compareTo(new BigDecimal("1000000000")) < 0,
        "Invalid monetary amount");
    String currency = value(r, "currency"),
        scope = value(r, "scope"),
        url = value(r, "sourceUrl"),
        quality = r.getOrDefault("quality", "UNVERIFIED"),
        type = r.getOrDefault("priceType", "REGULAR");
    Db.require(currency.equals("HUF"), "Only HUF imports supported");
    Db.require(
        List.of("PHYSICAL_STORE", "RETAIL_CHAIN", "ONLINE_STORE", "PROMOTION_REGION")
            .contains(scope),
        "Invalid scope");
    Db.require(
        url.length() <= 1000 && (url.startsWith("https://") || url.startsWith("fixture://")),
        "Provide an https source URL or explicit fixture provenance");
    Db.require(List.of("UNVERIFIED", "VERIFIED", "SYNTHETIC").contains(quality), "Invalid quality");
    Db.require(
        List.of("REGULAR", "LOYALTY", "MULTIBUY", "COUPON", "PROMOTION").contains(type),
        "Invalid priceType");
    String membership = r.getOrDefault("membershipRequired", "false");
    Db.require(
        membership.equals("true") || membership.equals("false"),
        "membershipRequired must be true or false");
    String synthetic = r.getOrDefault("synthetic", "false");
    Db.require(
        synthetic.equals("true") || synthetic.equals("false"), "synthetic must be true or false");
    Db.require(
        !url.startsWith("fixture://") || Boolean.parseBoolean(synthetic),
        "Fixture provenance must be marked synthetic");
    Instant observed = Instant.parse(value(r, "observedAt")),
        from = Instant.parse(value(r, "validFrom")),
        until = Instant.parse(value(r, "validUntil"));
    Db.require(
        until.isAfter(from) && !observed.isAfter(Instant.now().plusSeconds(60)),
        "Invalid observation or validity dates");
    String availability = r.getOrDefault("availability", "UNKNOWN"),
        conditions = r.getOrDefault("conditions", "");
    Db.require(
        List.of("UNKNOWN", "CONFIRMED_MISSING", "AVAILABLE").contains(availability),
        "Invalid availability");
    Db.require(conditions.length() <= 500, "Conditions too long");
    long id =
        db.insert(
            "INSERT INTO"
                + " price_observations(product_id,store_id,source_id,external_id,amount,currency,observed_at,valid_from,valid_until,membership_required,conditions,availability,deposit,source_url,quality,synthetic,price_type,price_scope)"
                + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            product,
            store,
            source,
            external,
            amount,
            currency,
            java.sql.Timestamp.from(observed),
            java.sql.Timestamp.from(from),
            java.sql.Timestamp.from(until),
            Boolean.parseBoolean(membership),
            conditions,
            availability,
            deposit,
            url,
            quality,
            Boolean.parseBoolean(synthetic),
            type,
            scope);
    boolean newer =
        !db.rows(
                "SELECT o.id FROM current_offers c JOIN price_observations o ON"
                    + " o.id=c.observation_id WHERE o.source_id=? AND o.product_id=? AND"
                    + " o.store_id=? AND o.price_type=? AND o.membership_required=? AND"
                    + " o.price_scope=? AND o.observed_at>?",
                source,
                product,
                store,
                type,
                Boolean.parseBoolean(membership),
                scope,
                java.sql.Timestamp.from(observed))
            .isEmpty();
    if (newer) return true;
    db.update(
        "DELETE c FROM current_offers c JOIN price_observations o ON o.id=c.observation_id WHERE"
            + " o.source_id=? AND o.product_id=? AND o.store_id=? AND o.price_type=? AND"
            + " o.membership_required=? AND o.price_scope=?",
        source,
        product,
        store,
        type,
        Boolean.parseBoolean(membership),
        scope);
    db.update(
        "INSERT INTO current_offers(observation_id,product_id,store_id) VALUES(?,?,?)",
        id,
        product,
        store);
    return true;
  }
}
