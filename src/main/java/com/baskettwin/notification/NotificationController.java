package com.baskettwin.notification;

import com.baskettwin.common.Db;
import com.baskettwin.security.CurrentUser;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {
  private final Db db;

  public NotificationController(Db db) {
    this.db = db;
  }

  @GetMapping
  public List<Map<String, Object>> list() {
    return db.rows(
        "SELECT * FROM notifications WHERE user_id=? ORDER BY id DESC LIMIT 50", CurrentUser.id());
  }

  @PatchMapping("/{id}/read")
  public Map<String, String> read(@PathVariable long id) {
    db.one("SELECT id FROM notifications WHERE id=? AND user_id=?", id, CurrentUser.id());
    db.update("UPDATE notifications SET is_read=true WHERE id=?", id);
    return Map.of("status", "READ");
  }
}
