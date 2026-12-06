package com.baskettwin.receipt;

import com.baskettwin.common.Db;
import com.baskettwin.security.CurrentUser;
import com.baskettwin.storage.UploadStorage;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/receipts")
public class ReceiptController {
  private final ReceiptService receipts;
  private final UploadStorage storage;
  private final Db db;

  public ReceiptController(ReceiptService receipts, UploadStorage storage, Db db) {
    this.receipts = receipts;
    this.storage = storage;
    this.db = db;
  }

  @PostMapping(value = "/scan", consumes = "multipart/form-data")
  public Map<String, Object> scan(
      @RequestPart(required = false) MultipartFile file,
      @RequestParam(required = false) String fixture,
      @RequestParam(required = false) Long sessionId) {
    return extract(file, fixture, sessionId, false);
  }

  private Map<String, Object> extract(MultipartFile file, String fixture, Long sessionId, boolean automatic) {
    long u = CurrentUser.id();
    if (fixture != null) storage.requireDemo(u);
    var f = file == null ? null : storage.save(u, file);
    if (fixture == null && f != null) {
      fixture = storage.fixtureFor(f.hash());
      if (fixture != null) storage.requireDemo(u);
    }
    return receipts.scan(u, sessionId, f, fixture, automatic);
  }

  @PostMapping(value = "/ingest", consumes = "multipart/form-data")
  public Map<String, Object> ingest(
      @RequestPart(required = false) MultipartFile file,
      @RequestParam(required = false) String fixture,
      @RequestParam(required = false) Long sessionId) {
    Db.require(file != null || fixture != null, "Upload a receipt image");
    return extract(file, fixture, sessionId, true);
  }

  @GetMapping
  public List<Map<String, Object>> list(@RequestParam(defaultValue = "0") int page) {
    Db.require(page >= 0, "Invalid page");
    return db.rows(
        "SELECT id,store_name,total,purchased_at,status,mocked,confirmation_mode FROM receipts WHERE user_id=? ORDER"
            + " BY id DESC LIMIT 50 OFFSET ?",
        CurrentUser.id(),
        page * 50);
  }

  @GetMapping("/{id}")
  public Map<String, Object> get(@PathVariable long id) {
    return receipts.get(CurrentUser.id(), id);
  }

  @PatchMapping("/{id}")
  public Map<String, Object> edit(
      @PathVariable long id, @Valid @RequestBody ReceiptService.Edit e) {
    return receipts.edit(CurrentUser.id(), id, e);
  }

  @PostMapping("/{id}/reconcile")
  public Map<String, Object> reconcile(@PathVariable long id) {
    return receipts.reconcile(CurrentUser.id(), id);
  }

  public record Confirmation(
      boolean confirmed,
      @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.PositiveOrZero
          Long version) {}

  public record Revision(@jakarta.validation.constraints.PositiveOrZero long version) {}

  @PostMapping("/{id}/reopen")
  public Map<String, Object> reopen(@PathVariable long id, @Valid @RequestBody Revision revision) {
    return receipts.reopen(CurrentUser.id(), id, revision.version());
  }

  @PostMapping("/{id}/confirm")
  public Map<String, Object> confirm(@PathVariable long id, @Valid @RequestBody Confirmation c) {
    Db.require(c.confirmed(), "Review and confirm this receipt first");
    return receipts.confirm(CurrentUser.id(), id, c.version());
  }

  @DeleteMapping("/{id}")
  public Map<String, String> delete(@PathVariable long id) {
    var receipt = receipts.get(CurrentUser.id(), id);
    receipts.delete(CurrentUser.id(), id);
    if (receipt.get("fileId") != null) storage.delete(CurrentUser.id(), Db.id(receipt, "fileId"));
    return Map.of("status", "DELETED");
  }
}
