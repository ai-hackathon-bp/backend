package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;

import com.baskettwin.ingestion.live.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class RetailParserTest {
  final RetailParser parser = new RetailParser(new ObjectMapper());
  final Instant now = Instant.parse("2026-12-05T08:00:00Z");

  String fixture(String name) throws Exception {
    return new String(
        getClass().getResourceAsStream("/retail/" + name + ".html").readAllBytes(),
        StandardCharsets.UTF_8);
  }

  @Test
  void lidlSeparatesLoyaltyFromRegionalRegularOffers() throws Exception {
    var rows = parser.parse("lidl", fixture("lidl"), "https://www.lidl.hu/", now);
    assertTrue(
        rows.stream()
            .anyMatch(
                r ->
                    r.type().equals("LOYALTY")
                        && r.amount().compareTo(new BigDecimal("839")) == 0));
    assertTrue(
        rows.stream()
            .anyMatch(
                r ->
                    !r.type().equals("LOYALTY")
                        && r.amount().compareTo(new BigDecimal("1199")) == 0));
    assertTrue(rows.stream().allMatch(r -> r.scope().equals("PROMOTION_REGION")));
  }

  @Test
  void pennyMinorUnitsAndInclusivePromotionEndArePreserved() throws Exception {
    var rows = parser.parse("penny", fixture("penny"), "https://www.penny.hu/", now);
    assertEquals(2, rows.size());
    assertEquals(new BigDecimal("3499.00"), rows.getFirst().amount());
    assertEquals(Instant.parse("2026-12-09T23:00:00Z"), rows.getFirst().until());
    assertEquals(new BigDecimal("2699.00"), rows.getLast().amount());
    assertEquals("LOYALTY", rows.getLast().type());
  }

  @Test
  void officialWebshopPricesRemainOnlineAndFreshnessIsBounded() throws Exception {
    var auchan =
        parser.parse("auchan", fixture("auchan-item"), "https://auchan.hu/shop/item.p-993824", now);
    var coop =
        parser.parse(
            "coop-online", fixture("coop"), "https://www.cooponline.hu/TOLLE-UHT-TEJ-1-5-1L", now);
    assertEquals(new BigDecimal("305"), auchan.getFirst().amount());
    assertEquals(new BigDecimal("310"), coop.getFirst().amount());
    assertEquals("ONLINE_STORE", coop.getFirst().scope());
    assertEquals(now.plusSeconds(86400), coop.getFirst().until());
  }

  @Test
  void grobyParsesPublicStateWithoutExecutingJavascript() throws Exception {
    var rows = parser.parse("groby", fixture("groby"), "https://www.groby.hu/", now);
    assertEquals(new BigDecimal("2399"), rows.getFirst().amount());
    assertEquals("ONLINE_STORE", rows.getFirst().scope());
    assertTrue(rows.getFirst().url().startsWith("https://www.groby.hu/"));
  }

  @Test
  void missingMarkupDoesNotInventPrices() {
    assertTrue(parser.parse("auchan", "<html>Sign in</html>", "https://auchan.hu", now).isEmpty());
  }

  @Test
  void robotsPathWildcardsAndSpecificAllowAreRespected() {
    String rules =
        "User-agent: *\n"
            + "Disallow: /private/*\n"
            + "Allow: /private/public$\n\n"
            + "User-agent: SomeOtherBot\n"
            + "Disallow: /";
    assertFalse(RetailHttp.allowed(rules, "/private/item"));
    assertTrue(RetailHttp.allowed(rules, "/private/public"));
    assertFalse(RetailHttp.allowed(rules, "/private/public-more"));
    assertTrue(RetailHttp.allowed(rules, "/products"));
  }

  @Test
  void publishedDatesUseBudapestDayBoundaries() {
    assertEquals(Instant.parse("2026-06-05T22:00:00Z"), RetailParser.date("2026-06-05", now, true));
  }

  @Test
  void looseGoodsUseProportionalWeightRatherThanRoundingUp() {
    var multiplier =
        com.baskettwin.pricing.BasketCalculator.quantityMultiplier(
            new BigDecimal("0.5"), "KG", BigDecimal.ONE, "KG", 1, true);
    assertEquals(0, multiplier.compareTo(new BigDecimal("0.5")));
    var offer =
        new com.baskettwin.pricing.BasketCalculator.Offer(
            new BigDecimal("673"),
            BigDecimal.ZERO,
            now,
            now,
            now.plusSeconds(3600),
            false,
            "",
            "PHYSICAL_STORE",
            "UNKNOWN",
            true);
    assertEquals(
        new BigDecimal("336.50"),
        com.baskettwin.pricing.BasketCalculator.lineTotal(offer, multiplier));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            com.baskettwin.pricing.BasketCalculator.quantityMultiplier(
                BigDecimal.ONE, "PIECE", BigDecimal.ONE, "KG", 1, true));
  }
}
