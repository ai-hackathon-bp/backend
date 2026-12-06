package com.baskettwin.store;

import com.baskettwin.common.SearchDefaults;

import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/stores")
public class StoreController {
  private final StoreService stores;
  private final Db db;

  public StoreController(StoreService stores, Db db) {
    this.stores = stores;
    this.db = db;
  }

  @GetMapping("/nearby")
  public List<Map<String, Object>> nearby(
      @RequestParam(defaultValue = "" + SearchDefaults.LATITUDE) double latitude,
      @RequestParam(defaultValue = "" + SearchDefaults.LONGITUDE) double longitude,
      @RequestParam(defaultValue = "" + SearchDefaults.RADIUS_KM) double radius) {
    return stores.nearby(latitude, longitude, radius);
  }

  @GetMapping("/{id}")
  public Map<String, Object> get(@PathVariable long id) {
    return stores.get(id);
  }

  @GetMapping("/{id}/offers")
  public List<Map<String, Object>> offers(
      @PathVariable long id, @RequestParam(defaultValue = "0") int page) {
    Db.require(page >= 0, "Invalid page");
    stores.get(id);
    return db.rows(
        "SELECT o.* FROM current_offers c JOIN price_observations o ON o.id=c.observation_id WHERE"
            + " c.store_id=? ORDER BY o.id DESC LIMIT 50 OFFSET ?",
        id,
        page * 50);
  }
}
