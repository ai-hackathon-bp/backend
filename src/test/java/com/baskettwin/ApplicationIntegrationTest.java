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
  void completeBasketRankingNeverRewardsMissingPrices() {
    var l = list();
    var c = compare.create(uid, Db.id(l, "id"), 47.4979, 19.0402, 3);
    var b = baskets(c);
    assertEquals(new BigDecimal("3690.00"), c.get("bestTotal"));
    assertEquals(new BigDecimal("600.00"), c.get("savings"));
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
    assertEquals("CONFIRMED_MISSING", missing.get("coverage"));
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
    assertEquals(0, ((Number) b.get("pricedItems")).intValue());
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
                .content("{\"confirmed\":true}"))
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
    var match =
        new com.baskettwin.ai.rules.CatalogMatchingRules()
            .match(
                new com.baskettwin.ai.dto.AiModels.MatchingInput(
                    "milk", "Actual", List.of(), catalog.candidates(uid, "milk", "milk"), null));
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
}
