package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;

import com.baskettwin.pricing.BasketCalculator;
import com.baskettwin.pricing.BasketCalculator.Offer;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BasketCalculatorTest {
  @ParameterizedTest
  @CsvSource({
    "1,KG,500,G,1,2",
    "1500,ML,1,L,1,2",
    "10,PIECE,10,PIECE,1,1",
    "11,PIECE,10,PIECE,1,2",
    "2,PIECE,1500,ML,1,2",
    "7,PIECE,330,ML,6,2",
    "2,L,330,ML,6,2",
    "0.75,KG,500,G,1,2"
  })
  void roundsUpWholePackages(
      String q, String unit, String amount, String packageUnit, int multipack, int expected) {
    assertEquals(
        expected,
        BasketCalculator.packages(
            new BigDecimal(q), unit, new BigDecimal(amount), packageUnit, multipack));
  }

  @Test
  void rejectsIncompatibleDimensions() {
    assertThrows(
        IllegalArgumentException.class,
        () -> BasketCalculator.packages(BigDecimal.ONE, "KG", BigDecimal.ONE, "L", 1));
  }

  @Test
  void rejectsZeroQuantities() {
    assertThrows(
        IllegalArgumentException.class,
        () -> BasketCalculator.packages(BigDecimal.ZERO, "PIECE", BigDecimal.ONE, "PIECE", 1));
  }

  private Offer offer(
      boolean membership, String condition, String scope, Instant end, Instant observed) {
    var now = Instant.parse("2026-01-01T12:00:00Z");
    return new Offer(
        new BigDecimal("595"),
        new BigDecimal("50"),
        observed,
        now.minusSeconds(3600),
        end,
        membership,
        condition,
        scope,
        "UNKNOWN",
        false);
  }

  @Test
  void includesDepositsWithoutFloatingPoint() {
    var now = Instant.parse("2026-01-01T12:00:00Z");
    assertEquals(
        new BigDecimal("1290.00"),
        BasketCalculator.lineTotal(
            offer(false, "", "PHYSICAL_STORE", now.plusSeconds(3600), now), 2));
  }

  @Test
  void excludesUnmetConditionalAndOnlinePrices() {
    var now = Instant.parse("2026-01-01T12:00:00Z");
    assertFalse(
        BasketCalculator.eligible(
            offer(true, "", "PHYSICAL_STORE", now.plusSeconds(3600), now), now));
    assertFalse(
        BasketCalculator.eligible(
            offer(false, "Buy 3", "PHYSICAL_STORE", now.plusSeconds(3600), now), now));
    assertFalse(
        BasketCalculator.eligible(
            offer(false, "", "ONLINE_STORE", now.plusSeconds(3600), now), now));
  }

  @Test
  void excludesExpiredAndFutureOffersAndSeparatesStaleness() {
    var now = Instant.parse("2026-01-01T12:00:00Z");
    assertFalse(BasketCalculator.eligible(offer(false, "", "PHYSICAL_STORE", now, now), now));
    var stale =
        offer(false, "", "PHYSICAL_STORE", now.plusSeconds(3600), now.minusSeconds(49 * 3600));
    assertTrue(BasketCalculator.eligible(stale, now));
    assertFalse(BasketCalculator.fresh(stale, now, 48));
    assertFalse(
        BasketCalculator.fresh(
            offer(false, "", "PHYSICAL_STORE", now.plusSeconds(3600), now.plusSeconds(3600)),
            now,
            48));
  }

  @Test
  void haversineDistanceIsStraightLine() {
    assertEquals(0, BasketCalculator.distance(47.5, 19, 47.5, 19), .00001);
    assertEquals(111.195, BasketCalculator.distance(0, 0, 1, 0), .1);
  }
}
