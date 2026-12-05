package com.baskettwin.digitaltwin;

import com.baskettwin.common.Db;
import com.baskettwin.product.ProductNormalizer;
import com.baskettwin.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class ProfileController {
  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.storage.UploadStorage uploads;

  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.product.CanonicalCatalog canonical;

  private final Db db;
  private final TwinService twin;
  private final ProfileService profile;

  public ProfileController(Db db, TwinService twin, ProfileService profile) {
    this.db = db;
    this.twin = twin;
    this.profile = profile;
  }

  @GetMapping({"/profile", "/digital-twin/summary"})
  public Map<String, Object> get() {
    return twin.profile(CurrentUser.id());
  }

  @GetMapping("/digital-twin/favorite-products")
  public List<Map<String, Object>> products() {
    return profile.favorites(CurrentUser.id());
  }

  @GetMapping("/digital-twin/favorite-stores")
  public List<Map<String, Object>> stores() {
    return profile.stores(CurrentUser.id());
  }

  @GetMapping("/digital-twin/learned-associations")
  public List<Map<String, Object>> associations() {
    return profile.associations(CurrentUser.id());
  }

  public record Association(
      @NotBlank @Size(max = 100) String intent, @Positive long productId, boolean blocked) {}

  @PatchMapping("/digital-twin/learned-associations")
  @Transactional
  public Map<String, Object> association(@Valid @RequestBody Association a) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
    long productId = canonical.canonical(a.productId());
    long user = CurrentUser.id();
    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
    db.one("SELECT id FROM products WHERE id=?", productId);
    if (!a.blocked())
      for (var old : profile.associations(user))
        if (ProductNormalizer.normalize(a.intent())
                .equals(ProductNormalizer.normalize(Db.str(old, "intent")))
            && Db.id(old, "productId") != productId)
          db.update(
              "INSERT INTO twin_association_overrides(user_id,intent,product_id,blocked)"
                  + " VALUES(?,?,?,TRUE) ON DUPLICATE KEY UPDATE blocked=TRUE",
              user,
              ProductNormalizer.normalize(a.intent()),
              old.get("productId"));
    db.update(
        "INSERT INTO twin_association_overrides(user_id,intent,product_id,blocked) VALUES(?,?,?,?)"
            + " ON DUPLICATE KEY UPDATE blocked=VALUES(blocked)",
        user,
        ProductNormalizer.normalize(a.intent()),
        productId,
        a.blocked());
    changed(user);
    return get();
  }

  public record Brand(
      @NotBlank @Size(max = 40) String categoryId, @Positive long brandId, boolean remove) {}

  @PatchMapping("/digital-twin/brand-preferences")
  @Transactional
  public Map<String, Object> brand(@Valid @RequestBody Brand b) {
    long u = CurrentUser.id();
    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", u);
    if (b.remove())
      db.update(
          "DELETE FROM twin_brand_preferences WHERE user_id=? AND category_id=?",
          u,
          b.categoryId());
    else
      db.update(
          "INSERT INTO twin_brand_preferences(user_id,category_id,brand_id) VALUES(?,?,?) ON"
              + " DUPLICATE KEY UPDATE brand_id=VALUES(brand_id)",
          u,
          b.categoryId(),
          b.brandId());
    changed(u);
    return get();
  }

  public record Store(@Positive long storeId, boolean remove) {}

  @PatchMapping("/digital-twin/favorite-stores")
  @Transactional
  public Map<String, Object> store(@Valid @RequestBody Store s) {
    long u = CurrentUser.id();
    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", u);
    if (s.remove())
      db.update("DELETE FROM twin_store_favorites WHERE user_id=? AND store_id=?", u, s.storeId());
    else
      db.update(
          "INSERT IGNORE INTO twin_store_favorites(user_id,store_id) VALUES(?,?)", u, s.storeId());
    changed(u);
    return get();
  }

  @PostMapping("/digital-twin/rebuild")
  public Map<String, Object> rebuild() {
    twin.rebuild(CurrentUser.id());
    return get();
  }

  @DeleteMapping("/digital-twin/purchase-history")
  @Transactional
  public Map<String, Object> clearHistory() {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    long u = CurrentUser.id();
    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", u);
    for (var file :
        db.rows("SELECT DISTINCT file_id FROM receipts WHERE user_id=? AND file_id IS NOT NULL", u))
      uploads.delete(u, Db.id(file, "fileId"));
    db.update("DELETE FROM receipts WHERE user_id=?", u);
    db.update("DELETE FROM shopping_sessions WHERE user_id=?", u);
    twin.reset(u);
    return get();
  }

  private void changed(long user) {
    db.update(
        "UPDATE digital_twins SET version=version+1,updated_at=CURRENT_TIMESTAMP(6) WHERE"
            + " user_id=?",
        user);
    twin.enqueue(user);
  }
}
