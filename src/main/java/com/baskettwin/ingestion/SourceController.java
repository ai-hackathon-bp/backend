package com.baskettwin.ingestion;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.adapter.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class SourceController {
  private final Db db;
  private final SourceRegistry sources;
  private final CsvPriceImportAdapter csv;
  private final JsonPriceImportAdapter json;
  private final OpenStreetMapStoreAdapter osm;
  private final OpenFoodFactsAdapter off;
  private final OpenPricesAdapter prices;

  public SourceController(
      Db db,
      SourceRegistry sources,
      CsvPriceImportAdapter csv,
      JsonPriceImportAdapter json,
      OpenStreetMapStoreAdapter osm,
      OpenFoodFactsAdapter off,
      OpenPricesAdapter prices) {
    this.db = db;
    this.sources = sources;
    this.csv = csv;
    this.json = json;
    this.osm = osm;
    this.off = off;
    this.prices = prices;
  }

  @GetMapping("/sources")
  public List<Map<String, Object>> publicStatus() {
    return sources.list().stream()
        .map(
            s -> {
              var m = new LinkedHashMap<>(s);
              m.remove("lastError");
              m.remove("lastFailure");
              return (Map<String, Object>) m;
            })
        .toList();
  }

  @GetMapping("/admin/metrics")
  public Map<String, Object> metrics() {
    return Map.of(
        "products",
        db.one("SELECT COUNT(*) count FROM products").get("count"),
        "activeOffers",
        db.one(
                "SELECT COUNT(*) count FROM current_offers c JOIN price_observations p ON"
                    + " p.id=c.observation_id WHERE p.valid_from<=CURRENT_TIMESTAMP(6) AND"
                    + " p.valid_until>CURRENT_TIMESTAMP(6)")
            .get("count"),
        "sources",
        sources.list());
  }

  @GetMapping("/admin/sources")
  public List<Map<String, Object>> status() {
    return sources.list();
  }

  @GetMapping("/admin/ingestion-runs")
  public List<Map<String, Object>> runs(@RequestParam(defaultValue = "0") int page) {
    Db.require(page >= 0, "Invalid page");
    return db.rows("SELECT * FROM ingestion_runs ORDER BY id DESC LIMIT 50 OFFSET ?", page * 50);
  }

  @PostMapping("/admin/sources/{sourceId}/sync")
  public Map<String, Object> sync(@PathVariable String sourceId) {
    return sources.sync(sourceId);
  }

  @PostMapping(value = "/admin/import/prices", consumes = "multipart/form-data")
  public PriceImportService.ImportResult upload(@RequestPart MultipartFile file)
      throws java.io.IOException {
    Db.require(
        file.getSize() > 0 && file.getSize() <= 8 * 1024 * 1024, "Import must be under 8 MB");
    String name = Objects.toString(file.getOriginalFilename(), "").toLowerCase(Locale.ROOT);
    Db.require(name.endsWith(".csv") || name.endsWith(".json"), "Use CSV or JSON");
    byte[] bytes = file.getBytes();
    var result = new java.util.concurrent.atomic.AtomicReference<PriceImportService.ImportResult>();
    sources.run(
        name.endsWith(".csv") ? "csv" : "json",
        () -> {
          result.set(name.endsWith(".csv") ? csv.parse(bytes) : json.parse(bytes));
          return result.get().imported();
        });
    return result.get();
  }

  @PostMapping("/admin/stores/discover")
  public Map<String, Object> discover(
      @RequestParam double latitude,
      @RequestParam double longitude,
      @RequestParam(defaultValue = "3") double radius) {
    return sources.run("osm", () -> osm.discover(latitude, longitude, radius));
  }

  @GetMapping("/products/external/barcode/{barcode}")
  public Map<String, Object> externalProduct(@PathVariable String barcode) {
    return Map.of(
        "source",
        "Open Food Facts",
        "license",
        "ODbL",
        "sourceUrl",
        "https://world.openfoodfacts.org/product/" + barcode,
        "metadata",
        off.lookup(barcode),
        "note",
        "External metadata is cached separately and is not automatically merged into the curated"
            + " catalog.");
  }

  @PostMapping("/admin/open-prices/{barcode}")
  public Map<String, Object> externalPrices(@PathVariable String barcode) {
    return sources.run("open-prices", () -> prices.observations(barcode));
  }
}
