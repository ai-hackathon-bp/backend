package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.baskettwin.common.Db;
import com.baskettwin.config.DemoData;
import com.baskettwin.digitaltwin.*;
import com.baskettwin.ingestion.*;
import com.baskettwin.ingestion.adapter.*;
import com.baskettwin.product.CatalogService;
import com.baskettwin.receipt.ReceiptService;
import com.baskettwin.shopping.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
    properties = {
      "spring.profiles.active=demo",
      "app.upload-directory=/tmp/baskettwin-test-uploads",
      "app.sync-enabled=false"
    })
@AutoConfigureMockMvc
@Testcontainers
class ApplicationIntegrationTest {
  @Container static MariaDBContainer<?> maria = new MariaDBContainer<>("mariadb:11.4");

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", maria::getJdbcUrl);
    r.add("spring.datasource.username", maria::getUsername);
    r.add("spring.datasource.password", maria::getPassword);
  }

  @Autowired Db db;
  @Autowired ShoppingService shopping;
  @Autowired ComparisonService compare;
  @Autowired ReceiptService receipts;
  @Autowired TwinService twin;
  @Autowired DemoData demo;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired CatalogService catalog;
  @Autowired PriceImportService imports;
  @Autowired SourceRegistry sources;
  @Autowired CsvPriceImportAdapter csv;
  @Autowired JsonPriceImportAdapter jsonImport;
  long uid;

  @BeforeEach
  void initializeUser() {
    uid =
        db.insert(
            "INSERT INTO users(email,password_hash,display_name,demo) VALUES(?,'not-used','Test"
                + " shopper',true)",
            UUID.randomUUID() + "@example.invalid");
    db.update("INSERT INTO user_settings(user_id) VALUES(?)", uid);
    db.update(
        "INSERT INTO user_locations(user_id,label,latitude,longitude)"
            + " VALUES(?,'Budapest',47.4979,19.0402)",
        uid);
    db.update("INSERT INTO digital_twins(user_id) VALUES(?)", uid);
    demo.history(uid);
  }

  @Test
  void guestIdentityIsCsrfProtectedDurableAndUpgradeable() throws Exception {
    mvc.perform(post("/api/v1/auth/guest")).andExpect(status().isForbidden());
    var created =
        mvc.perform(post("/api/v1/auth/guest").with(csrf())).andExpect(status().isOk()).andReturn();
    var guest = json.readTree(created.getResponse().getContentAsString());
    long id = guest.get("id").asLong();
    assertTrue(guest.get("guest").asBoolean());
    String header = created.getResponse().getHeader("Set-Cookie");
    assertTrue(header.contains("HttpOnly"));
    String token = header.split(";", 2)[0].substring("BT_GUEST=".length());
    assertNotEquals(
        token,
        db.one("SELECT token_hash FROM guest_sessions WHERE user_id=?", id).get("tokenHash"));
    var restored =
        mvc.perform(
                post("/api/v1/auth/guest")
                    .cookie(new jakarta.servlet.http.Cookie("BT_GUEST", token))
                    .with(csrf()))
            .andExpect(status().isOk())
            .andReturn();
    assertEquals(id, json.readTree(restored.getResponse().getContentAsString()).get("id").asLong());
    var session =
        (org.springframework.mock.web.MockHttpSession) restored.getRequest().getSession(false);
    mvc.perform(
            post("/api/v1/auth/register")
                .session(session)
                .with(csrf())
                .contentType("application/json")
                .content(
                    json.writeValueAsString(
                        Map.of(
                            "email",
                            UUID.randomUUID() + "@example.invalid",
                            "password",
                            "Secure-test-password",
                            "displayName",
                            "Shopper"))))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.id").value(id))
        .andExpect(jsonPath("$.guest").value(false));
    assertTrue(db.rows("SELECT * FROM guest_sessions WHERE user_id=?", id).isEmpty());
  }

  @SuppressWarnings("unchecked")
  Map<String, Object> list() {
    var l = shopping.create(uid, null, "shopping-list");
    var items = (List<Map<String, Object>>) l.get("items");
    var edits =
        items.stream()
            .map(
                i ->
                    new ShoppingService.ItemInput(
                        Db.id(i, "id"),
                        Db.str(i, "rawText"),
                        Db.str(i, "intent"),
                        Db.money(i, "quantity"),
                        Db.str(i, "unit"),
                        null,
                        null,
                        "",
                        true,
                        null))
            .toList();
    shopping.edit(uid, Db.id(l, "id"), new ShoppingService.ListEdit(0, "Test basket", edits));
    return shopping.resolve(uid, Db.id(l, "id"));
  }

  @SuppressWarnings("unchecked")
  List<Map<String, Object>> baskets(Map<String, Object> c) {
    return (List<Map<String, Object>>) c.get("baskets");
  }

  @SuppressWarnings("unchecked")
  long cola(Map<String, Object> l) {
    return Db.id(((List<Map<String, Object>>) l.get("items")).getFirst(), "productId");
  }

  @Test
  void automaticReceiptRetainsAmountsMatchesExactProductsAndDeduplicates() {
    var draft = receipts.scan(uid, null, null, "pepsi-1");
    long id = Db.id(draft, "id");
    db.update("UPDATE receipts SET total=629 WHERE id=?", id);
    db.update("UPDATE receipt_items SET product_id=NULL WHERE receipt_id=?", id);
    assertThrows(org.springframework.web.server.ResponseStatusException.class,
        () -> receipts.confirm(uid, id));
    var saved = receipts.acceptAutomatically(uid, id);
    assertEquals("CONFIRMED", saved.get("status"));
    assertEquals("AUTOMATIC", saved.get("confirmationMode"));
    assertEquals(new BigDecimal("629.00"), saved.get("total"));
    assertTrue(Db.str(saved, "warning").contains("original amounts retained"));
    var line = db.one("SELECT * FROM receipt_items WHERE receipt_id=?", id);
    assertEquals(new BigDecimal("599.00"), line.get("lineTotal"));
    assertEquals(2L, Db.id(line, "productId"));
    assertEquals(id, Db.id(receipts.scan(uid, null, null, "pepsi-1", true), "id"));
    assertEquals(1, db.rows("SELECT id FROM purchase_events WHERE receipt_id=?", id).size());
  }

  @Test
  void automaticUnknownLinesStaySavedWithoutInventedLearningAndUnreadableImagesRollback() {
    var draft = receipts.scan(uid, null, null, "pepsi-1");
    long id = Db.id(draft, "id");
    db.update("UPDATE receipt_items SET product_id=NULL,barcode=NULL,raw_description='Unidentified receipt line',normalized_description='unidentified receipt line' WHERE receipt_id=?", id);
    var saved = receipts.acceptAutomatically(uid, id);
    assertEquals("CONFIRMED", saved.get("status"));
    assertTrue(db.rows("SELECT id FROM purchase_events WHERE receipt_id=?", id).isEmpty());
    assertEquals("UNKNOWN", db.one("SELECT m.status FROM receipt_item_matches m JOIN receipt_items i ON i.id=m.receipt_item_id WHERE i.receipt_id=?", id).get("status"));
    int count = db.rows("SELECT id FROM receipts WHERE user_id=?", uid).size();
    assertEquals(422, assertThrows(org.springframework.web.server.ResponseStatusException.class,
        () -> receipts.scan(uid, null, null, null, true)).getStatusCode().value());
    assertEquals(count, db.rows("SELECT id FROM receipts WHERE user_id=?", uid).size());
    assertEquals(404, assertThrows(org.springframework.web.server.ResponseStatusException.class,
        () -> receipts.acceptAutomatically(uid + 99999, id)).getStatusCode().value());
  }

  @Test
  void progressiveSnapshotsContainRealBasketsAndRemainStable() {
    var l = list();
    var snapshots = new ArrayList<Map<String, Object>>();
    var result = compare.createProgressive(uid, Db.id(l, "id"), 47.49999785810986, 19.058308471078377, 1, snapshots::add);
    assertTrue(baskets(result).size() > 1);
    assertEquals(baskets(result).size() + 1, snapshots.size());
    for (int i = 0; i < snapshots.size(); i++) assertEquals(i, baskets(snapshots.get(i)).size());
    assertEquals(baskets(result).stream().map(b -> b.get("total")).toList(), baskets(snapshots.getLast()).stream().map(b -> b.get("total")).toList());
    assertNull(snapshots.getFirst().get("savings"));
  }

  @Test
  void completeBasketRankingNeverRewardsMissingPrices() {
    var l = list();
    var c = compare.create(uid, Db.id(l, "id"), 47.4979, 19.0402, 3);
    var b = baskets(c);
    assertEquals(new BigDecimal("3690.00"), c.get("bestTotal"));
    assertEquals(
        Db.money(
                (Map<String, Object>)
                    b.stream()
                        .filter(
                            x ->
                                Objects.equals(
                                    ((Map<?, ?>) x.get("store")).get("id"),
                                    ((Map<?, ?>) c.get("baselineStore")).get("id")))
                        .findFirst()
                        .orElseThrow(),
                "total")
            .subtract(Db.money(c, "bestTotal")),
        c.get("savings"));
    assertEquals(2, Db.id((Map<String, Object>) b.getFirst().get("store"), "id"));
    var partial =
        b.stream()
            .filter(x -> Db.id((Map<String, Object>) x.get("store"), "id") == 4)
            .findFirst()
            .orElseThrow();
    assertNull(partial.get("total"));
    assertEquals(new BigDecimal("1990.00"), partial.get("knownSubtotal"));
    assertEquals("PARTIAL_OR_UNKNOWN", partial.get("coverage"));
    assertTrue(b.indexOf(partial) > 2);
    var missing =
        b.stream()
            .filter(x -> Db.id((Map<String, Object>) x.get("store"), "id") == 5)
            .findFirst()
            .orElseThrow();
    assertEquals("PARTIAL_OR_UNKNOWN", missing.get("coverage"));
  }

  @Test
  void durableLearningAndDeduplication() {
    assertEquals(1, cola(list()));
    for (int i = 1; i <= 3; i++) {
      var r = receipts.scan(uid, null, null, "pepsi-" + i);
      receipts.confirm(uid, Db.id(r, "id"));
      receipts.confirm(uid, Db.id(r, "id"));
      assertEquals(Db.id(r, "id"), Db.id(receipts.scan(uid, null, null, "pepsi-" + i), "id"));
      if (i == 1) assertEquals(1, cola(list()));
    }
    assertEquals(2, cola(list()));
    assertEquals(
        3,
        ((Number)
                db.one(
                        "SELECT COUNT(*) n FROM purchase_events WHERE user_id=? AND product_id=2",
                        uid)
                    .get("n"))
            .intValue());
    var newService =
        new TwinService(db, new com.baskettwin.ai.mock.MockPreferenceInferenceProvider());
    assertTrue(
        newService.preferences(uid).stream()
            .anyMatch(
                p ->
                    Db.id(p, "productId") == 2
                        && ((Number) p.get("observationCount")).intValue() == 3));
  }

  @Test
  void reviewDoesNotLearnUntilConfirmation() {
    var r = receipts.scan(uid, null, null, "pepsi-1");
    assertEquals(
        0,
        ((Number)
                db.one(
                        "SELECT COUNT(*) n FROM purchase_events WHERE user_id=? AND product_id=2",
                        uid)
                    .get("n"))
            .intValue());
    assertEquals(1, cola(list()));
    receipts.confirm(uid, Db.id(r, "id"));
    assertEquals(
        1,
        ((Number)
                db.one(
                        "SELECT COUNT(*) n FROM purchase_events WHERE user_id=? AND product_id=2",
                        uid)
                    .get("n"))
            .intValue());
  }

  @Test
  void explicitPreferenceAndRejectionAreRespected() {
    db.update(
        "INSERT INTO"
            + " twin_preferences(user_id,category_id,product_id,source,score,confidence,observation_count)"
            + " VALUES(?,'cola',2,'EXPLICIT',1000,1,0)",
        uid);
    assertEquals(2, cola(list()));
    db.update(
        "INSERT INTO user_product_feedback(user_id,product_id,feedback) VALUES(?,2,'REJECTED')",
        uid);
    assertEquals(1, cola(list()));
  }

  @Test
  void barcodeIsExactStringMatch() {
    assertEquals(2, catalog.candidates(uid, "other", "5990000000002").getFirst().productId());
    assertTrue(catalog.candidates(uid, "unknown", "0000000000000").isEmpty());
  }

  @Test
  void alternativeSelectionRecalculatesAllBaskets() {
    var l = list();
    var c = compare.create(uid, Db.id(l, "id"), 47.4979, 19.0402, 3);
    long item = Db.id(((List<Map<String, Object>>) l.get("items")).getFirst(), "id");
    var updated = compare.recalculate(uid, Db.id(c, "id"), item, 2);
    assertNotEquals(c.get("bestTotal"), updated.get("bestTotal"));
  }

  @Test
  void resetExcludesOldReceiptsAndDeletionRemovesEvidence() {
    var r = receipts.scan(uid, null, null, "pepsi-1");
    receipts.confirm(uid, Db.id(r, "id"));
    receipts.delete(uid, Db.id(r, "id"));
    assertTrue(twin.preferences(uid).stream().noneMatch(p -> Db.id(p, "productId") == 2));
    twin.reset(uid);
    twin.rebuild(uid);
    assertTrue(twin.preferences(uid).isEmpty());
  }

  @Test
  void ownerChecksAndAdminAuthorizationAndCsrf() throws Exception {
    var l = list();
    mvc.perform(get("/api/v1/shopping-lists/" + l.get("id")).with(user("999999")))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/admin/sources").with(user(Long.toString(uid))))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/v1/digital-twin/reset").with(user(Long.toString(uid))))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/v1/digital-twin")).andExpect(status().isUnauthorized());
  }

  @Test
  void actualSessionAuthenticationWorks() throws Exception {
    String email = UUID.randomUUID() + "@example.invalid";
    var result =
        mvc.perform(
                post("/api/v1/auth/register")
                    .with(csrf())
                    .contentType("application/json")
                    .content(
                        json.writeValueAsString(
                            Map.of(
                                "email",
                                email,
                                "password",
                                "test-password-123",
                                "displayName",
                                "Test user"))))
            .andExpect(status().isCreated())
            .andReturn();
    var session =
        (org.springframework.mock.web.MockHttpSession) result.getRequest().getSession(false);
    assertNotNull(session);
    mvc.perform(get("/api/v1/auth/me").session(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("email").value(email));
    mvc.perform(post("/api/v1/auth/logout").session(session).with(csrf()))
        .andExpect(status().isOk());
  }

  @Test
  void stalePricesDoNotCountAsComplete() {
    long store =
        db.insert(
            "INSERT INTO stores(name,address,latitude,longitude,synthetic) VALUES('Stale"
                + " fixture','Test',47.4979,19.0402,true)");
    var r = row("stale-" + UUID.randomUUID(), store);
    r.put("observedAt", Instant.now().minusSeconds(49 * 3600).toString());
    imports.importRows("json", List.of(r));
    var l = list();
    var c = compare.create(uid, Db.id(l, "id"), 47.4979, 19.0402, 3);
    var b =
        baskets(c).stream()
            .filter(x -> Db.id((Map<String, Object>) x.get("store"), "id") == store)
            .findFirst()
            .orElseThrow();
    assertNull(b.get("total"));
    assertEquals(0, ((Number) b.get("verifiedPriceItems")).intValue());
    assertEquals(1, ((Number) b.get("estimatedPriceItems")).intValue());
  }

  Map<String, String> row(String ext, long store) {
    var r = new LinkedHashMap<String, String>();
    r.put("externalId", ext);
    r.put("productId", "1");
    r.put("storeId", Long.toString(store));
    r.put("amount", "9999");
    r.put("currency", "HUF");
    r.put("scope", "PHYSICAL_STORE");
    r.put("sourceUrl", "fixture://integration-test");
    r.put("synthetic", "true");
    r.put("observedAt", Instant.now().toString());
    r.put("validFrom", Instant.now().minusSeconds(3600).toString());
    r.put("validUntil", Instant.now().plusSeconds(3600).toString());
    return r;
  }

  @Test
  void idempotentImportsWithRowErrorsPreserveHistory() {
    var row = row("test-" + UUID.randomUUID(), 1);
    var bad = new HashMap<>(row);
    bad.put("externalId", "bad-" + UUID.randomUUID());
    bad.remove("amount");
    var first = imports.importRows("json", List.of(row, bad));
    assertEquals(1, first.imported());
    assertEquals(1, first.errors().size());
    assertTrue(first.errors().getFirst().message().contains("amount"));
    assertEquals(1, imports.importRows("json", List.of(row)).duplicates());
  }

  @Test
  void jsonAndCsvAdaptersParseQuotedRecords() throws Exception {
    var row = row("json-" + UUID.randomUUID(), 1);
    assertEquals(1, jsonImport.parse(json.writeValueAsBytes(List.of(row))).imported());
    row.put("externalId", "csv-" + UUID.randomUUID());
    String input = String.join(",", row.keySet()) + "\n" + String.join(",", row.values()) + "\n";
    assertEquals(1, csv.parse(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)).imported());
  }

  @Test
  void sourceFailureRetainsLastGoodDataAndRecordsFailure() {
    long before =
        ((Number) db.one("SELECT COUNT(*) n FROM price_observations").get("n")).longValue();
    assertThrows(
        org.springframework.web.server.ResponseStatusException.class,
        () ->
            sources.run(
                "off",
                () -> {
                  throw new IllegalStateException("Test provider unavailable");
                }));
    assertEquals(
        before,
        ((Number) db.one("SELECT COUNT(*) n FROM price_observations").get("n")).longValue());
    assertNotNull(
        db.one("SELECT last_failure FROM source_sync_state WHERE source_id='off'")
            .get("lastFailure"));
  }

  @Test
  void externalAdaptersUseDocumentedSchemasAndPersistSeparateCaches() throws Exception {
    var http = org.mockito.Mockito.mock(SourceHttp.class);
    org.mockito.Mockito.when(
            http.get(
                org.mockito.ArgumentMatchers.eq("off"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt()))
        .thenReturn(json.readTree("{\"code\":\"9999999999991\",\"status\":0}"));
    var off = new OpenFoodFactsAdapter(db, http, json, true);
    off.lookup("9999999999991");
    off.lookup("9999999999991");
    org.mockito.Mockito.verify(http, org.mockito.Mockito.times(1))
        .get(
            org.mockito.ArgumentMatchers.eq("off"),
            org.mockito.ArgumentMatchers.anyString(),
            org.mockito.ArgumentMatchers.eq(5000));
    org.mockito.Mockito.when(
            http.get(
                org.mockito.ArgumentMatchers.eq("open-prices"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt()))
        .thenReturn(
            json.readTree(
                "{\"items\":[{\"id\":9999999,\"date\":\"2026-01-01\",\"location_id\":12,\"price\":4.99}],\"size\":50,\"page\":1,\"pages\":1,\"total\":1}"));
    var prices = new OpenPricesAdapter(db, http, true);
    assertEquals(1, prices.observations("9999999999991"));
    assertEquals(0, prices.observations("9999999999991"));
    assertEquals(
        "UNRESOLVED",
        db.one(
                "SELECT resolution_status FROM external_price_records WHERE source_id='open-prices'"
                    + " AND external_id='9999999'")
            .get("resolutionStatus"));
  }

  @Test
  void staleHistoricalImportNeverReplacesANewerCurrentObservation() {
    String key = "newer-" + UUID.randomUUID();
    var fresh = row(key, 2);
    imports.importRows("csv", List.of(fresh));
    var old = row("older-" + UUID.randomUUID(), 2);
    old.put("observedAt", Instant.now().minusSeconds(10 * 86400).toString());
    imports.importRows("csv", List.of(old));
    assertEquals(
        key,
        db.one(
                "SELECT o.external_id FROM current_offers c JOIN price_observations o ON"
                    + " o.id=c.observation_id WHERE o.source_id='csv' AND o.product_id=1 AND"
                    + " o.store_id=2")
            .get("externalId"));
  }

  @Test
  void receiptAndUploadOwnershipCannotBeSpoofed() throws Exception {
    var receipt = receipts.scan(uid, null, null, "pepsi-1");
    mvc.perform(get("/api/v1/receipts/" + receipt.get("id")).with(user("999999")))
        .andExpect(status().isNotFound());
    mvc.perform(
            post("/api/v1/receipts/" + receipt.get("id") + "/confirm")
                .with(user("999999"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"confirmed\":true,\"version\":0}"))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/uploads/1")).andExpect(status().isUnauthorized());
  }

  @Autowired com.baskettwin.ingestion.live.LiveCatalog liveCatalog;

  @Test
  void realCatalogMappingIsStableAndNeverReusesSyntheticProducts() throws Exception {
    String external = "source-test-" + UUID.randomUUID();
    var product =
        json.readTree(
            "{\"id\":\""
                + external
                + "\",\"name\":\"Actual UHT tej 1"
                + " l\",\"unit\":\"l\",\"unitTitle\":\"db\",\"packaging\":\"1\"}");
    long first = liveCatalog.product(product), second = liveCatalog.product(product);
    assertEquals(first, second);
    assertFalse(Db.bool(catalog.product(first), "synthetic"));
    priced(first);
    var match =
        new com.baskettwin.ai.rules.CatalogMatchingRules()
            .match(
                new com.baskettwin.ai.dto.AiModels.MatchingInput(
                    "milk",
                    "Actual",
                    List.of(),
                    catalog.candidates(
                        uid,
                        "milk",
                        "milk",
                        "Actual",
                        null,
                        BigDecimal.ONE,
                        "PIECE",
                        "Actual",
                        List.of()),
                    null));
    assertNotNull(match.preferred());
    assertEquals(first, match.preferred().productId());
    assertEquals(new java.math.BigDecimal("1.000"), catalog.product(first).get("packageAmount"));
    var weighed =
        json.readTree(
            "{\"id\":\"weight-"
                + external
                + "\",\"name\":\"Alma granny smith"
                + " kg\",\"unit\":\"kg\",\"unitTitle\":\"kg\",\"bulk\":false,\"packaging\":\"1\"}");
    assertTrue(Db.bool(catalog.product(liveCatalog.product(weighed)), "variableWeight"));
  }

  @Test
  void latestSnapshotCanReturnToAnEarlierPriceWithoutDuplicatingHistory() {
    String key = "live-revert-" + UUID.randomUUID();
    Instant now = Instant.now();
    var row =
        new java.util.HashMap<String, String>(
            Map.of(
                "externalId",
                key + "-a",
                "productId",
                "1",
                "storeId",
                "1",
                "amount",
                "673",
                "currency",
                "HUF",
                "scope",
                "PHYSICAL_STORE",
                "sourceUrl",
                "https://arfigyelo.gvh.hu/",
                "observedAt",
                now.minusSeconds(30).toString(),
                "validFrom",
                now.minusSeconds(3600).toString(),
                "validUntil",
                now.plusSeconds(3600).toString()));
    assertEquals(1, imports.importLatestSnapshot("gvh", List.of(row)).imported());
    row.put("externalId", key + "-b");
    row.put("amount", "720");
    row.put("observedAt", now.minusSeconds(20).toString());
    assertEquals(1, imports.importLatestSnapshot("gvh", List.of(row)).imported());
    row.put("externalId", key + "-a");
    row.put("amount", "673");
    row.put("observedAt", now.toString());
    assertEquals(1, imports.importLatestSnapshot("gvh", List.of(row)).duplicates());
    var current =
        db.one(
            "SELECT o.amount FROM current_offers c JOIN price_observations o ON"
                + " o.id=c.observation_id WHERE o.source_id='gvh' AND o.product_id=1 AND"
                + " o.store_id=1");
    assertEquals(new java.math.BigDecimal("673.00"), current.get("amount"));
    assertEquals(
        2L,
        ((Number)
                db.one(
                        "SELECT COUNT(*) count FROM price_observations WHERE external_id IN (?,?)",
                        key + "-a",
                        key + "-b")
                    .get("count"))
            .longValue());
    db.update(
        "DELETE c FROM current_offers c JOIN price_observations o ON o.id=c.observation_id WHERE"
            + " o.external_id IN (?,?)",
        key + "-a",
        key + "-b");
    db.update("DELETE FROM price_observations WHERE external_id IN (?,?)", key + "-a", key + "-b");
  }

  @Test
  void developerRefreshRequiresAdministratorAndCsrf() throws Exception {
    mvc.perform(post("/api/v1/admin/dev/refresh").with(user("shopper")).with(csrf()))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/v1/admin/dev/refresh").with(user("admin").roles("ADMIN")))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/v1/admin/dev/state").with(user("admin").roles("ADMIN")))
        .andExpect(status().isNotFound());
  }

  @Test
  void completeSnapshotRemovesWithdrawnPromotionsButPreservesHistory() {
    String key = "withdrawal-" + UUID.randomUUID();
    Instant now = Instant.now();
    var regular =
        new java.util.HashMap<String, String>(
            Map.of(
                "externalId",
                key + "regular",
                "productId",
                "3",
                "storeId",
                "2",
                "amount",
                "349",
                "currency",
                "HUF",
                "scope",
                "PHYSICAL_STORE",
                "sourceUrl",
                "https://arfigyelo.gvh.hu/",
                "observedAt",
                now.toString(),
                "validFrom",
                now.minusSeconds(3600).toString(),
                "validUntil",
                now.plusSeconds(3600).toString()));
    var promotion = new java.util.HashMap<>(regular);
    promotion.put("externalId", key + "promotion");
    promotion.put("priceType", "PROMOTION");
    promotion.put("amount", "249");
    assertEquals(
        2,
        imports.reconcileSnapshot("gvh", 3, List.of(2L), List.of(regular, promotion)).imported());
    imports.reconcileSnapshot("gvh", 3, List.of(2L), List.of(regular));
    assertEquals(
        1L,
        ((Number)
                db.one(
                        "SELECT COUNT(*) count FROM current_offers c JOIN price_observations o ON"
                            + " o.id=c.observation_id WHERE o.source_id='gvh' AND o.product_id=3"
                            + " AND o.store_id=2")
                    .get("count"))
            .longValue());
    assertEquals(
        2L,
        ((Number)
                db.one(
                        "SELECT COUNT(*) count FROM price_observations WHERE external_id IN (?,?)",
                        key + "regular",
                        key + "promotion")
                    .get("count"))
            .longValue());
    imports.reconcileSnapshot("gvh", 3, List.of(2L), List.of());
    assertEquals(
        0L,
        ((Number)
                db.one(
                        "SELECT COUNT(*) count FROM current_offers c JOIN price_observations o ON"
                            + " o.id=c.observation_id WHERE o.source_id='gvh' AND o.product_id=3"
                            + " AND o.store_id=2")
                    .get("count"))
            .longValue());
    db.update(
        "DELETE FROM price_observations WHERE external_id IN (?,?)",
        key + "regular",
        key + "promotion");
  }

  private void priced(long product) {
    liveCatalog.linkListing(
        "groby",
        new com.baskettwin.ingestion.live.LiveCatalog.Listing(
            "test-price-" + product,
            "Test priced product",
            new BigDecimal("499"),
            "REGULAR",
            "ONLINE_STORE",
            "1 L",
            "https://www.groby.hu/test",
            Instant.now().minusSeconds(10),
            Instant.now().plusSeconds(3600),
            "Synthetic HTTP fixture; online scope"),
        product);
  }

  @Autowired com.baskettwin.ingestion.live.CatalogCrawl crawls;

  @Test
  void fullCatalogResumesFailedFinalPageWithoutReprocessingCompletedPages() throws Exception {
    var http = org.mockito.Mockito.mock(com.baskettwin.ingestion.live.RetailHttp.class);
    var fail = new java.util.concurrent.atomic.AtomicBoolean(true);
    var firstCalls = new java.util.concurrent.atomic.AtomicInteger();
    String marker = "full-test-" + UUID.randomUUID();
    org.mockito.Mockito.when(
            http.postJson(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
        .thenAnswer(
            call -> {
              String query = ((Map<?, ?>) call.getArgument(1)).get("query").toString();
              int page =
                  Integer.parseInt(query.substring(query.indexOf("page: ") + 6).split(",")[0]);
              if (page == 1) firstCalls.incrementAndGet();
              if (page == 6 && fail.get())
                throw new IllegalStateException("test final-page outage");
              var items = new ArrayList<Map<String, Object>>();
              for (int n = (page - 1) * 100; n < Math.min(page * 100, 501); n++)
                items.add(
                    Map.of(
                        "id",
                        marker + n,
                        "name",
                        "Catalog item " + n + " 500 g",
                        "url_key",
                        marker + n,
                        "price",
                        100,
                        "status",
                        "AVAILABLE"));
              return json.valueToTree(
                  Map.of(
                      "data",
                      Map.of(
                          "products",
                          Map.of(
                              "products",
                              items,
                              "paginatorInfo",
                              Map.of(
                                  "total",
                                  501,
                                  "currentPage",
                                  page,
                                  "lastPage",
                                  6,
                                  "hasMorePages",
                                  page < 6)))));
            });
    var collector =
        new com.baskettwin.ingestion.live.FullCatalogCollector(
            http, new com.baskettwin.ingestion.live.RetailParser(json), liveCatalog, crawls, json);
    assertThrows(IllegalStateException.class, () -> collector.sync("groby"));
    var run =
        db.one("SELECT * FROM catalog_crawls WHERE source_id='groby' ORDER BY id DESC LIMIT 1");
    assertEquals("INCOMPLETE", run.get("status"));
    assertEquals(1, firstCalls.get());
    fail.set(false);
    assertEquals(501, collector.sync("groby"));
    assertEquals(1, firstCalls.get());
    assertEquals(
        "COMPLETE",
        db.one("SELECT status FROM catalog_crawls WHERE id=?", run.get("id")).get("status"));
  }

  @Test
  void unknownPackagesAreSearchableAndNeverPretendToHaveKnownDimensions() {
    long id =
        liveCatalog.retailerProduct(
            "coop-online",
            "unknown-" + UUID.randomUUID(),
            "Special bread without package details",
            "",
            "https://www.cooponline.hu/Test",
            null);
    assertFalse(Db.bool(catalog.product(id), "packageKnown"));
    assertTrue(
        catalog.search("Special bread without", 0).stream().noneMatch(p -> Db.id(p, "id") == id));
    priced(id);
    assertTrue(
        catalog.search("Special bread without", 0).stream().anyMatch(p -> Db.id(p, "id") == id));
  }

  @Test
  void retrievalFindsOwnedPreferencePastFormerFirstHundredCutoff() {
    long desired = 0;
    for (int n = 0; n < 115; n++)
      desired =
          liveCatalog.retailerProduct(
              "coop-online",
              "retrieve-" + UUID.randomUUID(),
              "Mizo tej 1 L variant " + n,
              "1 L",
              "https://www.cooponline.hu/Test",
              null);
    db.update(
        "INSERT INTO"
            + " twin_preferences(user_id,category_id,product_id,source,score,confidence,observation_count)"
            + " VALUES(?,'milk',?,'EXPLICIT',1000,1,0)",
        uid,
        desired);
    priced(desired);
    var found = catalog.candidates(uid, "milk", "milk", "tej", null, BigDecimal.ONE, "PIECE");
    assertEquals(desired, found.getFirst().productId());
    assertTrue(found.getFirst().explicitPreference());
    long unrelated =
        db.insert(
            "INSERT INTO users(email,password_hash,display_name) VALUES(?,'unused','Another"
                + " shopper')",
            UUID.randomUUID() + "@example.invalid");
    assertTrue(
        catalog.candidates(unrelated, "milk", "milk", "tej", null, BigDecimal.ONE, "PIECE").stream()
            .noneMatch(com.baskettwin.ai.dto.AiModels.Candidate::explicitPreference));
  }

  @Test
  void catalogConstraintsAreAppliedBeforeTopK() {
    String marker = "HistoryMilk" + UUID.randomUUID().toString().replace("-", "");
    for (int n = 0; n < 45; n++) {
      long p =
          liveCatalog.retailerProduct(
              "groby",
              marker + n,
              marker + " tej 1 L " + n,
              "1 L",
              "https://www.groby.hu/test",
              null);
      db.update(
          "INSERT INTO"
              + " twin_preferences(user_id,category_id,product_id,source,score,confidence,observation_count)"
              + " VALUES(?,'milk',?,'INFERRED',100,1,100)",
          uid,
          p);
    }
    long compatible =
        liveCatalog.retailerProduct(
            "groby",
            marker + "allowed",
            "RequestedBrand laktózmentes tej 1 L",
            "1 L",
            "https://www.groby.hu/test",
            null);
    priced(compatible);
    var result =
        catalog.candidates(
            uid,
            "milk",
            "milk",
            "tej",
            null,
            BigDecimal.ONE,
            "PIECE",
            "RequestedBrand",
            List.of("lactose-free"));
    assertTrue(result.stream().anyMatch(c -> c.productId() == compatible));
    assertTrue(result.stream().allMatch(c -> c.dietaryTags().contains("lactose-free")));
    assertFalse(catalog.personalContext(uid, "milk").isEmpty());
  }

  @Test
  void overlappingGvhPagesCannotClaimCompleteEvenWhenRowCountsMatch() {
    long run = crawls.begin("gvh");
    String base = "https://arfigyelo.gvh.hu/api/products-by-category/999?limit=100";
    for (int page = 0; page < 2; page++) {
      crawls.add(run, base + "&offset=" + (page * 2), "GVH");
      var task = crawls.next(run);
      int n = page;
      crawls.commit(
          run,
          task,
          "page" + page,
          2,
          4,
          () -> {
            crawls.streamProduct(run, base, "id" + n);
            crawls.streamProduct(run, base, "id" + (n + 1));
          });
    }
    assertThrows(IllegalStateException.class, () -> crawls.finish(run));
    assertEquals(
        "INCOMPLETE", db.one("SELECT status FROM catalog_crawls WHERE id=?", run).get("status"));
    assertEquals(
        0L,
        Db.id(
            db.one("SELECT COUNT(*) n FROM catalog_crawl_stream_products WHERE crawl_id=?", run),
            "n"));
    assertEquals(
        2L,
        Db.id(
            db.one(
                "SELECT COUNT(*) n FROM catalog_crawl_pages WHERE crawl_id=? AND state='PENDING'",
                run),
            "n"));
  }

  @Test
  void delayedEmptyShopSnapshotCannotWithdrawNewerQuotes() {
    long product =
        liveCatalog.retailerProduct(
            "groby",
            "snapshot-" + UUID.randomUUID(),
            "Snapshot test milk 1 L",
            "1 L",
            "https://www.groby.hu/test",
            null);
    var t = Instant.now().minusSeconds(10);
    var row = new HashMap<String, String>();
    row.putAll(
        Map.of(
            "externalId",
            "snapshot-" + UUID.randomUUID(),
            "productId",
            Long.toString(product),
            "storeId",
            "2",
            "amount",
            "349",
            "currency",
            "HUF",
            "scope",
            "PHYSICAL_STORE",
            "sourceUrl",
            "https://arfigyelo.gvh.hu/",
            "observedAt",
            t.plusSeconds(5).toString(),
            "validFrom",
            t.minusSeconds(10).toString(),
            "validUntil",
            t.plusSeconds(3600).toString()));
    imports.reconcileSnapshot("gvh", product, List.of(2L), List.of(row), t.plusSeconds(4));
    imports.reconcileSnapshot("gvh", product, List.of(2L), List.of(), t);
    assertEquals(
        1L,
        Db.id(
            db.one(
                "SELECT COUNT(*) n FROM current_offers WHERE product_id=? AND store_id=2", product),
            "n"));
    imports.reconcileSnapshot("gvh", product, List.of(2L), List.of(), t.plusSeconds(6));
    assertEquals(
        0L,
        Db.id(
            db.one(
                "SELECT COUNT(*) n FROM current_offers WHERE product_id=? AND store_id=2", product),
            "n"));
    imports.reconcileSnapshot("gvh", product, List.of(2L), List.of(row), t.plusSeconds(4));
    assertEquals(
        0L,
        Db.id(
            db.one(
                "SELECT COUNT(*) n FROM current_offers WHERE product_id=? AND store_id=2", product),
            "n"));
  }

  @Test
  void auchanApiDrainsEveryPageAndCoversMatchingSitemapProducts() throws Exception {
    var http = org.mockito.Mockito.mock(com.baskettwin.ingestion.live.RetailHttp.class);
    org.mockito.Mockito.when(http.text("https://auchan.hu/sitemap.xml"))
        .thenReturn(
            "<urlset><url><loc>https://auchan.hu/shop/milk.p-8000001</loc></url><url><loc>https://auchan.hu/shop/milk.p-8000002</loc></url><url><loc>https://auchan.hu/shop/milk.p-8000003</loc></url></urlset>");
    org.mockito.Mockito.when(http.auchanProducts(org.mockito.ArgumentMatchers.anyInt()))
        .thenAnswer(
            call -> {
              int page = call.getArgument(0);
              var rows = new ArrayList<Map<String, Object>>();
              for (int n = (page - 1) * 2; n < Math.min(page * 2, 3); n++)
                rows.add(
                    Map.of(
                        "id",
                        9000001 + n,
                        "brandName",
                        "TestBrand",
                        "defaultVariant",
                        Map.of(
                            "sku",
                            Integer.toString(8000001 + n),
                            "name",
                            "TestBrand milk 1 L " + n,
                            "packageInfo",
                            Map.of("packageSize", 1, "packageUnit", "L"),
                            "price",
                            Map.of(
                                "currency",
                                "HUF",
                                "gross",
                                400,
                                "grossDiscounted",
                                300,
                                "isDiscounted",
                                true,
                                "discountValidFrom",
                                "2020-01-01T00:00:00Z",
                                "discountValidTo",
                                "2020-01-02T00:00:00Z"))));
              return json.valueToTree(
                  Map.of("results", rows, "itemCount", 3, "currentPage", page, "pageCount", 2));
            });
    var collector =
        new com.baskettwin.ingestion.live.FullCatalogCollector(
            http, new com.baskettwin.ingestion.live.RetailParser(json), liveCatalog, crawls, json);
    assertEquals(3, collector.sync("auchan"));
    org.mockito.Mockito.verify(http).auchanProducts(2);
    org.mockito.Mockito.verify(http, org.mockito.Mockito.times(1))
        .text(org.mockito.ArgumentMatchers.anyString());
    var run =
        db.one("SELECT * FROM catalog_crawls WHERE source_id='auchan' ORDER BY id DESC LIMIT 1");
    assertEquals("COMPLETE", run.get("status"));
    var listing =
        db.one(
            "SELECT * FROM retail_listings WHERE source_id='auchan' AND"
                + " external_id='8000001:promotion'");
    assertTrue(
        ((java.sql.Timestamp) listing.get("validUntil")).toInstant().isBefore(Instant.now()));
    assertEquals("TestBrand", catalog.product(Db.id(listing, "productId")).get("brand"));
  }

  @Test
  void coopCoversMixedCaseAndSpdProductsAndReconcilesAllCategoryPages() throws Exception {
    var http = org.mockito.Mockito.mock(com.baskettwin.ingestion.live.RetailHttp.class);
    var urls =
        List.of(
            "https://www.cooponline.hu/spd/111/Mixed-Name",
            "https://www.cooponline.hu/Mixed-case-Name500G",
            "https://www.cooponline.hu/UPPER-CASE-PRODUCT");
    String marker = "coop-full-" + UUID.randomUUID();
    org.mockito.Mockito.when(http.text(org.mockito.ArgumentMatchers.anyString()))
        .thenAnswer(
            call -> {
              String url = call.getArgument(0);
              if (url.endsWith("sitemap.xml"))
                return "<urlset xmlns:image='http://www.google.com/schemas/sitemap-image/1.1'>"
                    + urls.stream()
                        .map(
                            u ->
                                "<url><loc>"
                                    + u
                                    + "</loc><image:image><image:loc>https://www.cooponline.hu/img/test.jpg</image:loc></image:image></url>")
                        .collect(java.util.stream.Collectors.joining())
                    + "<url><loc>https://www.cooponline.hu/Tej</loc></url></urlset>";
              if (url.equals("https://www.cooponline.hu/")) return "<a href='/Tej#'>Milk</a>";
              if (url.equals("https://www.cooponline.hu/Tej"))
                return "<script>action: 'cat_art_list'</script>";
              if (url.contains("action=cat_art_list")) {
                int page = url.contains("page=2&") ? 2 : 1;
                StringBuilder html =
                    new StringBuilder(
                        "<span class='page-item__last-page-text'>2</span><span"
                            + " class='product-num'>3</span>");
                for (int n = (page - 1) * 2; n < Math.min(page * 2, 3); n++)
                  html.append("<div class='product' data-sku='")
                      .append(marker + n)
                      .append("'><h2 class='product__name'><a href='")
                      .append(urls.get(n))
                      .append("'>Milk 500 ml ")
                      .append(n)
                      .append("</a></h2></div>");
                return json.writeValueAsString(Map.of("product_list_content", html.toString()));
              }
              throw new IllegalStateException(
                  "Product already covered by category must not be fetched: " + url);
            });
    var collector =
        new com.baskettwin.ingestion.live.FullCatalogCollector(
            http, new com.baskettwin.ingestion.live.RetailParser(json), liveCatalog, crawls, json);
    assertEquals(3, collector.sync("coop-online"));
    assertEquals(
        "COMPLETE",
        db.one(
                "SELECT status FROM catalog_crawls WHERE source_id='coop-online' ORDER BY id DESC"
                    + " LIMIT 1")
            .get("status"));
  }

  @Test
  void auchanCanonicalSkuCannotOverwriteProvisionalNumericApiIdentity() {
    String collision = "collision-" + UUID.randomUUID();
    long old =
        liveCatalog.retailerProduct(
            "coop-online",
            collision,
            "Original customer-referenced item 1 L",
            "1 L",
            "https://www.cooponline.hu/Test",
            null);
    db.update(
        "INSERT INTO external_product_mappings(source_id,external_id,product_id,raw_data)"
            + " VALUES('auchan',?,?,?)",
        collision,
        old,
        "{}");
    long correct =
        liveCatalog.retailerProduct(
            "auchan",
            collision,
            "Correct SKU product 500 g",
            "500 g",
            "https://auchan.hu/shop/-.p-1855",
            null);
    assertNotEquals(old, correct);
    assertEquals("Original customer-referenced item 1 L", catalog.product(old).get("name"));
    assertEquals(
        correct,
        Db.id(
            db.one(
                "SELECT product_id FROM external_product_mappings WHERE source_id='auchan' AND"
                    + " external_id=?",
                "sku:" + collision),
            "productId"));
  }

  @Test
  void newerEmptySnapshotWinsWhenItsRequestStartedBeforeOlderResponseFinished() {
    long product =
        liveCatalog.retailerProduct(
            "groby",
            "overlap-" + UUID.randomUUID(),
            "Overlapping snapshot test milk 1 L",
            "1 L",
            "https://www.groby.hu/test",
            null);
    var start = Instant.now().minusSeconds(10);
    var row = new HashMap<String, String>();
    row.putAll(
        Map.of(
            "externalId",
            "overlap-" + UUID.randomUUID(),
            "productId",
            Long.toString(product),
            "storeId",
            "2",
            "amount",
            "349",
            "currency",
            "HUF",
            "scope",
            "PHYSICAL_STORE",
            "sourceUrl",
            "https://arfigyelo.gvh.hu/",
            "observedAt",
            start.plusSeconds(5).toString(),
            "validFrom",
            start.minusSeconds(10).toString(),
            "validUntil",
            start.plusSeconds(3600).toString()));
    imports.reconcileSnapshot("gvh", product, List.of(2L), List.of(row), start);
    imports.reconcileSnapshot("gvh", product, List.of(2L), List.of(), start.plusSeconds(1));
    assertEquals(
        0L,
        Db.id(
            db.one(
                "SELECT COUNT(*) n FROM current_offers WHERE product_id=? AND store_id=2", product),
            "n"));
  }

  @Test
  void completedLegacyAuCatalogIsRescheduledByNamespaceUpgrade() throws Exception {
    // Execute the actual migration against an existing completed legacy generation.
    // Preserve mappings made by other tests while simulating pre-namespace source state.
    db.update(
        "UPDATE external_product_mappings SET external_id=CONCAT('saved:',external_id) WHERE"
            + " source_id='auchan' AND external_id LIKE 'sku:%'");
    try {
      long run =
          db.insert(
              "INSERT INTO catalog_crawls(source_id,status,finished_at)"
                  + " VALUES('auchan','COMPLETE',CURRENT_TIMESTAMP(6))");
      crawls.add(run, "https://auchan.hu/api/v2/products?itemsPerPage=100&page=1", "AUCHAN");
      db.update("UPDATE catalog_crawl_pages SET state='DONE' WHERE crawl_id=?", run);
      String sql =
          new String(
              getClass()
                  .getResourceAsStream(
                      "/db/migration/V14__resume_completed_auchan_identity_upgrade.sql")
                  .readAllBytes(),
              java.nio.charset.StandardCharsets.UTF_8);
      for (String statement : sql.replaceAll("(?m)^--.*$", "").split(";"))
        if (!statement.isBlank()) db.update(statement);
      assertEquals(
          "INCOMPLETE", db.one("SELECT status FROM catalog_crawls WHERE id=?", run).get("status"));
      assertEquals(
          "PENDING",
          db.one("SELECT state FROM catalog_crawl_pages WHERE crawl_id=?", run).get("state"));
      assertFalse(crawls.completedToday("auchan"));
      db.update("DELETE FROM catalog_crawl_pages WHERE crawl_id=?", run);
      db.update("DELETE FROM catalog_crawls WHERE id=?", run);
    } finally {
      db.update(
          "UPDATE external_product_mappings SET external_id=SUBSTRING(external_id,7) WHERE"
              + " source_id='auchan' AND external_id LIKE 'saved:sku:%'");
    }
  }

  @Autowired com.baskettwin.product.ProductEligibilityService eligibility;
  @Autowired org.springframework.transaction.support.TransactionTemplate transactionTemplate;

  @Test
  void shoppingTwinPriceActivationExpiryAndHistoricalFavorites() {
    long product =
        liveCatalog.retailerProduct(
            "groby",
            "quality-" + UUID.randomUUID(),
            "Quality test milk 1 L",
            "1 L",
            "https://www.groby.hu/test",
            null);
    assertFalse(eligibility.eligible(product));
    db.update(
        "INSERT INTO"
            + " twin_preferences(user_id,category_id,product_id,source,score,confidence,observation_count)"
            + " VALUES(?,'milk',?,'EXPLICIT',1000,1,0)",
        uid,
        product);
    priced(product);
    assertTrue(eligibility.eligible(product));
    assertEquals(false, eligibility.offer(product).get("comparisonEligible"));
    db.update(
        "UPDATE retail_listings SET valid_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE"
            + " product_id=?",
        product);
    assertFalse(eligibility.eligible(product));
    assertFalse(Db.bool(catalog.product(product), "purchasable"));
    assertTrue(((List<?>) twin.profile(uid).get("historicalProducts")).size() > 0);
    eligibility.validateCatalog();
    assertFalse(Db.bool(catalog.product(product), "priceEligible"));
    assertFalse(
        catalog.search("Quality test milk", 0).stream().anyMatch(p -> Db.id(p, "id") == product));
  }

  @Test
  void shoppingTwinRejectsZeroNegativeMissingAndForeignCurrency() {
    for (String invalid : List.of("0", "-1", "missing", "currency")) {
      var input = row("invalid-" + UUID.randomUUID(), 1);
      if (invalid.equals("missing")) input.remove("amount");
      else if (invalid.equals("currency")) input.put("currency", "XXX");
      else input.put("amount", invalid);
      var result = imports.importRows("csv", List.of(input));
      assertEquals(0, result.imported());
      assertEquals(1, result.errors().size());
    }
  }

  @Test
  void shoppingTwinHistoryLearningIsDurableIdempotentAndResetSafe() throws Exception {
    var receipt = receipts.scan(uid, null, null, "pepsi-1");
    long id = Db.id(receipt, "id");
    receipts.confirm(uid, id);
    long version = Db.id(db.one("SELECT * FROM digital_twins WHERE user_id=?", uid), "version");
    assertEquals(
        "PENDING", db.one("SELECT * FROM twin_learning_jobs WHERE user_id=?", uid).get("status"));
    receipts.confirm(uid, id);
    assertEquals(
        version, Db.id(db.one("SELECT * FROM digital_twins WHERE user_id=?", uid), "version"));
    var model =
        new com.baskettwin.ai.ollama.ModelClient() {
          public String provider() {
            return "test-semantic";
          }

          public com.fasterxml.jackson.databind.JsonNode chat(
              String instructions,
              Object data,
              byte[] image,
              com.fasterxml.jackson.databind.JsonNode schema) {
            assertFalse(
                org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive());
            return json.valueToTree(
                Map.of(
                    "patterns",
                    List.of(
                        Map.of(
                            "productId",
                            "2",
                            "intent",
                            "my cola",
                            "kind",
                            "INTENT_ASSOCIATION",
                            "receiptIds",
                            List.of(Long.toString(id))))));
          }
        };
    var learning =
        new com.baskettwin.ai.ollama.SemanticTwinLearning(db, model, json, transactionTemplate);
    learning.learn(uid, version);
    assertNotNull(twin.profile(uid).get("semantic"));
    var before =
        catalog.candidates(uid, "cola", "my cola").stream()
            .filter(c -> c.productId() == 2)
            .findFirst()
            .orElseThrow();
    assertTrue(before.historyScore() > 5);
    twin.reset(uid);
    learning.learn(uid, version);
    assertNull(twin.profile(uid).get("semantic"));
    assertTrue(db.rows("SELECT * FROM twin_learning_jobs WHERE user_id=?", uid).isEmpty());
    receipts.delete(uid, id);
    assertTrue(twin.preferences(uid).isEmpty());
  }

  @Test
  void shoppingTwinStopsPageAndRequestBudgetsWithoutLosingFrontier() {
    var config = new com.baskettwin.ingestion.live.LiveSettings();
    config.crawlMaxPages = 1;
    config.maxRequests = 1;
    long run = db.insert("INSERT INTO catalog_crawls(source_id) VALUES('csv')");
    crawls.add(run, "https://www.groby.hu/one", "PRODUCT");
    crawls.add(run, "https://www.groby.hu/two", "PRODUCT");
    try (var budget = new com.baskettwin.ingestion.live.CrawlBudget(db, run, "csv", config)) {
      var first = crawls.next(run);
      com.baskettwin.ingestion.live.CrawlBudget.request();
      assertEquals(
          "MAX_REQUESTS_REACHED",
          assertThrows(
                  com.baskettwin.ingestion.live.CrawlBudget.Stop.class,
                  com.baskettwin.ingestion.live.CrawlBudget::request)
              .reason);
      crawls.commit(run, first, "one", 1, 1, () -> crawls.product(run, "first", 1));
      var stop =
          assertThrows(
              com.baskettwin.ingestion.live.CrawlBudget.Stop.class, () -> crawls.next(run));
      assertEquals("MAX_PAGES_REACHED", stop.reason);
      budget.stopped(stop.reason);
    }
    assertEquals(
        1L,
        Db.id(
            db.one(
                "SELECT COUNT(*) n FROM catalog_crawl_pages WHERE crawl_id=? AND state='PENDING'",
                run),
            "n"));
    assertEquals(
        "MAX_PAGES_REACHED",
        db.one("SELECT * FROM catalog_crawl_executions WHERE crawl_id=?", run).get("stopReason"));
  }

  @Test
  void shoppingTwinNoProgressAndDuplicateContentStop() {
    var config = new com.baskettwin.ingestion.live.LiveSettings();
    config.maxNoProgress = 2;
    long run = db.insert("INSERT INTO catalog_crawls(source_id) VALUES('json')");
    try (var budget = new com.baskettwin.ingestion.live.CrawlBudget(db, run, "json", config)) {
      budget.page(Map.of("kind", "GVH"));
      com.baskettwin.ingestion.live.CrawlBudget.completedPage();
      budget.page(Map.of("kind", "GVH"));
      var stop =
          assertThrows(
              com.baskettwin.ingestion.live.CrawlBudget.Stop.class,
              com.baskettwin.ingestion.live.CrawlBudget::completedPage);
      assertEquals("NO_NEW_PRODUCTS", stop.reason);
      budget.stopped(stop.reason);
    }
    long duplicate = db.insert("INSERT INTO catalog_crawls(source_id) VALUES('json')");
    crawls.add(duplicate, "https://www.groby.hu/items?page=1", "GROBY");
    crawls.add(duplicate, "https://www.groby.hu/items?page=2", "GROBY");
    crawls.commit(duplicate, crawls.next(duplicate), "same content", 1, 2, () -> {});
    assertEquals(
        "REPEATED_CONTENT",
        assertThrows(
                com.baskettwin.ingestion.live.CrawlBudget.Stop.class,
                () ->
                    crawls.commit(
                        duplicate, crawls.next(duplicate), "same content", 1, 2, () -> {}))
            .reason);
  }

  @Test
  void shoppingTwinAdminQualityAndProfileOwnership() throws Exception {
    mvc.perform(get("/api/v1/admin/data-quality").with(user(Long.toString(uid))))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/v1/profile").with(user(Long.toString(uid))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.twin.userId").value(uid));
    mvc.perform(get("/api/v1/admin/data-quality").with(user(Long.toString(uid)).roles("ADMIN")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.catalog.activePricedProducts").isNumber());
  }

  @Test
  void catalogJobsRequireAdminCsrfAndValidBounds() throws Exception {
    String path = "/api/v1/admin/catalog/canonicalize/jobs";
    mvc.perform(get(path + "/latest").with(user(Long.toString(uid))))
        .andExpect(status().isForbidden());
    mvc.perform(post(path).with(user(Long.toString(uid))).with(csrf()))
        .andExpect(status().isForbidden());
    mvc.perform(post(path).with(user("admin").roles("ADMIN")))
        .andExpect(status().isForbidden());
    mvc.perform(post(path + "?limit=0").with(user("admin").roles("ADMIN")).with(csrf()))
        .andExpect(status().isBadRequest());
    mvc.perform(get(path + "/latest").with(user("admin").roles("ADMIN")))
        .andExpect(status().isNoContent());
  }

  @Test
  void shoppingTwinNewExecutionRecoversExhaustedFrontierWithoutRepeatingCompletedPages() {
    long run = db.insert("INSERT INTO catalog_crawls(source_id,status) VALUES('csv','INCOMPLETE')");
    crawls.add(run, "https://www.groby.hu/completed", "PRODUCT");
    crawls.add(run, "https://www.groby.hu/recover", "PRODUCT");
    db.update(
        "UPDATE catalog_crawl_pages SET state='DONE' WHERE crawl_id=? AND url LIKE '%/completed'",
        run);
    db.update(
        "UPDATE catalog_crawl_pages SET state='FAILED',attempts=3 WHERE crawl_id=? AND url LIKE"
            + " '%/recover'",
        run);
    assertEquals(run, crawls.begin("csv"));
    var page = crawls.next(run);
    assertTrue(Db.str(page, "url").endsWith("/recover"));
    assertEquals(0, Db.id(page, "attempts"));
    assertNull(crawls.next(run));
    assertEquals(
        "DONE",
        db.one(
                "SELECT state FROM catalog_crawl_pages WHERE crawl_id=? AND url LIKE '%/completed'",
                run)
            .get("state"));
  }

  @Test
  void shoppingTwinInterruptedLastLearningAttemptBecomesFailed() {
    db.update(
        "INSERT INTO twin_learning_jobs(user_id,target_version,status,attempts,updated_at)"
            + " VALUES(?,1,'RUNNING',3,CURRENT_TIMESTAMP(6)-INTERVAL 6 MINUTE) ON DUPLICATE KEY"
            + " UPDATE status='RUNNING',attempts=3,updated_at=CURRENT_TIMESTAMP(6)-INTERVAL 6"
            + " MINUTE",
        uid);
    var learning =
        new com.baskettwin.ai.ollama.SemanticTwinLearning(
            db,
            org.mockito.Mockito.mock(com.baskettwin.ai.ollama.ModelClient.class),
            json,
            transactionTemplate);
    learning.work();
    assertEquals(
        "FAILED",
        db.one("SELECT status FROM twin_learning_jobs WHERE user_id=?", uid).get("status"));
  }

  @Test
  void shoppingTwinReceiptCorrectionRemovesOldEvidenceAndReconfirmsOnce() {
    var draft = receipts.scan(uid, null, null, "pepsi-1");
    long id = Db.id(draft, "id");
    var confirmed = receipts.confirm(uid, id);
    assertFalse(twin.preferences(uid).isEmpty());
    var reopened = receipts.reopen(uid, id, Db.id(confirmed, "version"));
    assertEquals("REVIEW", reopened.get("status"));
    assertFalse(twin.preferences(uid).stream().anyMatch(p -> Db.id(p, "productId") == 2));
    assertThrows(
        org.springframework.web.server.ResponseStatusException.class,
        () -> receipts.confirm(uid, id, Db.id(draft, "version")));
    assertEquals("REVIEW", receipts.get(uid, id).get("status"));
    assertThrows(
        org.springframework.web.server.ResponseStatusException.class,
        () -> receipts.reopen(uid, id, Db.id(confirmed, "version")));
    receipts.confirm(uid, id);
    long version =
        Db.id(db.one("SELECT version FROM digital_twins WHERE user_id=?", uid), "version");
    receipts.confirm(uid, id);
    assertEquals(
        version,
        Db.id(db.one("SELECT version FROM digital_twins WHERE user_id=?", uid), "version"));
    assertEquals(
        1,
        Db.id(
            twin.preferences(uid).stream()
                .filter(p -> Db.id(p, "productId") == 2)
                .findFirst()
                .orElseThrow(),
            "observationCount"));
  }

  @Test
  void shoppingTwinExpiredExecutionRecoveryPreservesAnotherActiveLease() {
    long run = db.insert("INSERT INTO catalog_crawls(source_id) VALUES('csv')");
    long abandoned =
        db.insert("INSERT INTO catalog_crawl_executions(crawl_id,source_id) VALUES(?,'csv')", run);
    db.update(
        "INSERT INTO catalog_crawl_leases(source_id,owner,expires_at)"
            + " VALUES('csv','old',CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND) ON DUPLICATE KEY UPDATE"
            + " expires_at=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND");
    long activeRun = db.insert("INSERT INTO catalog_crawls(source_id) VALUES('json')");
    long active =
        db.insert(
            "INSERT INTO catalog_crawl_executions(crawl_id,source_id) VALUES(?,'json')", activeRun);
    db.update(
        "INSERT INTO catalog_crawl_leases(source_id,owner,expires_at)"
            + " VALUES('json','active',CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE) ON DUPLICATE KEY"
            + " UPDATE expires_at=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE");
    try {
      crawls.recoverAbandonedExecutions();
      assertEquals(
          "CANCELLED",
          db.one("SELECT stop_reason FROM catalog_crawl_executions WHERE id=?", abandoned)
              .get("stopReason"));
      assertNull(
          db.one("SELECT finished_at FROM catalog_crawl_executions WHERE id=?", active)
              .get("finishedAt"));
    } finally {
      db.update("DELETE FROM catalog_crawl_leases WHERE source_id IN ('csv','json')");
    }
  }
}
