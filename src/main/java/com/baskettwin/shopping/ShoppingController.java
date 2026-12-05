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

  public record Preferences(
      @DecimalMin("-90") @DecimalMax("90") double latitude,
      @DecimalMin("-180") @DecimalMax("180") double longitude,
      @DecimalMin("0.1") @DecimalMax("20") double radius,
      @NotBlank @Size(max = 200) String locationLabel,
      @NotNull @Size(max = 40) List<@Size(max = 80) String> chains,
      @Pattern(regexp = "price|match|nearest|balance") @NotNull String ranking) {}

  @GetMapping("/shopping-lists/{id}/preferences")
  public Map<String, Object> preferences(@PathVariable long id) {
    shopping.get(CurrentUser.id(), id);
    var rows = db.rows("SELECT * FROM shopping_preferences WHERE list_id=?", id);
    if (rows.isEmpty()) return Map.of();
    var row = rows.getFirst();
    row.put(
        "chains",
        Db.str(row, "chains").isEmpty()
            ? List.of()
            : Arrays.asList(Db.str(row, "chains").split("\\|")));
    return row;
  }

  @PutMapping("/shopping-lists/{id}/preferences")
  public Map<String, Object> savePreferences(
      @PathVariable long id, @Valid @RequestBody Preferences p) {
    shopping.get(CurrentUser.id(), id);
    Db.require(p.chains().stream().noneMatch(c -> c.contains("|")), "Invalid chain");
    db.update(
        "INSERT INTO"
            + " shopping_preferences(list_id,latitude,longitude,radius,location_label,chains,ranking)"
            + " VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE"
            + " latitude=VALUES(latitude),longitude=VALUES(longitude),radius=VALUES(radius),location_label=VALUES(location_label),chains=VALUES(chains),ranking=VALUES(ranking)",
        id,
        p.latitude(),
        p.longitude(),
        p.radius(),
        p.locationLabel(),
        String.join("|", p.chains()),
        p.ranking());
    return preferences(id);
  }

  @GetMapping("/shopping-lists/{id}/comparison")
  public Map<String, Object> latestComparison(@PathVariable long id) {
    shopping.get(CurrentUser.id(), id);
    var c =
        db.one(
            "SELECT id FROM shopping_comparisons WHERE list_id=? AND user_id=? ORDER BY id DESC"
                + " LIMIT 1",
            id,
            CurrentUser.id());
    return comparisons.get(CurrentUser.id(), Db.id(c, "id"));
  }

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
        CurrentUser.id(),
        new com.baskettwin.ai.dto.AiModels.ExtractionInput(
            "shopping-list".equals(fixture) ? fixture : null,
            null,
            f.hash(),
            storage.read(CurrentUser.id(), f.id())));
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

  public record StoreSelection(
      @Positive long storeId,
      @Positive long itemId,
      @Positive long productId,
      @Pattern(regexp = "ACCEPT|REJECT") @NotNull String action) {}

  @PostMapping("/comparisons/{id}/store-choice")
  public Map<String, Object> choose(@PathVariable long id, @Valid @RequestBody StoreSelection s) {
    return comparisons.choose(
        CurrentUser.id(), id, s.storeId(), s.itemId(), s.productId(), s.action());
  }

  @PostMapping("/comparisons/{id}/refresh")
  public Map<String, Object> refresh(@PathVariable long id) {
    return comparisons.refresh(CurrentUser.id(), id);
  }

  public record SubstitutePolicy(boolean allowed) {}

  @PutMapping("/shopping-lists/{id}/items/{itemId}/substitution")
  public Map<String, Object> policy(
      @PathVariable long id, @PathVariable long itemId, @RequestBody SubstitutePolicy policy) {
    shopping.get(CurrentUser.id(), id);
    Db.require(
        db.update(
                "UPDATE shopping_list_items SET substitution_allowed=? WHERE id=? AND list_id=?",
                policy.allowed(),
                itemId,
                id)
            == 1,
        "Item not found");
    db.update("UPDATE shopping_lists SET version=version+1 WHERE id=?", id);
    return shopping.get(CurrentUser.id(), id);
  }
}
