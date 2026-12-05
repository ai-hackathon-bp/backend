package com.baskettwin.product;

import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/products")
public class ProductController {
  private final Db db;
  private final CatalogService catalog;

  public ProductController(Db db, CatalogService catalog) {
    this.db = db;
    this.catalog = catalog;
  }

  @GetMapping("/search")
  public List<Map<String, Object>> search(
      @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int page) {
    return catalog.search(q, page);
  }

  @GetMapping("/{id}/alternatives")
  public List<Map<String, Object>> alternatives(@PathVariable long id) {
    var p = catalog.product(id);
    return catalog
        .candidates(
            com.baskettwin.security.CurrentUser.id(),
            Db.str(p, "categoryId"),
            Db.str(p, "categoryId"))
        .stream()
        .filter(c -> c.productId() != id)
        .limit(10)
        .map(c -> catalog.product(c.productId()))
        .toList();
  }

  @GetMapping("/{id}")
  public Map<String, Object> get(@PathVariable long id) {
    return catalog.product(id);
  }

  @GetMapping("/barcode/{barcode}")
  public Map<String, Object> barcode(@PathVariable String barcode) {
    Db.require(barcode.matches("[0-9]{8,14}"), "Invalid barcode");
    return catalog.product(
        Db.id(
            db.one("SELECT product_id FROM product_identifiers WHERE value=?", barcode),
            "productId"));
  }
}
