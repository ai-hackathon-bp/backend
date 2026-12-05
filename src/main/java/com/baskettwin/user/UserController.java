package com.baskettwin.user;

import com.baskettwin.common.Db;
import com.baskettwin.security.CurrentUser;
import com.baskettwin.storage.UploadStorage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/users/me")
public class UserController {
  private final Db db;
  private final UploadStorage storage;

  public UserController(Db db, UploadStorage storage) {
    this.db = db;
    this.storage = storage;
  }

  public record Settings(
      @NotBlank @Size(max = 80) String displayName,
      @Pattern(regexp = "en|hu") String language,
      @DecimalMin("-90") @DecimalMax("90") double latitude,
      @DecimalMin("-180") @DecimalMax("180") double longitude,
      @Size(max = 500) String dietaryConstraints) {}

  @GetMapping
  public Map<String, Object> get() {
    var u =
        db.one(
            "SELECT u.id,u.email,u.display_name,u.demo,s.language,s.dietary_constraints FROM users"
                + " u JOIN user_settings s ON s.user_id=u.id WHERE u.id=?",
            CurrentUser.id());
    u.put(
        "location",
        db.one(
            "SELECT label,latitude,longitude FROM user_locations WHERE user_id=? ORDER BY id LIMIT"
                + " 1",
            CurrentUser.id()));
    return u;
  }

  @PatchMapping
  @Transactional
  public Map<String, Object> update(@Valid @RequestBody Settings s) {
    long u = CurrentUser.id();
    db.update("UPDATE users SET display_name=? WHERE id=?", s.displayName(), u);
    db.update(
        "UPDATE user_settings SET language=?,dietary_constraints=? WHERE user_id=?",
        s.language(),
        Objects.toString(s.dietaryConstraints(), ""),
        u);
    db.update(
        "UPDATE user_locations SET latitude=?,longitude=? WHERE user_id=?",
        s.latitude(),
        s.longitude(),
        u);
    return get();
  }

  @DeleteMapping
  @Transactional
  public Map<String, String> delete(HttpServletRequest r) {
    storage.deleteAll(CurrentUser.id());
    db.update("DELETE FROM users WHERE id=?", CurrentUser.id());
    r.getSession().invalidate();
    org.springframework.security.core.context.SecurityContextHolder.clearContext();
    return Map.of("status", "DELETED");
  }
}
