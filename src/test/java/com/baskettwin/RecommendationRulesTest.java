package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;

import com.baskettwin.pricing.PlanningPriceModel;
import com.baskettwin.product.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class RecommendationRulesTest {
  @Test
  void explicitSubtypesAndFlavorsRemainRequirements() {
    assertFalse(ProductIntent.compatible("sonka cold-cuts", "Sertéspárizsi 500g", "cold-cuts"));
    assertTrue(ProductIntent.compatible("sonka", "Pulykamellsonka 100g", "cold-cuts"));
    assertFalse(
        ProductIntent.compatible("gouda sajt cheese", "Camembert lágy sajt 200g", "cheese"));
    assertFalse(ProductIntent.compatible("gouda sajt", "Trappista sajt", "cheese"));
    assertTrue(ProductIntent.compatible("gouda sajt", "Gouda sajt 200g", "cheese"));
    assertFalse(
        ProductIntent.compatible(
            "kókuszos szaloncukor candy", "Marcipános szaloncukor 200g", "candy"));
    assertTrue(
        ProductIntent.compatible("kókuszos szaloncukor", "Kókuszos szaloncukor 200g", "candy"));
    assertFalse(ProductIntent.broadRequest("füstölt sajt"));
    assertTrue(ProductIntent.broadRequest("keménysajt"));
  }

  @Test
  void compoundsAndHardTypesArePreserved() {
    for (String q : List.of("keménysajt", "kemény sajt")) {
      assertEquals("cheese", ProductNormalizer.category(q));
      assertTrue(ProductIntent.compatible(q, "Pannónia kemény sajt 200g", "cheese"));
      assertFalse(ProductIntent.compatible(q, "Trappista félkemény sajt 200g", "cheese"));
      assertFalse(ProductIntent.compatible(q, "Camembert lágy sajt 200g", "cheese"));
    }
    assertTrue(ProductIntent.compatible("félkeménysajt", "Trappista félkemény sajt", "cheese"));
    assertFalse(ProductIntent.compatible("félkeménysajt", "Kemény sajt", "cheese"));
  }

  @Test
  void broadRequestsHaveRelatedAlternativesWithoutAccessories() {
    for (String name : List.of("Szeletelt sonka", "Sertéspárizsi", "Mortadella", "Téliszalámi"))
      assertTrue(
          ProductIntent.compatible("felvágott", name, ProductNormalizer.category(name)), name);
    assertFalse(ProductIntent.compatible("felvágott", "Sonkás pizza", "cold-cuts"));
    assertFalse(ProductIntent.compatible("szaloncukor", "Szaloncukor akasztó 100 db", "candy"));
    assertTrue(
        ProductIntent.compatible("szaloncukor", "Bonbonetti szaloncukor válogatás", "candy"));
    assertFalse(ProductIntent.compatible("tejföl", "Főzőtejszín 20%", "cream"));
    assertFalse(ProductIntent.compatible("tej", "Kakaó tej 1L", "milk"));
  }

  @Test
  void sparseAndOutlyingCalibrationCannotCreateExtremeStorePrices() {
    assertEquals(1, PlanningPriceModel.calibratedFactor(List.of(2.0, 2.0)));
    assertTrue(PlanningPriceModel.calibratedFactor(List.of(1.1, 1.1, 1.1)) > 1);
    assertTrue(PlanningPriceModel.calibratedFactor(Collections.nCopies(100, 9.0)) <= 1.35);
    assertTrue(PlanningPriceModel.calibratedFactor(Collections.nCopies(100, .01)) >= .75);
    assertEquals(
        1, PlanningPriceModel.calibratedFactor(List.of(Double.NaN, Double.POSITIVE_INFINITY)));
  }

  @Test
  void privateLabelsStayWithTheirChainEvenWhenLegacyMetadataIsMissing() {
    var p = Map.<String, Object>of("brand", "Not specified by source", "name", "Pilos tej 1L");
    assertFalse(PlanningPriceModel.compatibleChain(p, Map.of("chain", "Spar")));
    assertTrue(PlanningPriceModel.compatibleChain(p, Map.of("chain", "Lidl")));
  }
}
