package com.baskettwin.product;

import com.baskettwin.common.Db;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CatalogMaintenance {
  private final Db db;
  private final CanonicalCatalog catalog;
  private final TransactionTemplate tx;
  private final ObjectMapper json;

  public CatalogMaintenance(
      Db db, CanonicalCatalog catalog, TransactionTemplate tx, ObjectMapper json) {
    this.db = db;
    this.catalog = catalog;
    this.tx = tx;
    this.json = json;
  }

  private List<Map<String, Object>> products() {
    var rows =
        db.rows(
            "SELECT p.*,b.name brand FROM products p JOIN brands b ON b.id=p.brand_id WHERE"
                + " p.merged_into_product_id IS NULL AND p.synthetic=FALSE ORDER BY p.id");
    for (var p : rows) {
      if (!ProductIdentity.knownBrand(Db.str(p, "brand")))
        p.put("brand", catalog.brandName(Db.str(p, "name"), null));
      String category = ProductNormalizer.category(Db.str(p, "name"));
      if (!category.equals("other")) p.put("categoryId", category);
    }
    return rows;
  }

  public Map<String, Object> run(boolean apply, int limit) {
    Db.require(limit >= 1 && limit <= 1000, "Merge limit must be 1–1000");
    if (apply)
      return tx.execute(
          status -> {
            // Identity writers use this lock too. Planning, proof and reference rewrites are
            // atomic.
            db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
            return runLocked(true, limit);
          });
    return runLocked(false, limit);
  }

  private Map<String, Object> runLocked(boolean apply, int limit) {
    var rows = products();
    var grouped = new LinkedHashMap<String, List<Map<String, Object>>>();
    int deferred = 0;
    for (var p : rows) {
      String key = ProductIdentity.key(p);
      if (key == null) {
        deferred++;
        continue;
      }
      grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(p);
    }
    var verifiedIds = new HashMap<Long, Set<String>>();
    db.rows("SELECT product_id,value FROM product_identifiers WHERE verified=TRUE")
        .forEach(
            i ->
                verifiedIds
                    .computeIfAbsent(Db.id(i, "productId"), k -> new HashSet<>())
                    .add(Db.str(i, "value")));
    var metadata =
        db.rows(
            "SELECT"
                + " id,product_id,source_id,COALESCE(verified_gtin,JSON_UNQUOTE(JSON_EXTRACT(raw_data,'$.gtin')),JSON_UNQUOTE(JSON_EXTRACT(raw_data,'$.ean')),JSON_UNQUOTE(JSON_EXTRACT(raw_data,'$.barcode')),JSON_UNQUOTE(JSON_EXTRACT(raw_data,'$.eancode')))"
                + " raw_gtin FROM external_product_mappings WHERE product_id IS NOT NULL AND"
                + " JSON_VALID(raw_data)");
    var verifiedMetadata = new ArrayList<Map<String, Object>>();
    for (var mapping : metadata) {
      String gtin = ProductIdentity.verifiedGtin(Db.str(mapping, "rawGtin"));
      if (gtin == null) continue;
      mapping.put("gtin", gtin);
      verifiedMetadata.add(mapping);
      verifiedIds.computeIfAbsent(Db.id(mapping, "productId"), k -> new HashSet<>()).add(gtin);
    }
    var possibleGroups = grouped.entrySet().stream().filter(e -> e.getValue().size() > 1).toList();
    var attributeGroups =
        possibleGroups.stream()
            .filter(
                e ->
                    e.getValue().stream()
                            .flatMap(
                                p -> verifiedIds.getOrDefault(Db.id(p, "id"), Set.of()).stream())
                            .distinct()
                            .count()
                        <= 1)
            .toList();
    var parent = new HashMap<Long, Long>();
    rows.forEach(p -> parent.put(Db.id(p, "id"), Db.id(p, "id")));
    var barcodeGroups = new LinkedHashMap<String, List<Map<String, Object>>>();
    for (var p : rows) {
      var codes = verifiedIds.getOrDefault(Db.id(p, "id"), Set.of());
      if (codes.size() == 1)
        barcodeGroups.computeIfAbsent(codes.iterator().next(), k -> new ArrayList<>()).add(p);
    }
    for (var g : barcodeGroups.values())
      if (g.size() > 1 && g.stream().allMatch(p -> ProductIdentity.gtinCompatible(g.getFirst(), p)))
        for (var p : g) unite(parent, Db.id(g.getFirst(), "id"), Db.id(p, "id"));
    for (var g : attributeGroups)
      for (var p : g.getValue())
        unite(parent, Db.id(g.getValue().getFirst(), "id"), Db.id(p, "id"));
    var components = new LinkedHashMap<Long, List<Map<String, Object>>>();
    for (var p : rows)
      components.computeIfAbsent(root(parent, Db.id(p, "id")), k -> new ArrayList<>()).add(p);
    var groups = new ArrayList<Map.Entry<String, List<Map<String, Object>>>>();
    for (var component : components.values())
      if (component.size() > 1) {
        String k = ProductIdentity.key(component.getFirst());
        boolean same =
            k != null && component.stream().allMatch(p -> k.equals(ProductIdentity.key(p)));
        groups.add(
            Map.entry(
                same
                    ? k
                    : com.baskettwin.ingestion.live.LiveCatalog.hash(
                        "GTIN:"
                            + component.stream()
                                .flatMap(
                                    p ->
                                        verifiedIds.getOrDefault(Db.id(p, "id"), Set.of()).stream())
                                .distinct()
                                .sorted()
                                .toList()),
                component));
      }
    int merged = 0;
    if (apply) {
      tx.executeWithoutResult(
          status -> {
            db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
            db.jdbc.batchUpdate(
                "UPDATE external_product_mappings SET verified_gtin=? WHERE id=?",
                verifiedMetadata.stream()
                    .map(m -> new Object[] {m.get("gtin"), m.get("id")})
                    .toList());
            db.jdbc.batchUpdate(
                "INSERT IGNORE INTO product_identifiers(product_id,value,kind,verified,source_id)"
                    + " VALUES(?,?,'GTIN',TRUE,?)",
                verifiedMetadata.stream()
                    .map(m -> new Object[] {m.get("productId"), m.get("gtin"), m.get("sourceId")})
                    .toList());
            rows.stream()
                .map(p -> Db.str(p, "categoryId"))
                .distinct()
                .forEach(
                    category ->
                        db.update(
                            "INSERT IGNORE INTO product_categories(id,name) VALUES(?,?)",
                            category,
                            category));
            var updates =
                rows.stream()
                    .map(
                        p ->
                            new Object[] {
                              p.get("categoryId"),
                              ProductNormalizer.normalize(Db.str(p, "name")),
                              ProductIdentity.variant(Db.str(p, "name")),
                              p.get("id")
                            })
                    .toList();
            db.jdbc.batchUpdate(
                "UPDATE products SET category_id=?,normalized_name=?,variant=? WHERE id=? AND"
                    + " merged_into_product_id IS NULL",
                updates);
            db.update("UPDATE catalog_revision SET version=version+1 WHERE id=1");
          });
      var brands =
          rows.stream()
              .map(p -> Db.str(p, "brand"))
              .filter(ProductIdentity::knownBrand)
              .distinct()
              .toList();
      db.jdbc.batchUpdate(
          "INSERT IGNORE INTO brands(name) VALUES(?)",
          brands.stream().map(b -> new Object[] {b}).toList());
      var brandIds = new HashMap<String, Long>();
      db.rows("SELECT id,name FROM brands")
          .forEach(
              b -> brandIds.put(ProductNormalizer.normalize(Db.str(b, "name")), Db.id(b, "id")));
      db.jdbc.batchUpdate(
          "UPDATE products SET brand_id=?,identity_key=? WHERE id=? AND merged_into_product_id IS"
              + " NULL",
          rows.stream()
              .filter(p -> ProductIdentity.knownBrand(Db.str(p, "brand")))
              .map(
                  p ->
                      new Object[] {
                        brandIds.get(ProductNormalizer.normalize(Db.str(p, "brand"))),
                        ProductIdentity.key(p),
                        p.get("id")
                      })
              .toList());
      db.jdbc.batchUpdate(
          "INSERT IGNORE INTO canonical_identity_keys(identity_key,product_id) VALUES(?,?)",
          grouped.entrySet().stream()
              .map(e -> new Object[] {e.getKey(), e.getValue().getFirst().get("id")})
              .toList());
      for (var group : groups) {
        Set<Long> proof = validateComponent(group.getValue());
        long canonical = Db.id(group.getValue().getFirst(), "id");
        for (var duplicate : group.getValue().subList(1, group.getValue().size())) {
          if (merged >= limit) break;
          boolean changed =
              Boolean.TRUE.equals(
                  tx.execute(
                      status -> merge(Db.id(duplicate, "id"), canonical, group.getKey(), proof)));
          if (changed) merged++;
        }
        if (merged >= limit) break;
      }
    }
    var result = new LinkedHashMap<String, Object>();
    result.put("dryRun", !apply);
    result.put("candidateGroups", groups.size());
    result.put("candidateDuplicates", groups.stream().mapToInt(e -> e.getValue().size() - 1).sum());
    result.put("mergedThisRun", merged);
    result.put("deferredMissingIdentity", deferred);
    result.put("deferredConflictingIdentifiers", possibleGroups.size() - attributeGroups.size());
    result.put(
        "groups",
        groups.stream()
            .limit(100)
            .map(
                e ->
                    Map.of(
                        "canonicalId",
                        e.getValue().getFirst().get("id"),
                        "productIds",
                        e.getValue().stream().map(p -> p.get("id")).toList(),
                        "name",
                        e.getValue().getFirst().get("name"),
                        "method",
                        e.getKey().equals(ProductIdentity.key(e.getValue().getFirst()))
                            ? "EXACT_ATTRIBUTES"
                            : "VERIFIED_GTIN"))
            .toList());
    result.put("metrics", metrics());
    return result;
  }

  private static long root(Map<Long, Long> parents, long id) {
    long next = parents.get(id);
    while (next != parents.get(next)) next = parents.get(next);
    return next;
  }

  private static void unite(Map<Long, Long> parents, long a, long b) {
    long x = root(parents, a), y = root(parents, b);
    parents.put(Math.max(x, y), Math.min(x, y));
  }

  /** Recheck the entire identity proof before any member changes; transitive aliases are valid. */
  private Set<Long> validateComponent(List<Map<String, Object>> planned) {
    var ids = planned.stream().map(p -> Db.id(p, "id")).toList();
    String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
    var current =
        db.rows(
            "SELECT p.*,b.name brand FROM products p JOIN brands b ON b.id=p.brand_id WHERE p.id IN"
                + " ("
                + placeholders
                + ") FOR UPDATE",
            ids.toArray());
    Db.conflict(
        current.size() == ids.size()
            && current.stream()
                .allMatch(p -> p.get("mergedIntoProductId") == null && !Db.bool(p, "synthetic")));
    var codes = new HashMap<Long, Set<String>>();
    db.rows(
            "SELECT product_id,value FROM (SELECT product_id,value FROM product_identifiers WHERE"
                + " verified=TRUE UNION SELECT product_id,verified_gtin value FROM"
                + " external_product_mappings WHERE verified_gtin IS NOT NULL) verified_codes WHERE"
                + " product_id IN ("
                + placeholders
                + ")",
            ids.toArray())
        .forEach(
            i ->
                codes
                    .computeIfAbsent(Db.id(i, "productId"), k -> new HashSet<>())
                    .add(Db.str(i, "value")));
    // Conflicting verified codes cannot be bridged through an unbarcoded duplicate.
    Db.conflict(codes.values().stream().flatMap(Set::stream).distinct().count() <= 1);
    var parents = new HashMap<Long, Long>();
    ids.forEach(id -> parents.put(id, id));
    for (int i = 0; i < current.size(); i++) {
      var a = current.get(i);
      String key = ProductIdentity.key(a);
      for (int j = i + 1; j < current.size(); j++) {
        var b = current.get(j);
        boolean exact = key != null && key.equals(ProductIdentity.key(b));
        boolean barcode =
            !Collections.disjoint(
                    codes.getOrDefault(Db.id(a, "id"), Set.of()),
                    codes.getOrDefault(Db.id(b, "id"), Set.of()))
                && ProductIdentity.gtinCompatible(a, b);
        if (exact || barcode) unite(parents, Db.id(a, "id"), Db.id(b, "id"));
      }
    }
    if (ids.stream().map(id -> root(parents, id)).distinct().count() != 1)
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.CONFLICT,
          "Canonical identity proof changed for products " + ids);
    return Set.copyOf(ids);
  }

  private boolean merge(long duplicate, long canonical, String key, Set<Long> proof) {

    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
    var old =
        db.one(
            "SELECT p.*,b.name brand FROM products p JOIN brands b ON b.id=p.brand_id WHERE p.id=?"
                + " FOR UPDATE",
            duplicate);
    if (old.get("mergedIntoProductId") != null) return false;
    var target =
        db.one(
            "SELECT p.*,b.name brand FROM products p JOIN brands b ON b.id=p.brand_id WHERE p.id=?"
                + " FOR UPDATE",
            canonical);
    Db.conflict(
        proof.contains(duplicate)
            && proof.contains(canonical)
            && target.get("mergedIntoProductId") == null);
    var owners =
        db.rows(
            "SELECT DISTINCT user_id FROM (SELECT user_id FROM twin_preferences WHERE product_id IN"
                + " (?,?) UNION SELECT user_id FROM purchase_events WHERE product_id IN (?,?) UNION"
                + " SELECT l.user_id FROM shopping_list_items i JOIN shopping_lists l ON"
                + " l.id=i.list_id WHERE i.product_id IN (?,?) UNION SELECT user_id FROM"
                + " user_product_feedback WHERE product_id IN (?,?) UNION SELECT user_id FROM"
                + " twin_association_overrides WHERE product_id IN (?,?)) affected",
            duplicate,
            canonical,
            duplicate,
            canonical,
            duplicate,
            canonical,
            duplicate,
            canonical,
            duplicate,
            canonical);
    var audit = new LinkedHashMap<String, Object>();
    audit.put("duplicate", old);
    audit.put("canonical", target);
    audit.put("identityProofProductIds", proof.stream().sorted().toList());
    for (String table :
        List.of(
            "product_aliases",
            "twin_preferences",
            "user_product_feedback",
            "user_intent_aliases",
            "twin_association_overrides",
            "shopping_item_candidates",
            "shop_quote_checks",
            "shop_quote_snapshots"))
      audit.put(
          table,
          db.one(
              "SELECT COUNT(*) reference_count FROM " + table + " WHERE product_id IN (?,?)",
              duplicate,
              canonical));
    try {
      db.update(
          "INSERT INTO"
              + " catalog_merge_audit(duplicate_id,canonical_id,identity_key,reference_snapshot)"
              + " VALUES(?,?,?,?)",
          duplicate,
          canonical,
          key,
          json.writeValueAsString(audit));
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e);
    }
    db.update(
        "INSERT IGNORE INTO product_aliases(product_id,alias,language) SELECT ?,alias,language FROM"
            + " product_aliases WHERE product_id=?",
        canonical,
        duplicate);
    db.update("DELETE FROM product_aliases WHERE product_id=?", duplicate);
    for (var pref : db.rows("SELECT * FROM twin_preferences WHERE product_id=?", duplicate)) {
      var other =
          db.rows(
              "SELECT id FROM twin_preferences WHERE user_id=? AND category_id=? AND product_id=?"
                  + " AND source=?",
              pref.get("userId"),
              pref.get("categoryId"),
              canonical,
              pref.get("source"));
      if (other.isEmpty())
        db.update("UPDATE twin_preferences SET product_id=? WHERE id=?", canonical, pref.get("id"));
      else {
        long keep = Db.id(other.getFirst(), "id");
        db.update(
            "INSERT IGNORE INTO preference_evidence(preference_id,purchase_event_id) SELECT"
                + " ?,purchase_event_id FROM preference_evidence WHERE preference_id=?",
            keep,
            pref.get("id"));
        db.update(
            "UPDATE twin_preferences SET"
                + " score=GREATEST(score,?),confidence=GREATEST(confidence,?),last_observed_at=GREATEST(COALESCE(last_observed_at,'1970-01-02'),COALESCE(?,'1970-01-02')),observation_count=(SELECT"
                + " COUNT(*) FROM preference_evidence WHERE preference_id=?) WHERE id=?",
            pref.get("score"),
            pref.get("confidence"),
            pref.get("lastObservedAt"),
            keep,
            keep);
        db.update("DELETE FROM twin_preferences WHERE id=?", pref.get("id"));
      }
    }
    union(
        "shopping_item_candidates",
        "item_id,product_id,score",
        "item_id,?,score",
        "score=GREATEST(shopping_item_candidates.score,VALUES(score))",
        duplicate,
        canonical);
    union(
        "user_product_feedback",
        "user_id,product_id,feedback",
        "user_id,?,feedback",
        "feedback=IF(user_product_feedback.feedback='REJECTED' OR"
            + " VALUES(feedback)='REJECTED','REJECTED',user_product_feedback.feedback)",
        duplicate,
        canonical);
    union(
        "user_intent_aliases",
        "user_id,intent,product_id,observations",
        "user_id,intent,?,observations",
        "observations=GREATEST(user_intent_aliases.observations,VALUES(observations))",
        duplicate,
        canonical);
    union(
        "twin_association_overrides",
        "user_id,intent,product_id,blocked",
        "user_id,intent,?,blocked",
        "blocked=twin_association_overrides.blocked OR VALUES(blocked)",
        duplicate,
        canonical);
    union(
        "shop_quote_checks",
        "product_id,shops_hash,checked_at",
        "?,shops_hash,checked_at",
        "checked_at=GREATEST(shop_quote_checks.checked_at,VALUES(checked_at))",
        duplicate,
        canonical);
    union(
        "shop_quote_snapshots",
        "source_id,product_id,store_id,snapshot_started",
        "source_id,?,store_id,snapshot_started",
        "snapshot_started=GREATEST(shop_quote_snapshots.snapshot_started,VALUES(snapshot_started))",
        duplicate,
        canonical);
    db.update("DELETE FROM substitution_semantic_cache");
    // Dynamic enumeration is restricted to this database's declared FK metadata, never request
    // input.
    var handled =
        Set.of(
            "products",
            "product_aliases",
            "twin_preferences",
            "user_product_feedback",
            "user_intent_aliases",
            "twin_association_overrides",
            "shopping_item_candidates",
            "shop_quote_checks",
            "shop_quote_snapshots",
            "catalog_merge_audit",
            "substitution_semantic_cache",
            "comparison_choices");
    for (var fk :
        db.rows(
            "SELECT TABLE_NAME table_name,COLUMN_NAME column_name FROM"
                + " information_schema.KEY_COLUMN_USAGE WHERE TABLE_SCHEMA=DATABASE() AND"
                + " REFERENCED_TABLE_NAME='products'")) {
      String table = Db.str(fk, "tableName"), column = Db.str(fk, "columnName");
      if (handled.contains(table)) continue;
      if (!table.matches("[a-z_]+") || !column.matches("[a-z_]+"))
        throw new IllegalStateException("Unexpected FK identifier");
      db.update(
          "UPDATE `" + table + "` SET `" + column + "`=? WHERE `" + column + "`=?",
          canonical,
          duplicate);
    }
    union(
        "comparison_choices",
        "comparison_id,store_id,item_id,product_id,action",
        "comparison_id,store_id,item_id,?,action",
        "action=IF(comparison_choices.action='REJECT' OR"
            + " VALUES(action)='REJECT','REJECT','ACCEPT')",
        duplicate,
        canonical);
    db.update(
        "UPDATE products SET"
            + " catalog_active=FALSE,price_eligible=FALSE,merged_into_product_id=?,identity_version=identity_version+1,updated_at=CURRENT_TIMESTAMP(6)"
            + " WHERE id=?",
        canonical,
        duplicate);
    db.update(
        "UPDATE products SET catalog_active=catalog_active OR ?,price_eligible=price_eligible OR"
            + " ?,package_deposit=COALESCE(package_deposit,?),identity_version=identity_version+1"
            + " WHERE id=?",
        Db.bool(old, "catalogActive"),
        Db.bool(old, "priceEligible"),
        old.get("packageDeposit"),
        canonical);
    db.update("UPDATE catalog_revision SET version=version+1 WHERE id=1");
    for (var owner : owners) {
      db.update("UPDATE digital_twins SET version=version+1 WHERE user_id=?", owner.get("userId"));
      db.update("DELETE FROM twin_semantic_profiles WHERE user_id=?", owner.get("userId"));
      db.update(
          "INSERT INTO twin_learning_jobs(user_id,target_version,status) SELECT"
              + " user_id,version,'PENDING' FROM digital_twins WHERE user_id=? ON DUPLICATE KEY"
              + " UPDATE target_version=VALUES(target_version),status='PENDING',attempts=0",
          owner.get("userId"));
    }
    return true;
  }

  private void union(
      String table, String columns, String select, String update, long duplicate, long canonical) {
    db.update(
        "INSERT INTO "
            + table
            + "("
            + columns
            + ") SELECT "
            + select
            + " FROM "
            + table
            + " incoming WHERE incoming.product_id=? ON DUPLICATE KEY UPDATE "
            + update,
        canonical,
        duplicate);
    db.update("DELETE FROM " + table + " WHERE product_id=?", duplicate);
  }

  public Map<String, Object> metrics() {
    var result =
        db.one(
            "SELECT (SELECT COUNT(*) FROM products WHERE merged_into_product_id IS NULL AND"
                + " synthetic=FALSE) canonicalProducts,(SELECT COUNT(*) FROM current_offers c JOIN"
                + " price_observations o ON o.id=c.observation_id WHERE o.synthetic=FALSE AND"
                + " o.price_scope='PHYSICAL_STORE') storeOffers,(SELECT COUNT(*) FROM"
                + " retail_listings) scopedRetailerOffers,(SELECT COUNT(*) FROM"
                + " catalog_merge_audit) mergedDuplicates,(SELECT COUNT(*) FROM (SELECT p.id FROM"
                + " products p JOIN external_product_mappings m ON m.product_id=p.id WHERE"
                + " p.merged_into_product_id IS NULL AND p.synthetic=FALSE GROUP BY p.id HAVING"
                + " COUNT(DISTINCT m.source_id)>1) x) multiSourceProducts,(SELECT COUNT(*) FROM"
                + " (SELECT o.product_id FROM current_offers c JOIN price_observations o ON"
                + " o.id=c.observation_id JOIN stores s ON s.id=o.store_id WHERE o.synthetic=FALSE"
                + " GROUP BY o.product_id HAVING COUNT(DISTINCT s.chain_id)>1) x)"
                + " multiRetailerPhysicalProducts");
    result.putAll(
        db.one(
            "SELECT COUNT(*) multiRetailerProducts FROM (SELECT a.product_id FROM (SELECT"
                + " o.product_id,LOWER(r.name) retailer FROM current_offers c JOIN"
                + " price_observations o ON o.id=c.observation_id JOIN stores s ON s.id=o.store_id"
                + " JOIN retail_chains r ON r.id=s.chain_id WHERE o.synthetic=FALSE UNION SELECT"
                + " product_id,LOWER(CASE WHEN source_id='coop-online' THEN 'Coop' ELSE source_id"
                + " END) retailer FROM retail_listings WHERE source_id IN"
                + " ('auchan','coop-online','groby','lidl','penny','spar') UNION SELECT"
                + " product_id,LOWER(SUBSTRING_INDEX(SUBSTRING(conditions,19),';',1)) retailer FROM"
                + " retail_listings WHERE source_id='gvh' AND conditions LIKE 'Chain minimum for %;"
                + " exact shop quote required.%' UNION SELECT p.product_id,LOWER(r.name) retailer"
                + " FROM store_product_presence p JOIN retail_chains r ON r.id=p.chain_id) a JOIN"
                + " products p ON p.id=a.product_id WHERE p.synthetic=FALSE AND"
                + " p.merged_into_product_id IS NULL GROUP BY a.product_id HAVING COUNT(DISTINCT"
                + " a.retailer)>1) shared"));
    return result;
  }
}
