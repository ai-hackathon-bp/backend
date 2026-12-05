package com.baskettwin.product;

import com.baskettwin.common.Db;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Authorized source integrations can supply explicit physical/chain applicability evidence. */
@RestController
@RequestMapping("/api/v1/admin/catalog")
@PreAuthorize("hasRole('ADMIN')")
public class AssortmentController {
  private final Db db;
  private final CanonicalCatalog canonical;

  public AssortmentController(Db db, CanonicalCatalog canonical) {
    this.db = db;
    this.canonical = canonical;
  }

  public record Presence(
      @NotBlank @Size(max = 60) String source,
      @NotBlank @Size(max = 180) String externalId,
      @Positive long productId,
      Long storeId,
      Long chainId,
      @Pattern(regexp = "UNKNOWN|AVAILABLE|CONFIRMED_MISSING|OUT_OF_STOCK") @NotNull
          String availability,
      @NotNull Instant observedAt,
      @NotNull Instant validUntil,
      @NotBlank @Size(max = 1000) String sourceUrl,
      boolean reliable,
      Long listingId,
      boolean priceApplies,
      @DecimalMin("0") BigDecimal deposit) {}

  @PostMapping("/presence")
  @Transactional
  public Map<String, Object> presence(@Valid @RequestBody Presence p) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
    Db.require(
        (p.storeId() != null) != (p.chainId() != null),
        "Specify a physical store or an explicitly applicable chain");
    Db.require(
        p.sourceUrl().startsWith("https://")
            && !p.observedAt().isAfter(Instant.now().plusSeconds(60))
            && p.validUntil().isAfter(p.observedAt()),
        "Invalid source evidence");
    long product = canonical.canonical(p.productId());
    if (p.priceApplies()) {
      Db.require(
          p.reliable() && p.listingId() != null && p.deposit() != null,
          "Price applicability needs a reliable listing and explicit deposit amount (including"
              + " zero)");
      var l =
          db.one(
              "SELECT * FROM retail_listings WHERE id=? AND source_id=? AND product_id=?",
              p.listingId(),
              p.source(),
              product);
      Db.require(
          "RETAIL_CHAIN".equals(l.get("priceScope")) && Db.str(l, "conditions").isBlank(),
          "Only unconditional chain prices can explicitly apply to physical shops");
      db.update("UPDATE retail_listings SET deposit=? WHERE id=?", p.deposit(), p.listingId());
    }
    db.update(
        "INSERT INTO"
            + " store_product_presence(product_id,source_id,external_id,store_id,chain_id,scope,availability,observed_at,valid_until,source_url,reliable,listing_id,price_applies)"
            + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE"
            + " product_id=IF(observed_at<=VALUES(observed_at),VALUES(product_id),product_id),store_id=IF(observed_at<=VALUES(observed_at),VALUES(store_id),store_id),chain_id=IF(observed_at<=VALUES(observed_at),VALUES(chain_id),chain_id),scope=IF(observed_at<=VALUES(observed_at),VALUES(scope),scope),availability=IF(observed_at<=VALUES(observed_at),VALUES(availability),availability),valid_until=IF(observed_at<=VALUES(observed_at),VALUES(valid_until),valid_until),source_url=IF(observed_at<=VALUES(observed_at),VALUES(source_url),source_url),reliable=IF(observed_at<=VALUES(observed_at),VALUES(reliable),reliable),listing_id=IF(observed_at<=VALUES(observed_at),VALUES(listing_id),listing_id),price_applies=IF(observed_at<=VALUES(observed_at),VALUES(price_applies),price_applies),observed_at=GREATEST(observed_at,VALUES(observed_at))",
        product,
        p.source(),
        p.externalId(),
        p.storeId(),
        p.chainId(),
        p.storeId() == null ? "RETAIL_CHAIN" : "PHYSICAL_STORE",
        p.availability(),
        Timestamp.from(p.observedAt()),
        Timestamp.from(p.validUntil()),
        p.sourceUrl(),
        p.reliable(),
        p.listingId(),
        p.priceApplies());
    return db.one(
        "SELECT * FROM store_product_presence WHERE source_id=? AND external_id=?",
        p.source(),
        p.externalId());
  }
}
