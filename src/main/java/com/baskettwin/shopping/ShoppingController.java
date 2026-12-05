package com.baskettwin.shopping;

import com.baskettwin.common.Db;
import com.baskettwin.security.CurrentUser;
import com.baskettwin.storage.UploadStorage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class ShoppingController {
  private final Db db;
  private final ShoppingService shopping;
  private final ComparisonService comparisons;
  private final UploadStorage storage;

  public ShoppingController(
      Db db, ShoppingService shopping, ComparisonService comparisons, UploadStorage storage) {
    this.db = db;
    this.shopping = shopping;
    this.comparisons = comparisons;
    this.storage = storage;
  }

  public record Create(@Size(max = 10000) String text, String fixture) {}

  public record Location(
      @DecimalMin("-90") @DecimalMax("90") double latitude,
      @DecimalMin("-180") @DecimalMax("180") double longitude,
      @DecimalMin("0.1") @DecimalMax("20") double radius) {}

  public record Selection(@Positive long itemId, @Positive long productId) {}

  @PostMapping("/shopping-lists")
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, Object> create(@Valid @RequestBody Create c) {
    if (c.fixture() != null) storage.requireDemo(CurrentUser.id());
    return shopping.create(CurrentUser.id(), c.text(), c.fixture());
  }

  @PostMapping(value = "/shopping-lists/scan", consumes = "multipart/form-data")
  public Map<String, Object> scan(@RequestPart MultipartFile file) {
    var f = storage.save(CurrentUser.id(), file);
    String fixture = storage.fixtureFor(f.hash());
    if (fixture != null) storage.requireDemo(CurrentUser.id());
    return shopping.create(
        CurrentUser.id(), null, "shopping-list".equals(fixture) ? fixture : null);
  }

  @GetMapping("/shopping-lists")
  public List<Map<String, Object>> lists(@RequestParam(defaultValue = "0") int page) {
    Db.require(page >= 0, "Invalid page");
    return db.rows(
        "SELECT * FROM shopping_lists WHERE user_id=? ORDER BY id DESC LIMIT 50 OFFSET ?",
        CurrentUser.id(),
        page * 50);
  }

  @GetMapping("/shopping-lists/{id}")
  public Map<String, Object> get(@PathVariable long id) {
    return shopping.get(CurrentUser.id(), id);
  }

  @PatchMapping("/shopping-lists/{id}")
  public Map<String, Object> edit(
      @PathVariable long id, @Valid @RequestBody ShoppingService.ListEdit edit) {
    return shopping.edit(CurrentUser.id(), id, edit);
  }

  @DeleteMapping("/shopping-lists/{id}")
  public Map<String, String> delete(@PathVariable long id) {
    shopping.get(CurrentUser.id(), id);
    db.update("DELETE FROM shopping_lists WHERE id=? AND user_id=?", id, CurrentUser.id());
    return Map.of("status", "DELETED");
  }

  @PostMapping("/shopping-lists/{id}/resolve-products")
  public Map<String, Object> resolve(@PathVariable long id) {
    return shopping.resolve(CurrentUser.id(), id);
  }

  @PostMapping("/shopping-lists/{id}/compare")
  public Map<String, Object> compare(@PathVariable long id, @Valid @RequestBody Location l) {
    return comparisons.create(CurrentUser.id(), id, l.latitude(), l.longitude(), l.radius());
  }

  @GetMapping("/comparisons/{id}")
  public Map<String, Object> comparison(@PathVariable long id) {
    return comparisons.get(CurrentUser.id(), id);
  }

  @SuppressWarnings("unchecked")
  @GetMapping("/comparisons/{id}/stores/{storeId}")
  public Map<String, Object> store(@PathVariable long id, @PathVariable long storeId) {
    return ((List<Map<String, Object>>) comparisons.get(CurrentUser.id(), id).get("baskets"))
        .stream()
            .filter(b -> Db.id((Map<String, Object>) b.get("store"), "id") == storeId)
            .findFirst()
            .orElseThrow(
                () ->
                    new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.NOT_FOUND));
  }

  @PostMapping("/comparisons/{id}/recalculate")
  public Map<String, Object> recalculate(@PathVariable long id, @Valid @RequestBody Selection s) {
    return comparisons.recalculate(CurrentUser.id(), id, s.itemId(), s.productId());
  }
}
