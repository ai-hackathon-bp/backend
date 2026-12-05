package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;

import com.baskettwin.common.Db;
import com.baskettwin.digitaltwin.TwinService;
import com.baskettwin.ingestion.PriceImportService;
import com.baskettwin.product.*;
import com.baskettwin.shopping.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
    properties = {
      "app.demo=false",
      "app.ai-provider=mock",
      "app.sync-enabled=false",
      "app.live.catalog=false",
      "app.upload-directory=/tmp/unified-test-uploads"
    })
@Testcontainers
class UnifiedCatalogIntegrationTest {
  @Container static MariaDBContainer<?> maria = new MariaDBContainer<>("mariadb:11.4");

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", maria::getJdbcUrl);
    r.add("spring.datasource.username", maria::getUsername);
    r.add("spring.datasource.password", maria::getPassword);
  }

  @org.springframework.test.context.bean.override.mockito.MockitoSpyBean Db db;
  @Autowired ComparisonService compare;
  @Autowired PriceImportService imports;
  @Autowired CanonicalCatalog canonical;
  @Autowired CatalogMaintenance maintenance;
  @Autowired ShoppingService shopping;
  @Autowired TwinService twin;
  @Autowired ObjectMapper json;
  static AtomicInteger serial = new AtomicInteger();

  long user() {
    long id =
        db.insert(
            "INSERT INTO users(email,password_hash,display_name) VALUES(?,'test','Fixture')",
            UUID.randomUUID() + "@example.invalid");
    db.update("INSERT INTO user_settings(user_id) VALUES(?)", id);
    db.update("INSERT INTO digital_twins(user_id) VALUES(?)", id);
    return id;
  }

  long product(
      String name, String brand, String category, String amount, String unit, boolean synthetic) {
    db.update("INSERT IGNORE INTO brands(name) VALUES(?)", brand);
    db.update("INSERT IGNORE INTO product_categories(id,name) VALUES(?,?)", category, category);
    return db.insert(
        "INSERT INTO products(brand_id,category_id,name,package_amount,package_unit,synthetic)"
            + " VALUES((SELECT id FROM brands WHERE name=?),?,?,?,?,?)",
        brand,
        category,
        name,
        new BigDecimal(amount),
        unit,
        synthetic);
  }

  void offer(long p, long s, String amount, Instant time) {
    var row = new HashMap<String, String>();
    row.put("externalId", UUID.randomUUID().toString());
    row.put("productId", "" + p);
    row.put("storeId", "" + s);
    row.put("amount", amount);
    row.put("deposit", "0");
    row.put("currency", "HUF");
    row.put("scope", "PHYSICAL_STORE");
    row.put("sourceUrl", "fixture://unified/price");
    row.put("quality", "VERIFIED");
    row.put("synthetic", "true");
    row.put("observedAt", time.toString());
    row.put("validFrom", time.minusSeconds(86400).toString());
    row.put("validUntil", Instant.now().plusSeconds(86400).toString());
    assertTrue(imports.importRows("json", List.of(row)).errors().isEmpty());
  }

  record Fixture(
      long user,
      long list,
      long milkItem,
      long frankItem,
      long mizo,
      long pilos,
      long milfina,
      long saga,
      long frank,
      List<Long> shops,
      double lat) {}

  Fixture fixture() {
    long user = user();
    double lat = 46 + serial.incrementAndGet() * .1;
    var shops = new ArrayList<Long>();
    for (String name : List.of("A", "B", "C", "D", "E"))
      shops.add(
          db.insert(
              "INSERT INTO stores(name,address,latitude,longitude,synthetic) VALUES(?,'Synthetic"
                  + " fixture',?,19,TRUE)",
              name,
              lat));
    long mizo = product("Mizo UHT tej 2.8% 1L", "Mizo", "milk", "1", "L", true),
        pilos = product("Pilos UHT tej 2.8% 1L", "Pilos", "milk", "1", "L", true),
        milfina = product("Milfina UHT tej 2.8% 1L", "Milfina", "milk", "1", "L", true),
        saga = product("Sága Füstli virsli 350g", "Sága", "frankfurter", "350", "G", true),
        frank = product("Compatible virsli 350g", "Fixture brand", "frankfurter", "350", "G", true);
    long list =
        db.insert(
            "INSERT INTO shopping_lists(user_id,title,status) VALUES(?,'virsli + tej','RESOLVED')",
            user);
    long milkItem =
        db.insert(
            "INSERT INTO"
                + " shopping_list_items(list_id,raw_text,intent,category_id,quantity,unit,confirmed,product_id,substitution_allowed)"
                + " VALUES(?,'tej','tej','milk',1,'PIECE',TRUE,?,TRUE)",
            list,
            mizo);
    long frankItem =
        db.insert(
            "INSERT INTO"
                + " shopping_list_items(list_id,raw_text,intent,category_id,quantity,unit,confirmed,product_id,substitution_allowed)"
                + " VALUES(?,'virsli','virsli','frankfurter',1,'PIECE',TRUE,?,TRUE)",
            list,
            saga);
    Instant now = Instant.now();
    offer(mizo, shops.get(0), "449", now);
    offer(saga, shops.get(0), "749", now);
    offer(pilos, shops.get(1), "349", now);
    offer(saga, shops.get(1), "699", now);
    offer(milfina, shops.get(2), "329", now);
    offer(frank, shops.get(2), "619", now);
    offer(mizo, shops.get(3), "449", now);
    offer(frank, shops.get(3), "649", now.minus(Duration.ofDays(3)));
    offer(pilos, shops.get(4), "299", now);
    return new Fixture(
        user, list, milkItem, frankItem, mizo, pilos, milfina, saga, frank, shops, lat);
  }

  @SuppressWarnings("unchecked")
  List<Map<String, Object>> baskets(Map<String, Object> c) {
    return (List<Map<String, Object>>) c.get("baskets");
  }

  @SuppressWarnings("unchecked")
  Map<String, Object> basket(Map<String, Object> c, long store) {
    return baskets(c).stream()
        .filter(b -> Db.id((Map<String, Object>) b.get("store"), "id") == store)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void requestedFiveStoreFixtureAndStoreScopedChoice() {
    var f = fixture();
    long observations = Db.id(db.one("SELECT COUNT(*) n FROM price_observations"), "n");
    var c = compare.create(f.user(), f.list(), f.lat(), 19, .5);
    assertEquals(5, baskets(c).size());
    String[] totals = {"1198.00", "1048.00", "948.00", "1098.00"};
    for (int i = 0; i < 4; i++)
      assertEquals(new BigDecimal(totals[i]), basket(c, f.shops().get(i)).get("total"));
    assertEquals(2, Db.id(basket(c, f.shops().get(0)), "exactMatches"));
    assertEquals(1, Db.id(basket(c, f.shops().get(1)), "substituteMatches"));
    assertEquals(2, Db.id(basket(c, f.shops().get(2)), "substituteMatches"));
    assertEquals("ESTIMATED_COMPLETE", basket(c, f.shops().get(3)).get("coverage"));
    assertNull(basket(c, f.shops().get(4)).get("total"));
    assertEquals(new BigDecimal("299.00"), basket(c, f.shops().get(4)).get("knownSubtotal"));
    assertEquals(f.shops().get(2), c.get("bestVerifiedPriceStoreId"));
    var ranked = new ArrayList<>(baskets(c));
    new BasketRanking().rank(ranked, "match");
    assertEquals(f.shops().getFirst(), ((Map<?, ?>) ranked.getFirst().get("store")).get("id"));
    new BasketRanking().rank(ranked, "price");
    assertEquals(f.shops().get(2), ((Map<?, ?>) ranked.getFirst().get("store")).get("id"));
    assertEquals(observations, Db.id(db.one("SELECT COUNT(*) n FROM price_observations"), "n"));
    long id = Db.id(c, "id");
    var rejected =
        compare.choose(f.user(), id, f.shops().get(2), f.frankItem(), f.frank(), "REJECT");
    assertNull(basket(rejected, f.shops().get(2)).get("total"));
    assertEquals(new BigDecimal("1198.00"), basket(rejected, f.shops().get(0)).get("total"));
    assertEquals(
        f.saga(),
        Db.id(
            db.one("SELECT product_id FROM shopping_list_items WHERE id=?", f.frankItem()),
            "productId"));
    assertThrows(
        org.springframework.web.server.ResponseStatusException.class,
        () -> compare.choose(user(), id, f.shops().getFirst(), f.milkItem(), f.mizo(), "ACCEPT"));
  }

  @Test
  void missingListingAndOutOfStockCannotBecomeEstimatedAvailability() {
    var f = fixture();
    db.update(
        "DELETE FROM store_product_presence WHERE store_id=? AND product_id=?",
        f.shops().get(3),
        f.frank());
    var c = compare.create(f.user(), f.list(), f.lat(), 19, .5);
    assertNull(basket(c, f.shops().get(3)).get("total"));
    db.update(
        "UPDATE store_product_presence SET"
            + " availability='OUT_OF_STOCK',reliable=TRUE,observed_at=CURRENT_TIMESTAMP(6) WHERE"
            + " store_id=? AND product_id=?",
        f.shops().getFirst(),
        f.mizo());
    var updated = compare.get(f.user(), Db.id(c, "id"));
    assertNull(basket(updated, f.shops().getFirst()).get("total"));
  }

  @Test
  void canonicalResolverReusesIdentityButSeparatesChangedSourceSku() throws Exception {
    String name = "Mizo identity " + UUID.randomUUID() + " tej 1L";
    var raw = json.readTree("{\"brandName\":\"Mizo\"}");
    long a =
        canonical.resolve(
            "groby",
            "identity-" + UUID.randomUUID(),
            name,
            BigDecimal.ONE,
            "L",
            1,
            true,
            false,
            "",
            raw);
    String sourceId = "identity-" + UUID.randomUUID();
    long b =
        canonical.resolve(
            "coop-online",
            sourceId,
            name.replace("1L", "1000 ml"),
            new BigDecimal("1000"),
            "ML",
            1,
            true,
            false,
            "",
            raw);
    assertEquals(a, b);
    long changed =
        canonical.resolve(
            "coop-online",
            sourceId,
            name.replace("1L", "2L"),
            new BigDecimal("2"),
            "L",
            1,
            true,
            false,
            "",
            raw);
    assertNotEquals(a, changed);
    assertEquals(
        new BigDecimal("1.000"),
        db.one("SELECT package_amount FROM products WHERE id=?", a).get("packageAmount"));
    assertEquals(
        2,
        Db.id(
            db.one(
                "SELECT COUNT(DISTINCT product_id) n FROM external_product_mappings WHERE"
                    + " product_id IN (?,?)",
                a,
                changed),
            "n"));
  }

  @Test
  void dryRunDoesNotMutateAndMergeRetainsPricesReceiptsAndRejections() {
    long u = user();
    String name = "Mizo merge " + UUID.randomUUID() + " tej 1L";
    long a = product(name, "Mizo", "milk", "1", "L", false),
        b = product(name.replace("1L", "1000 ml"), "Mizo", "milk", "1000", "ML", false);
    long shop =
        db.insert(
            "INSERT INTO stores(name,address,latitude,longitude) VALUES('Merge"
                + " fixture','Fixture',45,18)");
    offer(b, shop, "449", Instant.now());
    long receipt =
        db.insert(
            "INSERT INTO"
                + " receipts(user_id,store_name,purchased_at,total,file_hash,provider,confidence)"
                + " VALUES(?,'Fixture',CURRENT_TIMESTAMP(6),449,?,'Fixture',1)",
            u,
            UUID.randomUUID().toString());
    long line =
        db.insert(
            "INSERT INTO"
                + " receipt_items(receipt_id,raw_description,normalized_description,product_id,quantity,line_total,confidence)"
                + " VALUES(?,'Milk','milk',?,1,449,1)",
            receipt,
            b);
    db.update(
        "INSERT INTO user_product_feedback(user_id,product_id,feedback) VALUES(?,?,'REJECTED')",
        u,
        b);
    db.update(
        "INSERT INTO"
            + " twin_preferences(user_id,category_id,product_id,source,score,confidence,observation_count)"
            + " VALUES(?,'milk',?,'EXPLICIT',10,1,0)",
        u,
        b);
    db.update("UPDATE products SET catalog_active=FALSE WHERE id=?", a);
    long before = Db.id(db.one("SELECT COUNT(*) n FROM catalog_merge_audit"), "n");
    var dry = maintenance.run(false, 1000);
    assertTrue(Db.id(dry, "candidateDuplicates") >= 1);
    assertEquals(before, Db.id(db.one("SELECT COUNT(*) n FROM catalog_merge_audit"), "n"));
    assertEquals(
        b, Db.id(db.one("SELECT product_id FROM receipt_items WHERE id=?", line), "productId"));
    maintenance.run(true, 1000);
    assertEquals(
        a,
        Db.id(
            db.one("SELECT merged_into_product_id FROM products WHERE id=?", b),
            "mergedIntoProductId"));
    assertEquals(
        a, Db.id(db.one("SELECT product_id FROM receipt_items WHERE id=?", line), "productId"));
    assertEquals(
        new BigDecimal("449.00"),
        db.one("SELECT amount FROM price_observations WHERE store_id=?", shop).get("amount"));
    assertEquals(
        a,
        Db.id(
            db.one("SELECT product_id FROM user_product_feedback WHERE user_id=?", u),
            "productId"));
    assertEquals(
        "EXPLICIT", db.one("SELECT source FROM twin_preferences WHERE user_id=?", u).get("source"));
    assertTrue(
        Db.bool(db.one("SELECT catalog_active FROM products WHERE id=?", a), "catalogActive"));
    assertFalse(
        Db.bool(db.one("SELECT catalog_active FROM products WHERE id=?", b), "catalogActive"));
    assertEquals(0, Db.id(maintenance.run(true, 1000), "mergedThisRun"));
    offer(b, shop, "499", Instant.now());
    assertEquals(
        0, Db.id(db.one("SELECT COUNT(*) n FROM price_observations WHERE product_id=?", b), "n"));
  }

  @Autowired SessionController sessions;
  @Autowired com.baskettwin.receipt.ReceiptService receipts;

  @Test
  void purchasedStoreSubstituteDoesNotReplaceUsualProductAndIsReusableEvidence() {
    var f = fixture();
    var c = compare.create(f.user(), f.list(), f.lat(), 19, .5);
    db.update(
        "INSERT INTO"
            + " twin_preferences(user_id,category_id,product_id,source,score,confidence,observation_count)"
            + " VALUES(?,'milk',?,'EXPLICIT',100,1,0)",
        f.user(),
        f.mizo());
    org.springframework.security.core.context.SecurityContextHolder.getContext()
        .setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                Long.toString(f.user()),
                "unused",
                List.of(
                    new org.springframework.security.core.authority.SimpleGrantedAuthority(
                        "ROLE_USER"))));
    try {
      var session = sessions.start(new SessionController.Start(f.list(), f.shops().get(1)));
      long sid = Db.id(session, "id");
      var selected =
          db.one(
              "SELECT * FROM shopping_session_items WHERE session_id=? AND list_item_id=?",
              sid,
              f.milkItem());
      assertEquals(f.pilos(), Db.id(selected, "productId"));
      assertEquals(f.mizo(), Db.id(selected, "preferredProductId"));
      assertEquals("EQUIVALENT_PRODUCT", selected.get("recommendationType"));
      long receipt =
          db.insert(
              "INSERT INTO"
                  + " receipts(user_id,session_id,store_id,store_name,purchased_at,total,file_hash,provider,confidence)"
                  + " VALUES(?,?,?,'Fixture B',CURRENT_TIMESTAMP(6),349,?,'Fixture',1)",
              f.user(),
              sid,
              f.shops().get(1),
              UUID.randomUUID().toString());
      long line =
          db.insert(
              "INSERT INTO"
                  + " receipt_items(receipt_id,raw_description,normalized_description,product_id,quantity,unit_price,line_total,confidence)"
                  + " VALUES(?,'Pilos milk','milk',?,1,349,349,1)",
              receipt,
              f.pilos());
      receipts.reconcile(f.user(), receipt);
      assertEquals(
          "SUBSTITUTION",
          db.one("SELECT status FROM receipt_item_matches WHERE receipt_item_id=?", line)
              .get("status"));
      // Even reviewing this as exact to the recommended item must preserve its original context.
      db.update(
          "UPDATE receipt_item_matches SET status='EXACT_MATCH' WHERE receipt_item_id=?", line);
      receipts.confirm(f.user(), receipt);
      receipts.confirm(f.user(), receipt);
      var event = db.one("SELECT * FROM purchase_events WHERE receipt_item_id=?", line);
      assertTrue(Db.bool(event, "contextualSubstitution"));
      assertTrue(Db.bool(event, "substituteAccepted"));
      assertEquals(f.mizo(), Db.id(event, "preferredProductId"));
      assertEquals(f.pilos(), Db.id(event, "recommendedProductId"));
      assertEquals(
          0,
          Db.id(
              db.one(
                  "SELECT COUNT(*) n FROM twin_preferences WHERE user_id=? AND product_id=? AND"
                      + " source='INFERRED'",
                  f.user(),
                  f.pilos()),
              "n"));
      assertEquals(
          1,
          Db.id(
              db.one("SELECT COUNT(*) n FROM purchase_events WHERE receipt_item_id=?", line), "n"));
      var next = basket(compare.get(f.user(), Db.id(c, "id")), f.shops().get(1));
      var milk =
          ((List<Map<String, Object>>) next.get("lines"))
              .stream().filter(l -> Db.id(l, "itemId") == f.milkItem()).findFirst().orElseThrow();
      assertEquals(1, Db.id(milk, "acceptedAlternativeCount"));
    } finally {
      org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }
  }

  @Test
  void reusedUnbrandedAndWeighedSkuCannotReuseOldIdentity() throws Exception {
    String external = UUID.randomUUID().toString();
    var raw = json.readTree("{}");
    long apple =
        canonical.resolve(
            "groby", external, "alma " + external, BigDecimal.ONE, "KG", 1, true, true, "", raw);
    long banana =
        canonical.resolve(
            "groby", external, "banan " + external, BigDecimal.ONE, "KG", 1, true, true, "", raw);
    assertNotEquals(apple, banana);
    long packaged =
        canonical.resolve(
            "groby", external, "banan " + external, BigDecimal.ONE, "KG", 1, true, false, "", raw);
    assertNotEquals(banana, packaged);
  }

  @Test
  void conflictingVerifiedBarcodesAreDeferredAndUnknownPackageCanBeEnriched() throws Exception {
    String name = "Mizo barcode " + UUID.randomUUID() + " tej 1L";
    var first = json.readTree("{\"brandName\":\"Mizo\",\"gtin\":\"5901234123457\"}");
    var second = json.readTree("{\"brandName\":\"Mizo\",\"gtin\":\"4006381333931\"}");
    long a =
        canonical.resolve(
            "groby",
            UUID.randomUUID().toString(),
            name,
            BigDecimal.ONE,
            "L",
            1,
            true,
            false,
            "",
            first);
    long b =
        canonical.resolve(
            "coop-online",
            UUID.randomUUID().toString(),
            name,
            BigDecimal.ONE,
            "L",
            1,
            true,
            false,
            "",
            second);
    assertNotEquals(a, b);
    maintenance.run(true, 1000);
    assertNull(
        db.one("SELECT merged_into_product_id FROM products WHERE id=?", b)
            .get("mergedIntoProductId"));
    // The conflict is queued, not bound to an existing product's verified barcode.
    String ext = UUID.randomUUID().toString();
    String unknown = "Unbranded fixture " + ext;
    long c =
        canonical.resolve(
            "groby",
            ext,
            unknown,
            BigDecimal.ONE,
            "PIECE",
            1,
            false,
            false,
            "",
            json.readTree("{}"));
    assertEquals(
        c,
        canonical.resolve(
            "groby", ext, unknown, BigDecimal.ONE, "L", 1, true, false, "", json.readTree("{}")));
    assertTrue(Db.bool(db.one("SELECT package_known FROM products WHERE id=?", c), "packageKnown"));
  }

  @Test
  void databaseQueryCountDoesNotGrowWithStoreCount() {
    var f = fixture();
    var c = compare.create(f.user(), f.list(), f.lat(), 19, .5);
    org.mockito.Mockito.clearInvocations(db);
    compare.get(f.user(), Db.id(c, "id"));
    long five =
        org.mockito.Mockito.mockingDetails(db).getInvocations().stream()
            .filter(i -> i.getMethod().getName().equals("rows"))
            .count();
    for (int i = 0; i < 30; i++)
      db.update(
          "INSERT INTO stores(name,address,latitude,longitude,synthetic) VALUES('Empty"
              + " fixture','Fixture',?,19,TRUE)",
          f.lat());
    org.mockito.Mockito.clearInvocations(db);
    compare.get(f.user(), Db.id(c, "id"));
    long thirtyFive =
        org.mockito.Mockito.mockingDetails(db).getInvocations().stream()
            .filter(i -> i.getMethod().getName().equals("rows"))
            .count();
    assertEquals(five, thirtyFive, "Basket DB access must be batched independently of shop count");
    assertTrue(five < 30);
  }

  @Test
  void maintenanceBackfillsExplicitRetailerGtinAndMergesNameAliases() throws Exception {
    String marker = UUID.randomUUID().toString();
    long a = product("Mizo UHT tej 2.8% " + marker + " 1L", "Mizo", "milk", "1", "L", false);
    long b =
        product(
            "Mizo UHT tartos tej 2.8% " + marker + " 1000ml", "Mizo", "milk", "1000", "ML", false);
    // Explicit retailer barcode metadata, never a numeric retailer SKU used as a barcode.
    String code = "5990000000012";
    int sum = 0;
    String head = code.substring(0, 12);
    for (int j = 0; j < 12; j++) sum += (head.charAt(j) - '0') * (j % 2 == 0 ? 1 : 3);
    code = head + (10 - sum % 10) % 10;
    db.update(
        "INSERT INTO external_product_mappings(source_id,external_id,product_id,raw_data)"
            + " VALUES('auchan',?,?,?)",
        UUID.randomUUID().toString(),
        a,
        "{\"eancode\":\"" + code + "\"}");
    db.update(
        "INSERT INTO external_product_mappings(source_id,external_id,product_id,raw_data)"
            + " VALUES('off',?,?,?)",
        UUID.randomUUID().toString(),
        b,
        "{\"ean\":\"" + code + "\"}");
    var dry = maintenance.run(false, 1000);
    assertTrue(Db.id(dry, "candidateDuplicates") > 0);
    assertNull(
        db.one("SELECT merged_into_product_id FROM products WHERE id=?", b)
            .get("mergedIntoProductId"));
    maintenance.run(true, 1000);
    assertEquals(
        a,
        Db.id(
            db.one("SELECT merged_into_product_id FROM products WHERE id=?", b),
            "mergedIntoProductId"));
    assertEquals(
        1,
        Db.id(
            db.one(
                "SELECT COUNT(*) n FROM product_identifiers WHERE product_id=? AND verified=TRUE",
                a),
            "n"));
  }

  @Test
  void transitiveAttributeAndBarcodeProofSurvivesAnyMemberOrder() {
    for (boolean aliasFirst : List.of(false, true)) {
      String marker = UUID.randomUUID().toString();
      String base = "Mizo UHT tej 2.8% " + marker + " 1L";
      String alias = "Mizo UHT tartos tej 2.8% " + marker + " 1L";
      long first = product(aliasFirst ? alias : base, "Mizo", "milk", "1", "L", false);
      long second = product(aliasFirst ? base : alias, "Mizo", "milk", "1", "L", false);
      long bridge = product(base, "Mizo", "milk", "1", "L", false);
      long barcoded = aliasFirst ? first : second;
      String head = "599987" + String.format("%06d", serial.incrementAndGet());
      int sum = 0;
      for (int j = 0; j < 12; j++) sum += (head.charAt(j) - '0') * (j % 2 == 0 ? 1 : 3);
      String code = head + (10 - sum % 10) % 10;
      for (long id : List.of(barcoded, bridge))
        db.update(
            "INSERT INTO external_product_mappings(source_id,external_id,product_id,raw_data)"
                + " VALUES('auchan',?,?,?)",
            UUID.randomUUID().toString(),
            id,
            "{\"eancode\":\"" + code + "\"}");
      maintenance.run(true, 1000);
      assertEquals(first, canonical.canonical(second));
      assertEquals(first, canonical.canonical(bridge));
      assertEquals(
          2,
          Db.id(
              db.one("SELECT COUNT(*) n FROM catalog_merge_audit WHERE canonical_id=?", first),
              "n"));
    }
  }

  @Autowired com.baskettwin.digitaltwin.TwinController twinController;

  @Test
  void staleBrowserProductIdsAreRedirectedForListReceiptAndPreferenceWrites() {
    long u = user();
    String name = "Mizo stale " + UUID.randomUUID() + " tej 1L";
    long a = product(name, "Mizo", "milk", "1", "L", false);
    long b = product(name, "Mizo", "milk", "1", "L", false);
    maintenance.run(true, 1000);
    assertEquals(a, canonical.canonical(b));
    long list = db.insert("INSERT INTO shopping_lists(user_id,title) VALUES(?,'Stale fixture')", u);
    shopping.edit(
        u,
        list,
        new ShoppingService.ListEdit(
            0,
            "Stale fixture",
            List.of(
                new ShoppingService.ItemInput(
                    null, "tej", "milk", BigDecimal.ONE, "PIECE", null, null, "", true, b))));
    assertEquals(
        a,
        Db.id(
            db.one("SELECT product_id FROM shopping_list_items WHERE list_id=?", list),
            "productId"));
    long receipt =
        db.insert(
            "INSERT INTO"
                + " receipts(user_id,store_name,purchased_at,total,file_hash,provider,confidence)"
                + " VALUES(?,'Fixture',CURRENT_TIMESTAMP(6),449,?,'Fixture',1)",
            u,
            UUID.randomUUID().toString());
    receipts.edit(
        u,
        receipt,
        new com.baskettwin.receipt.ReceiptService.Edit(
            0,
            "Fixture",
            null,
            Instant.now(),
            new BigDecimal("449"),
            List.of(
                new com.baskettwin.receipt.ReceiptService.LineEdit(
                    "Milk",
                    b,
                    BigDecimal.ONE,
                    new BigDecimal("449"),
                    new BigDecimal("449"),
                    null,
                    null,
                    "UNPLANNED_PURCHASE"))));
    assertEquals(
        a,
        Db.id(
            db.one("SELECT product_id FROM receipt_items WHERE receipt_id=?", receipt),
            "productId"));
    org.springframework.security.core.context.SecurityContextHolder.getContext()
        .setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                Long.toString(u), "unused", List.of()));
    try {
      twinController.set(new com.baskettwin.digitaltwin.TwinController.Preference(b, "PREFER"));
      assertEquals(
          a,
          Db.id(db.one("SELECT product_id FROM twin_preferences WHERE user_id=?", u), "productId"));
    } finally {
      org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }
  }

  @Test
  void conflictingFlavorWithSharedBarcodeRequiresIdentityReview() throws Exception {
    var raw = json.readTree("{\"brandName\":\"Pepsi\",\"ean\":\"4006381333931\"}");
    long lime =
        canonical.resolve(
            "groby",
            UUID.randomUUID().toString(),
            "Pepsi Cola Lime 1L",
            BigDecimal.ONE,
            "L",
            1,
            true,
            false,
            "",
            raw);
    String plainSku = UUID.randomUUID().toString();
    long plain =
        canonical.resolve(
            "auchan", plainSku, "Pepsi Cola 1L", BigDecimal.ONE, "L", 1, true, false, "", raw);
    assertNotEquals(lime, plain);
    assertFalse(
        db.rows(
                "SELECT id FROM product_identity_review WHERE source_id='auchan' AND external_id=?",
                plainSku)
            .isEmpty());
  }

  @Test
  void activityRecoveryFollowsAuditedRedirectsWithoutReactivatingDuplicates() {
    String marker = UUID.randomUUID().toString();
    long a = product("Mizo recovery " + marker + " A tej", "Mizo", "milk", "1", "L", false);
    long b = product("Mizo recovery " + marker + " B tej", "Mizo", "milk", "1", "L", false);
    long c = product("Mizo recovery " + marker + " C tej", "Mizo", "milk", "1", "L", false);
    db.update("UPDATE products SET catalog_active=FALSE WHERE id IN (?,?,?)", a, b, c);
    db.update("UPDATE products SET merged_into_product_id=? WHERE id=?", a, b);
    db.update("UPDATE products SET merged_into_product_id=? WHERE id=?", c, a);
    db.update(
        "INSERT INTO catalog_merge_audit(duplicate_id,canonical_id,identity_key,reference_snapshot)"
            + " VALUES(?,?,?,?)",
        b,
        a,
        marker,
        "{\"duplicate\":{\"catalogActive\":true}}");
    db.update(
        "INSERT INTO product_identifiers(product_id,value,kind,verified)"
            + " VALUES(?,'00000020000004','GTIN',TRUE)",
        c);
    new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
            new org.springframework.core.io.ClassPathResource(
                "db/migration/V17__preserve_merged_catalog_activity.sql"))
        .execute(db.jdbc.getDataSource());
    assertTrue(
        Db.bool(db.one("SELECT catalog_active FROM products WHERE id=?", c), "catalogActive"));
    assertFalse(
        Db.bool(db.one("SELECT catalog_active FROM products WHERE id=?", a), "catalogActive"));
    assertFalse(
        Db.bool(db.one("SELECT catalog_active FROM products WHERE id=?", b), "catalogActive"));
    assertEquals(c, canonical.canonical(b));
    assertFalse(
        Db.bool(
            db.one("SELECT verified FROM product_identifiers WHERE value='00000020000004'"),
            "verified"));
  }

  @Autowired com.baskettwin.ingestion.live.LiveCatalog liveCatalog;
  @Autowired StoreBaskets storeBaskets;

  @Test
  void packagedGvhFoodSupportsPieceRequestsAndLegacyBasisIsRepaired() throws Exception {
    var raw =
        json.readTree(
            "{\"id\":\"pack-"
                + UUID.randomUUID()
                + "\",\"name\":\"S-Budget virsli 500"
                + " g\",\"unit\":\"kg\",\"unitTitle\":\"csomag\",\"bulk\":false,\"packaging\":\"0.5\"}");
    long id = liveCatalog.product(raw);
    assertFalse(
        Db.bool(db.one("SELECT variable_weight FROM products WHERE id=?", id), "variableWeight"));
    db.update("UPDATE products SET variable_weight=TRUE WHERE id=?", id);
    new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
            new org.springframework.core.io.ClassPathResource(
                "db/migration/V18__gvh_packaged_price_basis.sql"))
        .execute(db.jdbc.getDataSource());
    var pack = db.one("SELECT * FROM products WHERE id=?", id);
    assertFalse(Db.bool(pack, "variableWeight"));
    assertEquals(new BigDecimal("0.500"), Db.money(pack, "packageAmount"));
    assertEquals(
        BigDecimal.ONE,
        com.baskettwin.pricing.BasketCalculator.quantityMultiplier(
            BigDecimal.ONE,
            "PIECE",
            Db.money(pack, "packageAmount"),
            "KG",
            1,
            Db.bool(pack, "variableWeight")));
    assertEquals(
        new BigDecimal("2"),
        com.baskettwin.pricing.BasketCalculator.quantityMultiplier(
            new BigDecimal("0.75"),
            "KG",
            Db.money(pack, "packageAmount"),
            "KG",
            1,
            Db.bool(pack, "variableWeight")));
  }

  @Test
  void quoteCandidatesAlternateIntentionsWithinTheGlobalBudget() {
    var f = fixture();
    for (long id : List.of(f.mizo(), f.pilos(), f.milfina(), f.saga(), f.frank()))
      db.update(
          "INSERT INTO external_product_mappings(source_id,external_id,product_id,raw_data)"
              + " VALUES('gvh',?,?, '{}')",
          UUID.randomUUID().toString(),
          id);
    var items = db.rows("SELECT * FROM shopping_list_items WHERE list_id=? ORDER BY id", f.list());
    var stores = db.rows("SELECT * FROM stores WHERE id=?", f.shops().getFirst());
    var quotes = storeBaskets.quoteCandidates(f.user(), items, storeBaskets.load(items, stores));
    assertTrue(quotes.indexOf(f.frank()) < quotes.indexOf(f.milfina()), quotes.toString());
    var pool = storeBaskets.load(items, stores);
    var byId = new HashMap<>(pool.byId());
    var many = new ArrayList<Map<String, Object>>();
    for (int i = 0; i < 45; i++) {
      var preferred = new HashMap<>(pool.byId().get(f.mizo()));
      preferred.put("id", 900000L + i);
      preferred.put("gvhQuoteable", false);
      byId.put(900000L + i, preferred);
      var item = new HashMap<>(items.getFirst());
      item.put("id", 900000L + i);
      item.put("productId", 900000L + i);
      many.add(item);
    }
    var bounded =
        storeBaskets.quoteCandidates(
            f.user(),
            many,
            new StoreBaskets.Pool(
                pool.products(), byId, pool.presence(), pool.observations(), pool.policy()));
    assertTrue(
        bounded.contains(f.mizo()), "Unquoteable preferred IDs must not consume the quote budget");
    assertTrue(bounded.stream().allMatch(id -> id < 900000));
  }
}
