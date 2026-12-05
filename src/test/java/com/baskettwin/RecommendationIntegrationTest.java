package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;

import com.baskettwin.common.Db;
import com.baskettwin.product.*;
import com.baskettwin.shopping.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
    properties = {
      "app.demo=false",
      "app.ai-provider=mock",
      "app.sync-enabled=false",
      "app.live.catalog=false",
      "app.baskets.planning-estimates=true",
      "app.upload-directory=/tmp/recommend-test-uploads"
    })
@Testcontainers
class RecommendationIntegrationTest {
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
  @Autowired com.baskettwin.pricing.PlanningPriceModel planning;
  @Autowired com.baskettwin.ingestion.PriceImportService imports;

  @Test
  void duplicateRetailerReferencesRetainConflictingDepositEvidence() {
    long p = product("Deposit fixture tej", "milk");
    db.update("UPDATE retail_listings SET deposit=0 WHERE product_id=?", p);
    db.update(
        "INSERT INTO"
            + " retail_listings(source_id,external_id,name,product_id,amount,deposit,price_type,price_scope,source_url,valid_from,valid_until)"
            + " VALUES('json',?,'Deposit fixture"
            + " tej',?,999,50,'REGULAR','ONLINE_STORE','https://example.invalid/fixture',CURRENT_TIMESTAMP(6)-INTERVAL"
            + " 1 HOUR,CURRENT_TIMESTAMP(6)+INTERVAL 1 DAY)",
        UUID.randomUUID().toString(),
        p);
    var context = planning.load(List.of(p));
    assertEquals(
        1,
        context.references().get(p).size(),
        "Retailer must contribute once, not once per listing");
    var price =
        planning.estimate(
            db.one("SELECT * FROM products WHERE id=?", p),
            Map.of(),
            context,
            java.time.Instant.now());
    assertTrue(price.depositUnconfirmed());
    assertEquals(
        context.references(), planning.load(List.of(p)).references(), "Stable reference selection");
  }

  long product(String name, String category) {
    db.update("INSERT IGNORE INTO brands(name) VALUES('Recommendation fixture')");
    db.update("INSERT IGNORE INTO product_categories(id,name) VALUES(?,?)", category, category);
    long id =
        db.insert(
            "INSERT INTO products(brand_id,category_id,name,package_amount,package_unit,synthetic)"
                + " VALUES((SELECT id FROM brands WHERE name='Recommendation"
                + " fixture'),?,?,1,'PIECE',TRUE)",
            category,
            name);
    db.update(
        "INSERT INTO"
            + " retail_listings(source_id,external_id,name,product_id,amount,price_type,price_scope,source_url,valid_from,valid_until)"
            + " VALUES('json',?,?,?,999,'REGULAR','ONLINE_STORE','https://example.invalid/fixture',CURRENT_TIMESTAMP(6)-INTERVAL"
            + " 1 HOUR,CURRENT_TIMESTAMP(6)+INTERVAL 1 DAY)",
        UUID.randomUUID().toString(),
        name,
        id);
    return id;
  }

  @Test
  @SuppressWarnings("unchecked")
  void originalSixItemsResolveAndPlanningNeverInventsObservedPrices() {
    long user =
        db.insert(
            "INSERT INTO users(email,password_hash,display_name) VALUES(?,'test','Fixture')",
            UUID.randomUUID() + "@example.invalid");
    db.update("INSERT INTO user_settings(user_id) VALUES(?)", user);
    db.update("INSERT INTO digital_twins(user_id) VALUES(?)", user);
    long shop =
        db.insert(
            "INSERT INTO stores(name,address,latitude,longitude,synthetic) VALUES('Planning"
                + " store','Fixture',45.123,19,TRUE)");
    long list =
        db.insert(
            "INSERT INTO shopping_lists(user_id,title,status) VALUES(?,'Six items','REVIEW')",
            user);
    String[] requests = {"tej", "virsli", "keménysajt", "szaloncukor", "tejföl", "felvágott"};
    String[] names = {
      "Fixture tej",
      "Fixture virsli",
      "Fixture kemény sajt",
      "Fixture szaloncukor",
      "Fixture tejföl",
      "Fixture szeletelt sonka"
    };
    for (int i = 0; i < requests.length; i++) {
      String category = ProductNormalizer.category(requests[i]);
      product(names[i], category);
      db.update(
          "INSERT INTO"
              + " shopping_list_items(list_id,raw_text,intent,category_id,quantity,unit,confirmed)"
              + " VALUES(?,?,?,?,1,'PIECE',TRUE)",
          list,
          requests[i],
          requests[i],
          category);
    }
    product("Fixture félkemény trappista sajt", "cheese");
    product("Szaloncukor akasztó 100 db", "candy");
    var resolved = shopping.resolve(user, list);
    var items = (List<Map<String, Object>>) resolved.get("items");
    assertEquals(6, items.size());
    for (var item : items) {
      assertNotNull(item.get("productId"), item.get("rawText").toString());
      for (var p : (List<Map<String, Object>>) item.get("alternatives"))
        assertTrue(
            ProductIntent.compatible(
                Db.str(item, "rawText"), Db.str(p, "name"), Db.str(p, "categoryId")));
    }
    long before = Db.id(db.one("SELECT COUNT(*) n FROM price_observations"), "n");
    var result = compare.create(user, list, 45.123, 19, .1);
    var baskets = (List<Map<String, Object>>) result.get("baskets");
    assertEquals(1, baskets.size());
    var basket = baskets.getFirst();
    assertEquals("ESTIMATED_COMPLETE", basket.get("coverage"));
    assertEquals(6L, Db.id(basket, "planningEstimateItems"));
    assertEquals(6L, Db.id(basket, "assortmentUnconfirmedItems"));
    assertTrue(Db.bool(basket, "depositUnconfirmed"));
    assertNull(basket.get("savings"));
    for (var line : (List<Map<String, Object>>) basket.get("lines")) {
      assertTrue(Db.bool(line, "assortmentUnconfirmed"));
      assertNull(line.get("listingEvidenceId"));
      assertEquals(List.of(), line.get("evidenceIds"));
      assertFalse(((List<?>) line.get("referenceOfferKeys")).isEmpty());
      assertTrue(Db.money(line, "priceLow").compareTo(Db.money(line, "lineTotal")) <= 0);
      assertTrue(Db.money(line, "priceHigh").compareTo(Db.money(line, "lineTotal")) >= 0);
    }
    assertEquals(before, Db.id(db.one("SELECT COUNT(*) n FROM price_observations"), "n"));
    var again = compare.get(user, Db.id(result, "id"));
    assertEquals(
        basket.get("total"),
        ((List<Map<String, Object>>) again.get("baskets")).getFirst().get("total"));
    // A verified, compatible alternative outranks the default product's planning estimate.
    long verified = product("Other fixture tej", "milk");
    var now = java.time.Instant.now();
    assertTrue(
        imports
            .importRows(
                "json",
                List.of(
                    Map.ofEntries(
                        Map.entry("externalId", UUID.randomUUID().toString()),
                        Map.entry("productId", "" + verified),
                        Map.entry("storeId", "" + shop),
                        Map.entry("amount", "899"),
                        Map.entry("deposit", "0"),
                        Map.entry("currency", "HUF"),
                        Map.entry("scope", "PHYSICAL_STORE"),
                        Map.entry("sourceUrl", "fixture://recommend/price"),
                        Map.entry("quality", "VERIFIED"),
                        Map.entry("synthetic", "true"),
                        Map.entry("observedAt", now.toString()),
                        Map.entry("validFrom", now.minusSeconds(60).toString()),
                        Map.entry("validUntil", now.plusSeconds(86400).toString()))))
            .errors()
            .isEmpty());
    var currentBaskets =
        (List<Map<String, Object>>) compare.get(user, Db.id(result, "id")).get("baskets");
    var milkLine =
        ((List<Map<String, Object>>) currentBaskets.getFirst().get("lines"))
            .stream()
                .filter(l -> Db.id(l, "itemId") == Db.id(items.getFirst(), "id"))
                .findFirst()
                .orElseThrow();
    assertEquals("CURRENT", milkLine.get("priceStatus"));
    assertFalse(Db.bool(milkLine, "planningEstimate"));
    // Fresh reliable absence blocks even a planning fallback.
    long item = Db.id(items.getFirst(), "id"), preferred = Db.id(items.getFirst(), "productId");
    db.update("UPDATE shopping_list_items SET substitution_allowed=FALSE WHERE id=?", item);
    db.update(
        "INSERT INTO"
            + " store_product_presence(product_id,source_id,external_id,store_id,scope,availability,observed_at,valid_until,source_url,reliable)"
            + " VALUES(?,'json',?,?,'PHYSICAL_STORE','CONFIRMED_MISSING',CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6)+INTERVAL"
            + " 1 DAY,'https://example.invalid/absence',TRUE)",
        preferred,
        UUID.randomUUID().toString(),
        shop);
    var blocked = (List<Map<String, Object>>) compare.get(user, Db.id(result, "id")).get("baskets");
    assertNull(blocked.getFirst().get("total"));
    assertEquals("CONFIRMED_MISSING", blocked.getFirst().get("coverage"));
  }
}
