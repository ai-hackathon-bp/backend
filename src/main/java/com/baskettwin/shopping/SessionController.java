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
  private final ShoppingService shopping;

  public SessionController(Db db, ShoppingService shopping) {
    this.db = db;
    this.shopping = shopping;
  }

  public record Start(@Positive long listId, @Positive long storeId) {}

  public record Check(@Positive long itemId, boolean purchased) {}

  @PostMapping
  @Transactional
  public Map<String, Object> start(@Valid @RequestBody Start s) {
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
    db.update(
        "INSERT INTO"
            + " shopping_session_items(session_id,list_item_id,product_id,intent,quantity,unit)"
            + " SELECT ?,id,product_id,intent,quantity,unit FROM shopping_list_items WHERE"
            + " list_id=?",
        id,
        s.listId());
    db.update(
        "INSERT INTO notifications(user_id,session_id,message) VALUES(?,?,'After shopping, upload"
            + " and confirm your receipt to teach your Digital Twin.')",
        u,
        id);
    return get(id);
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
