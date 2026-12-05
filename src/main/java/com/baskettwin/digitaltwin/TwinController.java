package com.baskettwin.digitaltwin;

import com.baskettwin.common.Db;
import com.baskettwin.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/digital-twin")
public class TwinController {
  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.product.CanonicalCatalog canonical;

  private final Db db;
  private final TwinService twin;

  public TwinController(Db db, TwinService twin) {
    this.db = db;
    this.twin = twin;
  }

  @GetMapping
  public Map<String, Object> get() {
    return twin.profile(CurrentUser.id());
  }

  @GetMapping("/preferences")
  public List<Map<String, Object>> prefs() {
    return twin.preferences(CurrentUser.id());
  }

  @GetMapping("/history")
  public List<Map<String, Object>> history(@RequestParam(defaultValue = "0") int page) {
    Db.require(page >= 0, "Invalid page");
    return db.rows(
        "SELECT * FROM preference_events WHERE user_id=? ORDER BY id DESC LIMIT 50 OFFSET ?",
        CurrentUser.id(),
        page * 50);
  }

  public record Preference(
      @Positive long productId, @Pattern(regexp = "PREFER|REJECT|CLEAR") String action) {}

  @PostMapping("/preferences")
  @Transactional
  public Map<String, Object> set(@Valid @RequestBody Preference p) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
    long productId = canonical.canonical(p.productId());
    long u = CurrentUser.id();
    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", u);
    var product = db.one("SELECT category_id FROM products WHERE id=?", productId);
    if ("REJECT".equals(p.action())) {
      db.update(
          "DELETE FROM twin_preferences WHERE user_id=? AND product_id=? AND source='EXPLICIT'",
          u,
          productId);
      db.update(
          "INSERT INTO user_product_feedback(user_id,product_id,feedback) VALUES(?,?,'REJECTED') ON"
              + " DUPLICATE KEY UPDATE feedback='REJECTED'",
          u,
          productId);
    } else if ("CLEAR".equals(p.action())) {
      db.update("DELETE FROM user_product_feedback WHERE user_id=? AND product_id=?", u, productId);
      db.update(
          "DELETE FROM twin_preferences WHERE user_id=? AND product_id=? AND source='EXPLICIT'",
          u,
          productId);
    } else {
      db.update(
          "DELETE FROM twin_preferences WHERE user_id=? AND category_id=? AND source='EXPLICIT'",
          u,
          product.get("categoryId"));
      db.update("DELETE FROM user_product_feedback WHERE user_id=? AND product_id=?", u, productId);
      db.update(
          "INSERT INTO"
              + " twin_preferences(user_id,category_id,product_id,source,score,confidence,observation_count)"
              + " VALUES(?,?,?,'EXPLICIT',1000,1,0)",
          u,
          product.get("categoryId"),
          productId);
    }
    db.update(
        "UPDATE digital_twins SET version=version+1,updated_at=CURRENT_TIMESTAMP(6) WHERE"
            + " user_id=?",
        u);
    twin.enqueue(u);
    return get();
  }

  @PatchMapping("/preferences/{id}")
  @Transactional
  public Map<String, Object> edit(@PathVariable long id, @Valid @RequestBody Preference p) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    db.one("SELECT id FROM twin_preferences WHERE id=? AND user_id=?", id, CurrentUser.id());
    return set(p);
  }

  @DeleteMapping("/preferences/{id}")
  @Transactional
  public Map<String, Object> delete(@PathVariable long id) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    var p = db.one("SELECT * FROM twin_preferences WHERE id=? AND user_id=?", id, CurrentUser.id());
    return set(new Preference(Db.id(p, "productId"), "REJECT"));
  }

  @PostMapping("/reset")
  public Map<String, Object> reset() {
    twin.reset(CurrentUser.id());
    return get();
  }
}
