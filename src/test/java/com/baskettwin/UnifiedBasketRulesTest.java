package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;

import com.baskettwin.pricing.*;
import com.baskettwin.product.*;
import com.baskettwin.shopping.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class UnifiedBasketRulesTest {
  static Map<String, Object> product(
      long id, String name, String brand, String category, String amount, String unit) {
    var p = new HashMap<String, Object>();
    p.put("id", id);
    p.put("name", name);
    p.put("brand", brand);
    p.put("categoryId", category);
    p.put("packageAmount", new BigDecimal(amount));
    p.put("packageUnit", unit);
    p.put("multipack", 1);
    p.put("packageKnown", true);
    p.put("catalogActive", true);
    p.put("variableWeight", false);
    p.put("dietaryTags", ProductNormalizer.dietaryTags(name));
    return p;
  }

  static Map<String, Object> item(String raw, String category) {
    var i = new HashMap<String, Object>();
    i.put("id", 1L);
    i.put("intent", raw);
    i.put("rawText", raw);
    i.put("categoryId", category);
    i.put("quantity", BigDecimal.ONE);
    i.put("unit", "PIECE");
    i.put("dietaryConstraints", "");
    return i;
  }

  @Test
  void exactIdentityNormalizesUnitsButNotBrandsVariantsOrPacks() {
    var a = product(1, "Mizo UHT tej 2.8% 1 L", "Mizo", "milk", "1", "L");
    var b = product(2, "Mizo UHT tej 2.8% 1000 ml", "Mizo", "milk", "1000", "ML");
    assertEquals(ProductIdentity.key(a), ProductIdentity.key(b));
    b.put("brand", "Pilos");
    assertNotEquals(ProductIdentity.key(a), ProductIdentity.key(b));
    b.put("brand", "Mizo");
    b.put("name", "Mizo UHT tej 1.5% 1 L");
    assertNotEquals(ProductIdentity.key(a), ProductIdentity.key(b));
    b.put("name", a.get("name"));
    b.put("multipack", 6);
    assertNotEquals(ProductIdentity.key(a), ProductIdentity.key(b));
    b.put("brand", "Not specified by source");
    assertNull(ProductIdentity.key(b));
    b.put("brand", "Mizo");
    b.put("name", "Mizo UHT tej vagy kakaos tej 1L");
    assertNull(ProductIdentity.key(b));
    assertFalse(ProductIdentity.gtinCompatible(b, b));
  }

  @Test
  void onlyChecksumValidGtinIsNormalized() {
    assertEquals("05901234123457", ProductIdentity.verifiedGtin("5901234123457"));
    assertNull(ProductIdentity.verifiedGtin("5901234123458"));
    assertNull(ProductIdentity.verifiedGtin("123456789"));
    assertNull(ProductIdentity.verifiedGtin("2189560000007"));
    assertNull(ProductIdentity.verifiedGtin("02189560000007"));
    assertNull(ProductIdentity.verifiedGtin("20000004"));
    assertNull(ProductIdentity.verifiedGtin("00000020000004"));
  }

  @Test
  void milkSubstitutionKeepsTypeAndExplicitRequirementsHard() {
    var usual = product(1, "Mizo UHT tej 2.8% 1 L", "Mizo", "milk", "1", "L");
    var p = product(2, "Pilos UHT tej 2.8% 1 L", "Pilos", "milk", "1", "L");
    var i = item("tej", "milk");
    assertEquals(75, SubstitutionRules.match(i, usual, p, "").score());
    var chocolate = product(3, "milk chocolate 1 L", "Sweet", "milk", "1", "L");
    assertNull(SubstitutionRules.match(i, usual, chocolate, ""));
    assertNull(
        SubstitutionRules.match(
            i, usual, product(4, "almond milk 1 L", "Nut", "milk", "1", "L"), ""));
    i.put("rawText", "2.8% tej");
    assertNull(
        SubstitutionRules.match(
            i, usual, product(5, "Pilos UHT tej 1.5% 1 L", "Pilos", "milk", "1", "L"), ""));
    assertNull(SubstitutionRules.match(i, usual, p, "lactose-free"));
    i.put("substitutionAllowed", false);
    assertNull(SubstitutionRules.match(i, usual, p, ""));
    assertEquals(100, SubstitutionRules.match(i, usual, usual, "").score());
  }

  @Test
  void frankfurterCategoryCannotMakeWienerCoffeeACompatibleSubstitute() {
    var request = item("virsli", "frankfurter");
    var usual = product(1, "Sága virsli 500 g", "Sága", "frankfurter", "500", "G");
    for (String name :
        List.of(
            "Gala Wiener Extra kávé 250 g", "Salzer Wiener Kaffee 1000 g", "Wiener coffee 500 g")) {
      var coffee = product(2, name, "Coffee brand", "frankfurter", "500", "G");
      assertNull(SubstitutionRules.match(request, usual, coffee, ""), name);
      assertNull(SubstitutionRules.match(request, coffee, coffee, ""), name);
    }
    var sausage = product(3, "Pikok Wiener virsli 500 g", "Pikok", "frankfurter", "500", "G");
    assertEquals(75, SubstitutionRules.match(request, usual, sausage, "").score());
  }

  @Test
  void explicitBrandIsStrictUntilUserAllowsSubstitution() {
    var a = product(1, "Mizo tej 1 L", "Mizo", "milk", "1", "L");
    var b = product(2, "Pilos tej 1 L", "Pilos", "milk", "1", "L");
    var i = item("Mizo tej", "milk");
    i.put("brandHint", "Mizo");
    assertNull(SubstitutionRules.match(i, a, b, ""));
    i.put("substitutionAllowed", true);
    assertNotNull(SubstitutionRules.match(i, a, b, ""));
  }

  @Test
  void broadCategoryCannotReplaceAppleWithBananaOrCherryWithLemon() {
    var apple = product(1, "apple 1kg", "Fruit", "fruit", "1", "KG");
    assertNull(
        SubstitutionRules.match(
            item("apple", "fruit"),
            apple,
            product(2, "banana 1kg", "Fruit", "fruit", "1", "KG"),
            ""));
    var cherry = product(3, "Pepsi cherry cola 1L", "Pepsi", "cola", "1", "L");
    assertNull(
        SubstitutionRules.match(
            item("cherry cola", "cola"),
            cherry,
            product(4, "Coca-Cola lemon 1L", "Coca-Cola", "cola", "1", "L"),
            ""));
  }

  static Map<String, Object> observation(long id, long shop, String amount, Instant time) {
    var o = new HashMap<String, Object>();
    o.put("id", id);
    o.put("productId", 1L);
    o.put("storeId", shop);
    o.put("chainId", 1L);
    o.put("amount", new BigDecimal(amount));
    o.put("deposit", BigDecimal.ZERO);
    o.put("currency", "HUF");
    o.put("priceScope", "PHYSICAL_STORE");
    o.put("priceType", "REGULAR");
    o.put("quality", "VERIFIED");
    o.put("sourceId", "test");
    o.put("sourceUrl", "https://example.test/price");
    o.put("availability", "UNKNOWN");
    o.put("observedAt", time);
    o.put("validFrom", time.minusSeconds(86400));
    o.put("validUntil", time.plusSeconds(86400));
    return o;
  }

  @Test
  void estimatesRequireIndependentListingAndDeduplicatedEvidence() {
    var estimator = new PriceEstimator();
    var now = Instant.now();
    var p = product(1, "Milk 1L", "Brand", "milk", "1", "L");
    var shop = Map.<String, Object>of("id", 9L, "chainId", 2L);
    var history =
        List.of(
            observation(1, 1, "400", now.minusSeconds(10)),
            observation(2, 2, "500", now.minusSeconds(10)));
    assertNull(estimator.quote(p, shop, history, null, now, Map.of()));
    var presence =
        Map.<String, Object>of(
            "observedAt", now, "validUntil", now.plusSeconds(3600), "availability", "UNKNOWN");
    var q = estimator.quote(p, shop, history, presence, now, Map.of());
    assertEquals("ESTIMATED", q.status());
    assertEquals(new BigDecimal("450.00"), q.amount());
    assertEquals("MARKET_EXACT_PRODUCT", q.method());
    assertNull(
        estimator.quote(
            p, shop, List.of(history.getFirst(), history.getFirst()), presence, now, Map.of()));
    assertFalse(
        PriceEstimator.validListing(
            Map.of("observedAt", now.plusSeconds(3600), "validUntil", now.plusSeconds(7200)), now));
  }

  @Test
  void physicalPricePrecedesChainAndConditionalPricesAreExcluded() {
    var e = new PriceEstimator();
    var now = Instant.now();
    var p = product(1, "Milk", "Brand", "milk", "1", "L");
    var shop = Map.<String, Object>of("id", 1L, "chainId", 1L);
    var physical = observation(1, 1, "500", now);
    physical.put("current", true);
    var chain = observation(2, 1, "300", now);
    chain.put("current", true);
    chain.put("chainApplied", true);
    assertEquals(
        new BigDecimal("500"),
        e.quote(p, shop, List.of(physical, chain), null, now, Map.of()).amount());
    physical.put("membershipRequired", true);
    chain.put("conditions", "Buy three");
    assertNull(e.quote(p, shop, List.of(physical, chain), null, now, Map.of()));
  }

  @Test
  void packageRoundingIncludesMultipacks() {
    assertEquals(
        2, BasketCalculator.packages(new BigDecimal("1.5"), "KG", new BigDecimal("750"), "G", 1));
    assertEquals(
        2, BasketCalculator.packages(new BigDecimal("7"), "L", new BigDecimal("1000"), "ML", 6));
    assertEquals(
        2, BasketCalculator.packages(new BigDecimal("7"), "PIECE", new BigDecimal("1"), "L", 6));
  }

  @Test
  void rankingCompleteBasketsFirstAndUsesUncertaintyRange() {
    var verified = basket(1, true, 100, "10000", 0, "10000");
    var estimated = basket(2, true, 75, "1000", 1, "1100");
    var partial = basket(3, false, 50, "200", 0, "200");
    var list = new ArrayList<>(List.of(partial, verified, estimated));
    new BasketRanking().rank(list, "price");
    assertEquals(estimated, list.getFirst());
    assertEquals(partial, list.getLast());
    new BasketRanking().rank(list, "match");
    assertEquals(verified, list.getFirst());
  }

  static Map<String, Object> basket(
      long id, boolean complete, double score, String total, int estimated, String high) {
    var b = new HashMap<String, Object>();
    b.put("store", Map.of("id", id, "distanceKm", 1));
    b.put("complete", complete);
    b.put("compatibilityScore", score);
    b.put("reliabilityScore", estimated > 0 ? .6 : 1);
    b.put("estimatedPriceItems", estimated);
    b.put("total", complete ? new BigDecimal(total) : null);
    b.put("priceHigh", new BigDecimal(high));
    return b;
  }
}
