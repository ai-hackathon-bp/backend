package com.baskettwin.shopping;

import com.baskettwin.common.Db;
import com.baskettwin.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/shopping-sessions")
public class SessionController {
  private final Db db;

  @org.springframework.beans.factory.annotation.Autowired
  private com.fasterxml.jackson.databind.ObjectMapper json;

  private final ShoppingService shopping;
  private final ComparisonService comparisons;

  public SessionController(Db db, ShoppingService shopping, ComparisonService comparisons) {
    this.db = db;
    this.shopping = shopping;
    this.comparisons = comparisons;
  }

  public record Start(@Positive long listId, @Positive long storeId) {}

  public record Check(@Positive long itemId, boolean purchased) {}

  @PostMapping
  @Transactional
  public Map<String, Object> start(@Valid @RequestBody Start s) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
    long u = CurrentUser.id();
    var list = shopping.get(u, s.listId());
    Db.require("RESOLVED".equals(list.get("status")), "Resolve your shopping list first");
    db.one("SELECT id FROM stores WHERE id=?", s.storeId());
    long id =
        db.insert(
            "INSERT INTO shopping_sessions(user_id,list_id,store_id) VALUES(?,?,?)",
            u,
            s.listId(),
            s.storeId());
    var previous =
        db.rows(
            "SELECT id FROM shopping_comparisons WHERE list_id=? AND user_id=? ORDER BY id DESC"
                + " LIMIT 1",
            s.listId(),
            u);
    List<Map<String, Object>> selectedLines = null;
    if (!previous.isEmpty()) {
      var result = comparisons.get(u, Db.id(previous.getFirst(), "id"));
      for (var entry : (java.util.List<?>) result.get("baskets")) {
        var basket = (java.util.Map<?, ?>) entry;
        var store = (java.util.Map<?, ?>) basket.get("store");
        if (((Number) store.get("id")).longValue() == s.storeId()) {
          db.update(
              "UPDATE shopping_sessions SET estimated_total=? WHERE id=?", basket.get("total"), id);
          selectedLines = (List<Map<String, Object>>) basket.get("lines");
        }
      }
      Db.require(selectedLines != null, "Store is outside this comparison");
    }
    if (selectedLines == null) {
      db.update(
          "INSERT INTO"
              + " shopping_session_items(session_id,list_item_id,product_id,preferred_product_id,recommendation_type,intent,quantity,unit)"
              + " SELECT ?,id,product_id,product_id,'EXACT_PRODUCT',intent,quantity,unit FROM"
              + " shopping_list_items WHERE list_id=?",
          id,
          s.listId());
    } else
      for (var line : selectedLines) {
        var preferred = (Map<String, Object>) line.get("preferredProduct");
        String snapshot;
        try {
          snapshot = json.writeValueAsString(line);
        } catch (java.io.IOException e) {
          throw new IllegalStateException(e);
        }
        db.update(
            "INSERT INTO"
                + " shopping_session_items(session_id,list_item_id,product_id,preferred_product_id,recommendation_type,substitution_reason,substitute_accepted,recommendation_snapshot,intent,quantity,unit)"
                + " VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            id,
            line.get("itemId"),
            line.get("productId"),
            preferred == null ? null : preferred.get("id"),
            line.get("matchType"),
            com.baskettwin.ingestion.live.LiveCatalog.cut(Db.str(line, "explanation"), 500),
            Db.bool(line, "accepted"),
            snapshot,
            line.get("intent"),
            line.get("quantity"),
            line.get("unit"));
      }
    db.update(
        "INSERT INTO notifications(user_id,session_id,message) VALUES(?,?,'After shopping, upload"
            + " and confirm your receipt to teach your Digital Twin.')",
        u,
        id);
    return get(id);
  }

  @GetMapping
  public List<Map<String, Object>> history() {
    return db.rows(
        "SELECT ss.id,ss.status,ss.estimated_total,st.name store_name FROM shopping_sessions ss"
            + " JOIN stores st ON st.id=ss.store_id WHERE ss.user_id=? ORDER BY ss.id DESC LIMIT"
            + " 50",
        CurrentUser.id());
  }

  @GetMapping("/{id}")
  public Map<String, Object> get(@PathVariable long id) {
    var s =
        db.one(
            "SELECT ss.*,st.name store_name FROM shopping_sessions ss JOIN stores st ON"
                + " st.id=ss.store_id WHERE ss.id=? AND ss.user_id=?",
            id,
            CurrentUser.id());
    s.put(
        "items",
        db.rows(
            "SELECT si.*,p.name product_name FROM shopping_session_items si LEFT JOIN products p ON"
                + " p.id=si.product_id WHERE si.session_id=?",
            id));
    return s;
  }

  @PatchMapping("/{id}")
  public Map<String, Object> check(@PathVariable long id, @Valid @RequestBody Check c) {
    get(id);
    Db.require(
        db.update(
                "UPDATE shopping_session_items SET purchased=? WHERE id=? AND session_id=?",
                c.purchased(),
                c.itemId(),
                id)
            == 1,
        "Item not found");
    return get(id);
  }

  @PostMapping("/{id}/complete")
  public Map<String, Object> complete(@PathVariable long id) {
    get(id);
    db.update(
        "UPDATE shopping_sessions SET status='COMPLETED',completed_at=CURRENT_TIMESTAMP(6) WHERE"
            + " id=?",
        id);
    return get(id);
  }
}
