package com.baskettwin.store;

import com.baskettwin.common.Db;
import com.baskettwin.pricing.BasketCalculator;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class StoreService {
  private final Db db;

  @org.springframework.beans.factory.annotation.Value("${app.live.catalog:false}")
  private boolean live;

  public StoreService(Db db) {
    this.db = db;
  }

  public Map<String, Object> get(long id) {
    return db.one(
        "SELECT s.*,c.name chain FROM stores s LEFT JOIN retail_chains c ON c.id=s.chain_id WHERE"
            + " s.id=?",
        id);
  }

  public List<Map<String, Object>> nearby(double lat, double lon, double radius) {
    Db.require(
        Double.isFinite(lat)
            && Double.isFinite(lon)
            && Double.isFinite(radius)
            && lat >= -90
            && lat <= 90
            && lon >= -180
            && lon <= 180
            && radius >= .1
            && radius <= 20,
        "Invalid location or radius (0.1–20 km)");
    var all =
        db.rows(
            "SELECT s.*,c.name chain FROM stores s LEFT JOIN retail_chains c ON c.id=s.chain_id"
                + " WHERE "
                + (live ? "s.synthetic=false AND " : "")
                + " latitude BETWEEN ? AND ? AND longitude BETWEEN ? AND ?",
            lat - radius / 110,
            lat + radius / 110,
            lon - radius / (111 * Math.max(.01, Math.cos(Math.toRadians(lat)))),
            lon + radius / (111 * Math.max(.01, Math.cos(Math.toRadians(lat)))));
    for (var s : all) {
      s.put(
          "distanceKm",
          BasketCalculator.distance(
              lat,
              lon,
              ((Number) s.get("latitude")).doubleValue(),
              ((Number) s.get("longitude")).doubleValue()));
      s.put("distanceType", "STRAIGHT_LINE");
    }
    return all.stream()
        .filter(s -> ((Double) s.get("distanceKm")) <= radius)
        .sorted(Comparator.comparingDouble(s -> (Double) s.get("distanceKm")))
        .toList();
  }
}
