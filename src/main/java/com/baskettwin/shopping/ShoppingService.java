package com.baskettwin.shopping;

import com.baskettwin.ai.contract.*;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.common.Db;
import com.baskettwin.product.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ShoppingService {
  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.product.CanonicalCatalog canonical;

  private final Db db;
  @org.springframework.beans.factory.annotation.Autowired private MatchingCoordinator coordinator;

  @org.springframework.beans.factory.annotation.Autowired
  private ProductEligibilityService eligibility;

  private final ShoppingListExtractionProvider extraction;
  private final ProductMatchingProvider matching;
  private final CatalogService catalog;

  @org.springframework.beans.factory.annotation.Autowired
  private org.springframework.transaction.support.TransactionTemplate tx;

  @org.springframework.beans.factory.annotation.Autowired
  private com.fasterxml.jackson.databind.ObjectMapper json;

  public ShoppingService(
      Db db,
      ShoppingListExtractionProvider extraction,
      ProductMatchingProvider matching,
      CatalogService catalog) {
    this.db = db;
    this.extraction = extraction;
    this.matching = matching;
    this.catalog = catalog;
  }

  public record ItemInput(
      Long id,
      @NotBlank @Size(max = 250) String rawText,
      @NotBlank @Size(max = 100) String intent,
      @DecimalMin("0.001") @DecimalMax("100000") BigDecimal quantity,
      @Pattern(regexp = "PIECE|G|KG|ML|L") String unit,
      @Size(max = 100) String brandHint,
      @Size(max = 100) String packageSizeHint,
      @Size(max = 300) String dietaryConstraints,
      boolean confirmed,
      Long productId) {}

  public record ListEdit(
      @PositiveOrZero long version,
      @NotBlank @Size(max = 150) String title,
      @NotEmpty @Size(max = 100) List<@Valid ItemInput> items) {}

  public Map<String, Object> get(long user, long id) {
    var list = db.one("SELECT * FROM shopping_lists WHERE id=? AND user_id=?", id, user);
    var items = db.rows("SELECT * FROM shopping_list_items WHERE list_id=? ORDER BY id", id);
    var candidates =
        db.rows(
            "SELECT c.item_id,p.*,b.name brand FROM shopping_item_candidates c JOIN products p ON"
                + " p.id=c.product_id JOIN brands b ON b.id=p.brand_id WHERE c.item_id IN (SELECT"
                + " id FROM shopping_list_items WHERE list_id=?) ORDER BY c.score DESC,p.id",
            id);
    var productIds = new LinkedHashSet<Long>();
    items.stream()
        .filter(i -> i.get("productId") != null)
        .forEach(i -> productIds.add(Db.id(i, "productId")));
    candidates.forEach(p -> productIds.add(Db.id(p, "id")));
    var products = new HashMap<Long, Map<String, Object>>();
    if (!productIds.isEmpty())
      eligibility
          .decorateAll(
              db.rows(
                  CatalogService.PRODUCTS
                      + " WHERE p.id IN ("
                      + String.join(",", Collections.nCopies(productIds.size(), "?"))
                      + ")",
                  productIds.toArray()))
          .forEach(p -> products.put(Db.id(p, "id"), p));
    for (var i : items) {
      if (i.get("productId") != null) i.put("product", products.get(Db.id(i, "productId")));
      i.put(
          "alternatives",
          candidates.stream()
              .filter(c -> Db.id(c, "itemId") == Db.id(i, "id"))
              .map(c -> products.get(Db.id(c, "id")))
              .filter(p -> p != null && Boolean.TRUE.equals(p.get("purchasable")))
              .toList());
    }
    list.put("items", items);
    list.put(
        "extraction",
        Map.of(
            "provider",
            Db.str(list, "extractionProvider"),
            "mocked",
            Db.bool(list, "extractionMocked"),
            "warning",
            Db.str(list, "extractionWarning")));
    return list;
  }

  public Map<String, Object> create(long user, String text, String fixture) {
    return create(user, new ExtractionInput(fixture, text, null));
  }

  public Map<String, Object> create(long user, ExtractionInput input) {
    var result = extraction.extract(input);
    return tx.execute(
        status -> {
          long id =
              db.insert(
                  "INSERT INTO shopping_lists(user_id,title) VALUES(?,'My shopping list')", user);
          db.update(
              "UPDATE shopping_lists SET"
                  + " extraction_provider=?,extraction_mocked=?,extraction_warning=? WHERE id=?",
              result.metadata().provider(),
              result.metadata().mocked(),
              result.metadata().warning(),
              id);
          for (var i : result.items())
            db.update(
                "INSERT INTO"
                    + " shopping_list_items(list_id,raw_text,intent,category_id,quantity,unit,brand_hint,package_size_hint,dietary_constraints,confidence)"
                    + " VALUES(?,?,?,?,?,?,?,?,?,?)",
                id,
                i.rawText(),
                i.normalizedIntent(),
                i.category(),
                i.quantity(),
                i.unit(),
                i.brandHint(),
                i.packageSizeHint(),
                String.join(",", i.dietaryConstraints()),
                i.confidence());
          var list = get(user, id);
          list.put("extraction", result.metadata());
          return list;
        });
  }

  @Transactional
  public Map<String, Object> edit(long user, long id, ListEdit edit) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    get(user, id);
    Db.conflict(
        db.update(
                "UPDATE shopping_lists SET title=?,status='REVIEW',version=version+1 WHERE id=? AND"
                    + " user_id=? AND version=?",
                edit.title(),
                id,
                user,
                edit.version())
            == 1);
    db.update(
        "DELETE c FROM comparison_choices c JOIN shopping_list_items i ON i.id=c.item_id WHERE"
            + " i.list_id=?",
        id);
    var existing =
        db.rows("SELECT id FROM shopping_list_items WHERE list_id=?", id).stream()
            .map(r -> Db.id(r, "id"))
            .toList();
    var retained = new HashSet<Long>();
    for (var i : edit.items()) {
      Long productId = i.productId() == null ? null : canonical.canonical(i.productId());
      String cat = ProductNormalizer.category(i.intent() + " " + i.rawText());
      Long itemId = i.id();
      if (itemId != null) {
        Db.require(existing.contains(itemId) && retained.add(itemId), "Invalid item");
        db.update(
            "UPDATE shopping_list_items SET"
                + " raw_text=?,intent=?,category_id=?,quantity=?,unit=?,brand_hint=?,package_size_hint=?,dietary_constraints=?,confirmed=?,product_id=?,explicit_choice=?,explanation=NULL"
                + " WHERE id=?",
            i.rawText(),
            i.intent(),
            cat,
            i.quantity(),
            i.unit(),
            i.brandHint(),
            i.packageSizeHint(),
            Objects.toString(i.dietaryConstraints(), ""),
            i.confirmed(),
            productId,
            i.productId() != null,
            itemId);
      } else {
        db.update(
            "INSERT INTO"
                + " shopping_list_items(list_id,raw_text,intent,category_id,quantity,unit,brand_hint,package_size_hint,dietary_constraints,confirmed,product_id,explicit_choice)"
                + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
            id,
            i.rawText(),
            i.intent(),
            cat,
            i.quantity(),
            i.unit(),
            i.brandHint(),
            i.packageSizeHint(),
            Objects.toString(i.dietaryConstraints(), ""),
            i.confirmed(),
            productId,
            i.productId() != null);
      }
    }
    for (long old : existing)
      if (!retained.contains(old)) db.update("DELETE FROM shopping_list_items WHERE id=?", old);
    return get(user, id);
  }

  public Map<String, Object> resolve(long user, long id) {
    long deadline = System.nanoTime() + java.time.Duration.ofSeconds(165).toNanos();
    var snapshot = get(user, id);
    long version = Db.id(snapshot, "version");
    long twinVersion =
        Db.id(db.one("SELECT version FROM digital_twins WHERE user_id=?", user), "version");
    record Pending(long itemId, ProductMatch match, String context) {}
    var pending = new ArrayList<Pending>();
    var items = db.rows("SELECT * FROM shopping_list_items WHERE list_id=?", id);
    Db.require(
        !items.isEmpty() && items.stream().allMatch(i -> Db.bool(i, "confirmed")),
        "Review and confirm your list items before matching products");
    String global =
        Db.str(
            db.one("SELECT dietary_constraints FROM user_settings WHERE user_id=?", user),
            "dietaryConstraints");
    if ("RESOLVED".equals(snapshot.get("status"))
        && items.stream()
            .allMatch(
                i ->
                    i.get("resolvedTwinVersion") != null
                        && Db.id(i, "resolvedTwinVersion") == twinVersion
                        && contextMatches(Db.str(i, "matchingContext"), global))) return snapshot;
    for (var i : items) {
      if (System.nanoTime() > deadline - java.time.Duration.ofSeconds(55).toNanos())
        throw new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
            "Product matching took too long. Choose catalog products manually or split the list and"
                + " retry.");
      var constraints =
          Arrays.stream((global + "," + Db.str(i, "dietaryConstraints")).split(","))
              .map(String::trim)
              .filter(s -> !s.isEmpty())
              .distinct()
              .toList();
      Long explicit =
          Db.bool(i, "explicitChoice") && i.get("productId") != null ? Db.id(i, "productId") : null;
      var candidates =
          catalog.candidates(
              user,
              Db.str(i, "categoryId"),
              Db.str(i, "intent"),
              Db.str(i, "rawText"),
              explicit,
              Db.money(i, "quantity"),
              Db.str(i, "unit"),
              Db.str(i, "brandHint"),
              constraints);
      var personal = catalog.personalContext(user, Db.str(i, "categoryId"));
      var match =
          coordinator.match(
              user,
              twinVersion,
              new MatchingInput(
                  Db.str(i, "intent"),
                  Db.str(i, "brandHint"),
                  constraints,
                  candidates,
                  explicit,
                  Db.str(i, "rawText")
                      + "; requested "
                      + i.get("quantity")
                      + " "
                      + Db.str(i, "unit"),
                  Db.money(i, "quantity"),
                  Db.str(i, "unit"),
                  Db.str(i, "packageSizeHint"),
                  personal));
      if (explicit != null)
        Db.require(
            match.preferred() != null && match.preferred().productId() == explicit,
            "Selected product conflicts with requirements or was rejected");
      try {
        pending.add(
            new Pending(
                Db.id(i, "id"),
                match,
                json.writeValueAsString(
                    Map.of(
                        "globalConstraints",
                        global,
                        "preferenceProductIds",
                        personal.stream().map(Candidate::productId).toList(),
                        "evidenceReceiptIds",
                        match.metadata().evidenceReceiptIds(),
                        "retrievedCandidates",
                        candidates.size(),
                        "quantity",
                        i.get("quantity"),
                        "unit",
                        i.get("unit")))));
      } catch (java.io.IOException ex) {
        throw new IllegalStateException(ex);
      }
    }
    return tx.execute(
        status -> {
          db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
          db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
          Db.conflict(
              Db.id(db.one("SELECT version FROM digital_twins WHERE user_id=?", user), "version")
                  == twinVersion);
          Db.conflict(
              Db.str(
                      db.one(
                          "SELECT dietary_constraints FROM user_settings WHERE user_id=? FOR"
                              + " UPDATE",
                          user),
                      "dietaryConstraints")
                  .equals(global));
          Db.conflict(
              db.update(
                      "UPDATE shopping_lists SET status='RESOLVED',version=version+1 WHERE id=? AND"
                          + " user_id=? AND version=?",
                      id,
                      user,
                      version)
                  == 1);
          for (var entry : pending) {
            var match = entry.match();
            Long preferred =
                match.preferred() == null
                    ? null
                    : canonical.canonical(match.preferred().productId());
            if (preferred != null) Db.conflict(eligibility.eligible(preferred));
            db.update(
                "UPDATE shopping_list_items SET"
                    + " product_id=?,explanation=?,match_type=?,confidence=?,matching_provider=?,matching_context=?,resolved_twin_version=?"
                    + " WHERE id=? AND list_id=?",
                preferred,
                match.explanation(),
                match.matchType(),
                match.metadata().confidence(),
                match.metadata().provider(),
                entry.context(),
                twinVersion,
                entry.itemId(),
                id);
            db.update("DELETE FROM shopping_item_candidates WHERE item_id=?", entry.itemId());
            var options = new ArrayList<>(match.alternatives());
            if (match.preferred() != null) options.addFirst(match.preferred());
            int rank = options.size();
            var retainedProducts = new HashSet<Long>();
            for (var candidate : options) {
              long candidateId = canonical.canonical(candidate.productId());
              if (retainedProducts.add(candidateId) && eligibility.eligible(candidateId))
                db.update(
                    "INSERT INTO shopping_item_candidates(item_id,product_id,score) VALUES(?,?,?)",
                    entry.itemId(),
                    candidateId,
                    rank--);
            }
          }
          return get(user, id);
        });
  }

  private boolean contextMatches(String context, String global) {
    try {
      return json.readTree(context).path("globalConstraints").asText().equals(global);
    } catch (Exception e) {
      return false;
    }
  }
}
