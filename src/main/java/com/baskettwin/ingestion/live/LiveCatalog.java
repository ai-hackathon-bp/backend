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
              boolean variable =
                  packageKnown
                      && !p.path("unitTitle").asText("db").equals("db")
                      && !unit.equals("PIECE");
              String category = ProductNormalizer.category(name);
              db.update(
                  "INSERT IGNORE INTO product_categories(id,name) VALUES(?,?)", category, category);
              long brand = brand("Not specified by source");
              var mapping =
                  db.rows(
                      "SELECT product_id FROM external_product_mappings WHERE source_id='gvh' AND"
                          + " external_id=?",
                      external);
              Long id =
                  mapping.isEmpty() || mapping.getFirst().get("productId") == null
                      ? null
                      : Db.id(mapping.getFirst(), "productId");
              if (id == null && external.matches("[0-9]{8,14}")) {
                var same =
                    db.rows(
                        "SELECT p.id FROM products p JOIN product_identifiers i ON"
                            + " i.product_id=p.id WHERE i.value=? AND p.synthetic=false",
                        external);
                if (!same.isEmpty()) id = Db.id(same.getFirst(), "id");
              }
              String image = p.path("imageUrl").asText();
              if (id == null)
                id =
                    db.insert(
                        "INSERT INTO"
                            + " products(category_id,brand_id,name,package_amount,package_unit,image_url,synthetic)"
                            + " VALUES(?,?,?,?,?,?,false)",
                        category,
                        brand,
                        cut(name, 200),
                        amount,
                        unit,
                        cut(image, 1000));
              else
                db.update(
                    "UPDATE products SET"
                        + " category_id=?,name=?,package_amount=?,package_unit=?,image_url=? WHERE"
                        + " id=? AND synthetic=false",
                    category,
                    cut(name, 200),
                    amount,
                    unit,
                    cut(image, 1000),
                    id);
              db.update(
                  "UPDATE products SET variable_weight=?,dietary_tags=?,package_known=? WHERE id=?",
                  variable,
                  ProductNormalizer.dietaryTags(name),
                  packageKnown,
                  id);
              if (external.matches("[0-9]{8,14}"))
                db.update(
                    "INSERT IGNORE INTO product_identifiers(product_id,value) VALUES(?,?)",
                    id,
                    external);
              db.update(
                  "INSERT IGNORE INTO product_aliases(product_id,alias,language) VALUES(?,?,'hu')",
                  id,
                  cut(ProductNormalizer.normalize(name), 200));
              db.update(
                  "INSERT INTO external_product_mappings(source_id,external_id,product_id,raw_data)"
                      + " VALUES('gvh',?,?,?) ON DUPLICATE KEY UPDATE"
                      + " product_id=VALUES(product_id),raw_data=VALUES(raw_data),updated_at=CURRENT_TIMESTAMP(6)",
                  external,
                  id,
                  p.toString());
              return id;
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
    String category = ProductNormalizer.category(name);
    db.update("INSERT IGNORE INTO product_categories(id,name) VALUES(?,?)", category, category);
    String brandName = raw == null ? "" : raw.path("brandName").asText("");
    long brand = brand(brandName.isBlank() ? "Not specified by source" : cut(brandName, 100));
    var mapping =
        db.rows(
            "SELECT product_id FROM external_product_mappings WHERE source_id=? AND external_id=?",
            source,
            cut(external, 120));
    Long id =
        mapping.isEmpty() || mapping.getFirst().get("productId") == null
            ? null
            : Db.id(mapping.getFirst(), "productId");
    // Placeholder fields satisfy the legacy schema; package_known=false prohibits pricing
    // arithmetic.
    if (id == null)
      id =
          db.insert(
              "INSERT INTO"
                  + " products(category_id,brand_id,name,package_amount,package_unit,multipack,synthetic,package_known,variable_weight,dietary_tags)"
                  + " VALUES(?,?,?,?,?,?,false,?,?,?)",
              category,
              brand,
              cut(name, 200),
              parsed.amount(),
              parsed.unit(),
              parsed.multipack(),
              size.isPresent(),
              variable,
              ProductNormalizer.dietaryTags(name));
    else
      db.update(
          "UPDATE products SET"
              + " category_id=?,brand_id=?,name=?,package_amount=?,package_unit=?,multipack=?,package_known=?,variable_weight=?,dietary_tags=?"
              + " WHERE id=? AND synthetic=false",
          category,
          brand,
          cut(name, 200),
          parsed.amount(),
          parsed.unit(),
          parsed.multipack(),
          size.isPresent(),
          variable,
          ProductNormalizer.dietaryTags(name),
          id);
    db.update(
        "INSERT INTO external_product_mappings(source_id,external_id,product_id,raw_data)"
            + " VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE"
            + " product_id=VALUES(product_id),raw_data=VALUES(raw_data),updated_at=CURRENT_TIMESTAMP(6)",
        source,
        cut(external, 120),
        id,
        raw == null ? "{}" : raw.toString());
    db.update(
        "INSERT IGNORE INTO product_aliases(product_id,alias,language) VALUES(?,?,'hu')",
        id,
        cut(ProductNormalizer.normalize(name), 200));
    return id;
  }

  @org.springframework.transaction.annotation.Transactional
  public void linkListing(String source, Listing row, long product) {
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
