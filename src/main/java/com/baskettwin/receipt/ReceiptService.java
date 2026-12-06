package com.baskettwin.receipt;

import com.baskettwin.ai.contract.ReceiptExtractionProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.common.Db;
import com.baskettwin.digitaltwin.TwinService;
import com.baskettwin.storage.UploadStorage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReceiptService {
  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.product.CanonicalCatalog canonical;

  @org.springframework.beans.factory.annotation.Autowired
  private org.springframework.transaction.support.TransactionTemplate tx;

  private final Db db;
  private final ReceiptExtractionProvider extraction;
  private final TwinService twin;
  private final UploadStorage storage;

  public ReceiptService(
      Db db, ReceiptExtractionProvider extraction, TwinService twin, UploadStorage storage) {
    this.db = db;
    this.extraction = extraction;
    this.twin = twin;
    this.storage = storage;
  }

  public record LineEdit(
      @NotBlank @Size(max = 250) String rawDescription,
      Long productId,
      @DecimalMin("0.001") @DecimalMax("100000") BigDecimal quantity,
      @DecimalMin("0") BigDecimal unitPrice,
      @DecimalMin("0") @DecimalMax("100000000") BigDecimal lineTotal,
      @Size(max = 40) String barcode,
      Long sessionItemId,
      @Pattern(
              regexp =
                  "EXACT_MATCH|EQUIVALENT_PRODUCT|SUBSTITUTION|UNPLANNED_PURCHASE|NOT_PURCHASED|UNKNOWN")
          String matchStatus) {}

  public record Edit(
      @PositiveOrZero long version,
      @NotBlank @Size(max = 150) String storeName,
      Long storeId,
      @NotNull Instant purchasedAt,
      @DecimalMin("0") @DecimalMax("100000000") BigDecimal total,
      @NotEmpty @Size(max = 200) List<@Valid LineEdit> items) {}

  public Map<String, Object> scan(
      long user, Long session, UploadStorage.StoredFile file, String fixture) {
    return scan(user, session, file, fixture, false);
  }

  public Map<String, Object> scan(long user, Long session, UploadStorage.StoredFile file,
      String fixture, boolean automatic) {
    if (session != null)
      db.one("SELECT id FROM shopping_sessions WHERE id=? AND user_id=?", session, user);
    String hash =
        file != null
            ? file.hash()
            : (fixture == null
                ? UploadStorage.hash(
                    UUID.randomUUID().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))
                : storage.fixtureHash(fixture));
    var existing = db.rows("SELECT id FROM receipts WHERE user_id=? AND file_hash=?", user, hash);
    if (!existing.isEmpty()) {
      var r = automatic ? acceptAutomatically(user, Db.id(existing.getFirst(), "id")) : get(user, Db.id(existing.getFirst(), "id"));
      r.put("duplicate", true);
      return r;
    }
    var x =
        extraction.extract(
            new ExtractionInput(
                fixture, null, hash, file == null ? null : storage.read(user, file.id())));
    return tx.execute(
        transaction -> {
          db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
          db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
          var duplicate =
              db.rows("SELECT id FROM receipts WHERE user_id=? AND file_hash=?", user, hash);
          if (!duplicate.isEmpty()) {
            var receipt = automatic ? acceptAutomatically(user, Db.id(duplicate.getFirst(), "id")) : get(user, Db.id(duplicate.getFirst(), "id"));
            receipt.put("duplicate", true);
            return receipt;
          }
          long id =
              db.insert(
                  "INSERT INTO"
                      + " receipts(user_id,session_id,store_id,store_name,purchased_at,total,file_id,file_hash,mocked,provider,confidence,warning)"
                      + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                  user,
                  session,
                  x.storeId(),
                  x.storeName(),
                  java.sql.Timestamp.from(x.purchasedAt()),
                  x.total(),
                  file == null ? null : file.id(),
                  hash,
                  x.metadata().mocked(),
                  x.metadata().provider(),
                  x.metadata().confidence(),
                  x.metadata().warning());
          for (var l : x.items())
            db.update(
                "INSERT INTO"
                    + " receipt_items(receipt_id,raw_description,normalized_description,product_id,quantity,unit_price,line_total,barcode,confidence)"
                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                id,
                l.rawDescription(),
                l.normalizedDescription(),
                l.productId() == null ? null : canonical.canonical(l.productId()),
                l.quantity(),
                l.unitPrice(),
                l.lineTotal(),
                l.barcode(),
                l.confidence());
          reconcile(user, id);
          return automatic ? acceptAutomatically(user, id) : get(user, id);
        });
  }

  /** Accept extraction without claiming a human reviewed it. Unknown products remain unknown. */
  public Map<String, Object> acceptAutomatically(long user, long id) {
    return tx.execute(transaction -> {
      db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
      db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
      var receipt = db.one("SELECT * FROM receipts WHERE id=? AND user_id=? FOR UPDATE", id, user);
      if ("CONFIRMED".equals(receipt.get("status"))) return get(user, id);
      var lines = db.rows("SELECT * FROM receipt_items WHERE receipt_id=?", id);
      if (lines.isEmpty()) throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
          "No receipt items could be read. Try a clearer image.");
      for (var line : lines) {
        if (line.get("productId") != null) continue;
        String barcode = Db.str(line, "barcode");
        var matches = barcode.isBlank() ? List.<Map<String,Object>>of()
            : db.rows("SELECT DISTINCT product_id id FROM product_identifiers WHERE value=?", barcode);
        if (matches.isEmpty()) {
          String name = Db.str(line, "normalizedDescription");
          String raw = Db.str(line, "rawDescription");
          String normalized = com.baskettwin.product.ProductNormalizer.normalize(name.isBlank() ? raw : name);
          if (!normalized.isBlank()) matches = db.rows(
              "SELECT DISTINCT p.id FROM products p WHERE p.merged_into_product_id IS NULL AND (p.normalized_name=? OR p.name=? OR p.name=? OR p.id IN (SELECT product_id FROM product_aliases WHERE alias=? OR alias=?)) LIMIT 2",
              normalized, name, raw, raw, normalized);
        }
        // No preference-driven guesses: a receipt is evidence of what was actually bought.
        var ids = matches.stream().map(m -> canonical.canonical(Db.id(m, "id"))).distinct().toList();
        if (ids.size() == 1) db.update("UPDATE receipt_items SET product_id=? WHERE id=?", ids.getFirst(), line.get("id"));
      }
      reconcile(user, id);
      return confirmInternal(user, id, Db.id(receipt, "version"), true);
    });
  }

  public Map<String, Object> get(long user, long id) {
    var r = db.one("SELECT * FROM receipts WHERE id=? AND user_id=?", id, user);
    r.put(
        "items",
        db.rows(
            "SELECT i.*,p.name product_name,p.category_id,m.session_item_id,m.status"
                + " match_status,m.confirmed match_confirmed FROM receipt_items i LEFT JOIN"
                + " products p ON p.id=i.product_id LEFT JOIN receipt_item_matches m ON"
                + " m.receipt_item_id=i.id WHERE i.receipt_id=? ORDER BY i.id",
            id));
    r.put(
        "notPurchased",
        r.get("sessionId") == null
            ? List.of()
            : db.rows(
                "SELECT si.*,p.name product_name,'NOT_PURCHASED' match_status FROM"
                    + " shopping_session_items si LEFT JOIN products p ON p.id=si.product_id WHERE"
                    + " si.session_id=? AND si.id NOT IN (SELECT m.session_item_id FROM"
                    + " receipt_item_matches m JOIN receipt_items i ON i.id=m.receipt_item_id WHERE"
                    + " i.receipt_id=? AND m.session_item_id IS NOT NULL)",
                r.get("sessionId"),
                id));
    return r;
  }

  @Transactional
  public Map<String, Object> reconcile(long user, long id) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    db.one("SELECT id FROM receipts WHERE id=? AND user_id=? FOR UPDATE", id, user);
    var r = get(user, id);
    Db.require(!"CONFIRMED".equals(r.get("status")), "Confirmed receipts cannot be edited");
    var planned =
        r.get("sessionId") == null
            ? List.<Map<String, Object>>of()
            : db.rows(
                "SELECT si.*,p.category_id FROM shopping_session_items si LEFT JOIN products p ON"
                    + " p.id=si.product_id WHERE si.session_id=?",
                r.get("sessionId"));
    var used = new HashSet<Long>();
    for (var line :
        db.rows(
            "SELECT i.*,p.category_id FROM receipt_items i LEFT JOIN products p ON"
                + " p.id=i.product_id WHERE receipt_id=?",
            id)) {
      var match =
          planned.stream()
              .filter(p -> !used.contains(Db.id(p, "id")))
              .filter(
                  p ->
                      Objects.equals(p.get("productId"), line.get("productId"))
                          || Objects.equals(p.get("categoryId"), line.get("categoryId")))
              .findFirst()
              .orElse(null);
      Long si = match == null ? null : Db.id(match, "id");
      if (si != null) used.add(si);
      String status =
          Reconciliation.classify(
              line.get("productId") == null ? null : Db.id(line, "productId"),
              match == null || match.get("productId") == null ? null : Db.id(match, "productId"),
              Db.str(line, "categoryId"),
              match == null ? null : Db.str(match, "categoryId"));
      if (match != null
          && match.get("preferredProductId") != null
          && line.get("productId") != null
          && !Objects.equals(match.get("preferredProductId"), line.get("productId"))
          && !"UNPLANNED_PURCHASE".equals(status)) status = "SUBSTITUTION";
      db.update(
          "INSERT INTO receipt_item_matches(receipt_item_id,session_item_id,status) VALUES(?,?,?)"
              + " ON DUPLICATE KEY UPDATE"
              + " session_item_id=VALUES(session_item_id),status=VALUES(status),confirmed=false",
          Db.id(line, "id"),
          si,
          status);
    }
    return get(user, id);
  }

  @Transactional
  public Map<String, Object> edit(long user, long id, Edit e) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    var r = get(user, id);
    Db.require(!"CONFIRMED".equals(r.get("status")), "Confirmed receipts cannot be edited");
    Db.require(
        !e.purchasedAt().isAfter(Instant.now().plusSeconds(86400)),
        "Purchase date is in the future");
    if (e.storeId() != null) db.one("SELECT id FROM stores WHERE id=?", e.storeId());
    Db.conflict(
        db.update(
                "UPDATE receipts SET"
                    + " store_name=?,store_id=?,purchased_at=?,total=?,version=version+1 WHERE id=?"
                    + " AND user_id=? AND version=?",
                e.storeName(),
                e.storeId(),
                java.sql.Timestamp.from(e.purchasedAt()),
                e.total(),
                id,
                user,
                e.version())
            == 1);
    db.update("DELETE FROM receipt_items WHERE receipt_id=?", id);
    var matched = new HashSet<Long>();
    for (var l : e.items()) {
      Long productId = l.productId() == null ? null : canonical.canonical(l.productId());
      String name = l.rawDescription();
      if (productId != null) {
        var p = db.one("SELECT name FROM products WHERE id=?", productId);
        name = Db.str(p, "name");
      }
      String status = Objects.toString(l.matchStatus(), "UNKNOWN");
      Db.require(
          l.unitPrice() == null
              || l.unitPrice()
                      .multiply(l.quantity())
                      .subtract(l.lineTotal())
                      .abs()
                      .compareTo(new BigDecimal("1.00"))
                  <= 0,
          "Unit price and line total disagree");
      if (l.sessionItemId() != null) {
        Db.require(
            r.get("sessionId") != null && matched.add(l.sessionItemId()),
            "A planned item can be matched once per receipt");
        var si =
            db.one(
                "SELECT si.*,p.category_id FROM shopping_session_items si LEFT JOIN products p ON"
                    + " p.id=si.product_id WHERE si.id=? AND si.session_id=?",
                l.sessionItemId(),
                r.get("sessionId"));
        if (status.equals("EXACT_MATCH"))
          Db.require(
              productId != null
                  && si.get("productId") != null
                  && productId.longValue() == Db.id(si, "productId"),
              "Exact match requires the recommended product");
        if (status.equals("EQUIVALENT_PRODUCT") || status.equals("SUBSTITUTION")) {
          Db.require(productId != null, "Select a product");
          var p = db.one("SELECT * FROM products WHERE id=?", productId);
          Db.require(
              Objects.equals(si.get("categoryId"), p.get("categoryId")),
              "Substitution must match the intended category");
        }
      } else
        Db.require(
            !List.of("EXACT_MATCH", "EQUIVALENT_PRODUCT", "SUBSTITUTION").contains(status),
            "Select the matching planned item");
      long line =
          db.insert(
              "INSERT INTO"
                  + " receipt_items(receipt_id,raw_description,normalized_description,product_id,quantity,unit_price,line_total,barcode,confidence)"
                  + " VALUES(?,?,?,?,?,?,?,?,1)",
              id,
              l.rawDescription(),
              name,
              productId,
              l.quantity(),
              l.unitPrice(),
              l.lineTotal(),
              l.barcode());
      db.update(
          "INSERT INTO receipt_item_matches(receipt_item_id,session_item_id,status) VALUES(?,?,?)",
          line,
          l.sessionItemId(),
          status);
    }
    return get(user, id);
  }

  @Transactional
  public Map<String, Object> confirm(long user, long id) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    return confirm(user, id, Db.id(get(user, id), "version"));
  }

  @Transactional
  public Map<String, Object> confirm(long user, long id, long expectedVersion) {
    return confirmInternal(user, id, expectedVersion, false);
  }

  private Map<String, Object> confirmInternal(long user, long id, long expectedVersion, boolean automatic) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
    var r = db.one("SELECT * FROM receipts WHERE id=? AND user_id=? FOR UPDATE", id, user);
    long version = Db.id(r, "version");
    if ("CONFIRMED".equals(r.get("status"))) {
      Db.conflict(expectedVersion == version || expectedVersion == version - 1);
      return get(user, id);
    }
    Db.conflict(expectedVersion == version);
    var lines =
        db.rows(
            "SELECT"
                + " i.*,p.category_id,m.status,m.session_item_id,si.intent,si.preferred_product_id,si.product_id"
                + " recommended_product_id,si.substitution_reason FROM receipt_items i LEFT JOIN"
                + " products p ON p.id=i.product_id JOIN receipt_item_matches m ON"
                + " m.receipt_item_id=i.id LEFT JOIN shopping_session_items si ON"
                + " si.id=m.session_item_id WHERE i.receipt_id=?",
            id);
    Db.require(
        !lines.isEmpty() && (automatic || !Db.str(r, "storeName").isBlank()), "Review the receipt details first");
    BigDecimal sum =
        lines.stream().map(l -> Db.money(l, "lineTotal")).reduce(BigDecimal.ZERO, BigDecimal::add);
    boolean totalsMatch = sum.subtract(Db.money(r, "total")).abs().compareTo(new BigDecimal("1.00")) <= 0;
    if (!automatic) Db.require(totalsMatch, "Receipt total must equal reviewed line totals (within 1 HUF rounding)");
    if (automatic && !totalsMatch) db.update(
        "UPDATE receipts SET warning=CONCAT(LEFT(COALESCE(warning,''),850), ' Extracted total differs from line totals; original amounts retained.') WHERE id=?", id);
    for (var line : lines) {
      String status = Db.str(line, "status");
      if (List.of("EXACT_MATCH", "EQUIVALENT_PRODUCT", "SUBSTITUTION", "UNPLANNED_PURCHASE")
          .contains(status)) {
        Db.require(
            line.get("productId") != null,
            "Select a product for every confirmed purchase, or mark Unknown");
        db.update(
            "INSERT INTO"
                + " purchase_events(user_id,receipt_item_id,receipt_id,product_id,category_id,intent,quantity,amount,purchased_at)"
                + " VALUES(?,?,?,?,?,?,?,?,?)",
            user,
            Db.id(line, "id"),
            id,
            line.get("productId"),
            line.get("categoryId"),
            line.get("intent") == null ? line.get("categoryId") : line.get("intent"),
            line.get("quantity"),
            line.get("lineTotal"),
            r.get("purchasedAt"));
      }
      boolean contextual =
          "SUBSTITUTION".equals(status)
              || line.get("preferredProductId") != null
                  && line.get("productId") != null
                  && !Objects.equals(line.get("preferredProductId"), line.get("productId"));
      db.update(
          "UPDATE purchase_events SET"
              + " preferred_product_id=?,recommended_product_id=?,substitution_reason=?,contextual_substitution=?,substitute_accepted=?"
              + " WHERE receipt_item_id=? AND user_id=?",
          line.get("preferredProductId"),
          line.get("recommendedProductId"),
          line.get("substitutionReason"),
          contextual,
          contextual,
          line.get("id"),
          user);
      db.update(
          "UPDATE receipt_item_matches SET confirmed=true WHERE receipt_item_id=?",
          Db.id(line, "id"));
    }
    db.update(
        "UPDATE receipts SET status='CONFIRMED',confirmation_mode=?,confirmed_at=CURRENT_TIMESTAMP(6),version=version+1"
            + " WHERE id=?",
        automatic ? "AUTOMATIC" : "MANUAL", id);
    db.update(
        "INSERT INTO preference_events(user_id,receipt_id,description) VALUES(?,?,?)",
        user, id, automatic ? "Automatically processed receipt updated observed product preferences." : "Confirmed receipt updated observed product preferences.");
    if (r.get("sessionId") != null) {
      db.update(
          "UPDATE shopping_sessions SET status='COMPLETED',completed_at=CURRENT_TIMESTAMP(6) WHERE"
              + " id=?",
          r.get("sessionId"));
      db.update(
          "UPDATE notifications SET is_read=true WHERE session_id=? AND user_id=?",
          r.get("sessionId"),
          user);
    }
    twin.rebuild(user);
    return get(user, id);
  }

  @Transactional
  public Map<String, Object> reopen(long user, long id, long version) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
    var receipt = db.one("SELECT * FROM receipts WHERE id=? AND user_id=? FOR UPDATE", id, user);
    Db.conflict(Db.id(receipt, "version") == version);
    Db.require("CONFIRMED".equals(receipt.get("status")), "Only confirmed receipts need reopening");
    db.update("DELETE FROM purchase_events WHERE receipt_id=? AND user_id=?", id, user);
    db.update(
        "UPDATE receipt_item_matches m JOIN receipt_items i ON i.id=m.receipt_item_id SET"
            + " m.confirmed=FALSE WHERE i.receipt_id=?",
        id);
    db.update(
        "UPDATE receipts SET status='REVIEW',confirmed_at=NULL,version=version+1 WHERE id=?", id);
    twin.rebuild(user);
    return get(user, id);
  }

  @Transactional
  public void delete(long user, long id) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
    get(user, id);
    db.update("DELETE FROM receipts WHERE id=? AND user_id=?", id, user);
    twin.rebuild(user);
  }
}
