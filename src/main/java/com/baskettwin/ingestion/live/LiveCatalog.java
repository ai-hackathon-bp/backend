package com.baskettwin.ingestion.live;

import com.baskettwin.common.Db;
import com.baskettwin.product.ProductNormalizer;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class LiveCatalog {
  private final Db db;

  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.product.CanonicalCatalog canonical;

  private final TransactionTemplate tx;

  public LiveCatalog(Db db, TransactionTemplate tx) {
    this.db = db;
    this.tx = tx;
  }

  public static String hash(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String cut(String value, int max) {
    return value.substring(0, Math.min(value.length(), max));
  }

  public long chain(String name) {
    db.update("INSERT IGNORE INTO retail_chains(name) VALUES(?)", cut(name, 100));
    return Db.id(db.one("SELECT id FROM retail_chains WHERE name=?", cut(name, 100)), "id");
  }

  public long store(JsonNode s, String chainName) {
    return Objects.requireNonNull(
        tx.execute(
            status -> {
              String external = s.path("uuid").asText();
              double lat = s.path("location").path("latitude").asDouble(Double.NaN);
              double lon = s.path("location").path("longitude").asDouble(Double.NaN);
              Db.require(
                  !external.isBlank()
                      && Double.isFinite(lat)
                      && Double.isFinite(lon)
                      && lat >= 45
                      && lat <= 49
                      && lon >= 16
                      && lon <= 23,
                  "Invalid source shop coordinates");
              long chain = chain(chainName);
              var previous =
                  db.rows(
                      "SELECT store_id FROM external_store_mappings WHERE source_id='gvh' AND"
                          + " external_id=?",
                      external);
              String name = cut(chainName + " · " + s.path("address").asText(), 150);
              Object[] fields = {
                chain,
                name,
                cut(s.path("address").asText(), 300),
                cut(s.path("city").asText(), 100),
                cut(s.path("postalCode").asText(), 20),
                lat,
                lon
              };
              long id;
              if (previous.isEmpty()) {
                id =
                    db.insert(
                        "INSERT INTO"
                            + " stores(chain_id,name,address,city,postal_code,latitude,longitude,synthetic,last_synced_at)"
                            + " VALUES(?,?,?,?,?,?,?,false,CURRENT_TIMESTAMP(6))",
                        fields);
                db.update(
                    "INSERT INTO external_store_mappings(source_id,external_id,store_id)"
                        + " VALUES('gvh',?,?)",
                    external,
                    id);
              } else {
                id = Db.id(previous.getFirst(), "storeId");
                var args = new ArrayList<>(Arrays.asList(fields));
                args.add(id);
                db.update(
                    "UPDATE stores SET"
                        + " chain_id=?,name=?,address=?,city=?,postal_code=?,latitude=?,longitude=?,last_synced_at=CURRENT_TIMESTAMP(6)"
                        + " WHERE id=? AND synthetic=false",
                    args.toArray());
              }
              return id;
            }));
  }

  public record GvhSku(String externalId, String deposit) {}

  public List<GvhSku> gvhSkus(long product) {
    return db
        .rows(
            "SELECT external_id,COALESCE(JSON_UNQUOTE(JSON_EXTRACT(raw_data,'$.returnFee')),'0')"
                + " deposit FROM external_product_mappings WHERE source_id='gvh' AND product_id=?",
            product)
        .stream()
        .map(row -> new GvhSku(Db.str(row, "externalId"), Db.str(row, "deposit")))
        .toList();
  }

  public long product(JsonNode p) {
    return Objects.requireNonNull(
        tx.execute(
            status -> {
              String external = p.path("id").asText(), name = p.path("name").asText();
              Db.require(!external.isBlank() && !name.isBlank(), "Missing source product identity");
              String unit =
                  switch (p.path("unit").asText().toLowerCase(Locale.ROOT)) {
                    case "l" -> "L";
                    case "kg" -> "KG";
                    case "g" -> "G";
                    case "ml" -> "ML";
                    case "db" -> "PIECE";
                    default -> "";
                  };
              boolean packageKnown = !unit.isBlank();
              if (!packageKnown) unit = "PIECE";
              BigDecimal amount = new BigDecimal(p.path("packaging").asText("1").replace(',', '.'));
              Db.require(
                  amount.signum() > 0 && amount.compareTo(BigDecimal.valueOf(100000)) < 0,
                  "Invalid source package size");
              if (!packageKnown) amount = BigDecimal.ONE;
              String priceUnit = ProductNormalizer.normalize(p.path("unitTitle").asText("db"));
              boolean variable =
                  packageKnown
                      && !unit.equals("PIECE")
                      && Set.of("kg", "g", "l", "ml").contains(priceUnit);
              return canonical.resolve(
                  "gvh",
                  external,
                  name,
                  amount,
                  unit,
                  1,
                  packageKnown,
                  variable,
                  p.path("imageUrl").asText(),
                  p);
            }));
  }

  /** Source IDs stay source scoped; unverified retailer IDs are never treated as GTINs. */
  public long retailerProduct(
      String source, String external, String name, String packageLabel, String url, JsonNode raw) {
    Db.require(!external.isBlank() && !name.isBlank(), "Missing retailer product identity");
    if (source.equals("auchan") && !external.startsWith("sku:")) external = "sku:" + external;
    var size =
        ProductNormalizer.packageSize(
            packageLabel == null || packageLabel.isBlank() ? name : packageLabel);
    boolean variable =
        raw != null && Set.of("kg", "liter").contains(raw.path("default_quantity_name").asText());
    if (source.equals("auchan")
        && raw != null
        && raw.path("defaultVariant").path("loose").path("loose").asBoolean()) {
      String unit = raw.path("defaultVariant").path("unit").asText().toLowerCase(Locale.ROOT);
      if (Set.of("kg", "l").contains(unit)) {
        variable = true;
        size =
            Optional.of(
                new ProductNormalizer.PackageSize(
                    BigDecimal.ONE, unit.toUpperCase(Locale.ROOT), 1));
      }
    }
    if (variable && !source.equals("auchan"))
      size =
          Optional.of(
              new ProductNormalizer.PackageSize(
                  BigDecimal.ONE,
                  raw.path("default_quantity_name").asText().equals("kg") ? "KG" : "L",
                  1));
    var parsed = size.orElse(new ProductNormalizer.PackageSize(BigDecimal.ONE, "PIECE", 1));
    return canonical.resolve(
        source,
        cut(external, 120),
        name,
        parsed.amount(),
        parsed.unit(),
        parsed.multipack(),
        size.isPresent(),
        variable,
        "",
        raw);
  }

  @org.springframework.transaction.annotation.Transactional
  public void linkListing(String source, Listing row, long product) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
    product = canonical.canonical(product);
    if (!listing(source, row)) return;
    db.update(
        "UPDATE retail_listings SET product_id=? WHERE source_id=? AND external_id=?",
        product,
        source,
        cut(row.externalId(), 120));
    db.update(
        "UPDATE products p SET price_eligible=EXISTS(SELECT 1 FROM eligible_product_offers e WHERE"
            + " e.product_id=p.id) WHERE p.id=?",
        product);
  }

  private long brand(String name) {
    db.update("INSERT IGNORE INTO brands(name) VALUES(?)", name);
    return Db.id(db.one("SELECT id FROM brands WHERE name=?", name), "id");
  }

  public record Listing(
      String externalId,
      String name,
      BigDecimal amount,
      String type,
      String scope,
      String packageLabel,
      String url,
      Instant from,
      Instant until,
      String conditions) {}

  public boolean listing(String source, Listing row) {
    if (row.name() == null
        || row.name().isBlank()
        || row.amount() == null
        || row.amount().signum() <= 0
        || row.amount().compareTo(BigDecimal.valueOf(10000000)) >= 0
        || !row.url().startsWith("https://")
        || !row.until().isAfter(row.from())) return false;
    db.update(
        "INSERT INTO"
            + " retail_listings(source_id,external_id,name,amount,price_type,price_scope,package_label,source_url,valid_from,valid_until,conditions)"
            + " VALUES(?,?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE"
            + " name=VALUES(name),amount=VALUES(amount),price_type=VALUES(price_type),price_scope=VALUES(price_scope),package_label=VALUES(package_label),source_url=VALUES(source_url),valid_from=VALUES(valid_from),valid_until=VALUES(valid_until),conditions=VALUES(conditions),fetched_at=CURRENT_TIMESTAMP(6)",
        source,
        cut(row.externalId(), 120),
        cut(row.name(), 300),
        row.amount(),
        row.type(),
        row.scope(),
        cut(row.packageLabel(), 200),
        cut(row.url(), 1000),
        java.sql.Timestamp.from(row.from()),
        java.sql.Timestamp.from(row.until()),
        cut(row.conditions(), 500));
    return true;
  }

  public void document(String source, String url, String title) {
    if (url.length() > 1000) return;
    db.update(
        "INSERT INTO source_documents(source_id,url_hash,url,title) VALUES(?,?,?,?) ON DUPLICATE"
            + " KEY UPDATE title=VALUES(title),fetched_at=CURRENT_TIMESTAMP(6)",
        source,
        hash(url),
        url,
        cut(title, 300));
  }
}
