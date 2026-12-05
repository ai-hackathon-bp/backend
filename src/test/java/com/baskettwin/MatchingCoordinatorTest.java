package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.baskettwin.ai.contract.ProductMatchingProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.product.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class MatchingCoordinatorTest {
  Candidate product(long id) {
    return new Candidate(
        id,
        "Cola Zero",
        "Brand",
        "cola",
        BigDecimal.ONE,
        "L",
        1,
        "sugar-free",
        2,
        2,
        List.of(7L),
        false,
        false);
  }

  ProductMatch result(Candidate c, List<Long> evidence) {
    return new ProductMatch(
        c,
        List.of(),
        "AI",
        "Confirmed context",
        new Metadata(.8, "test", false, evidence, true, "REVIEW_REQUIRED", null));
  }

  @Test
  void rejectsFabricatedIdsAndUnpricedSelections() {
    var eligibility = mock(ProductEligibilityService.class);
    when(eligibility.offers(anyCollection())).thenReturn(Map.of(1L, Map.of("amount", 499)));
    var model = mock(ProductMatchingProvider.class);
    var input = new MatchingInput("cola", null, List.of(), List.of(product(1)), null);
    var coordinator = new MatchingCoordinator(model, eligibility, new ObjectMapper());
    when(model.match(input)).thenReturn(result(product(999), List.of()));
    assertThrows(RuntimeException.class, () -> coordinator.match(1, 1, input));
    when(model.match(input)).thenReturn(result(product(1), List.of()));
    when(eligibility.offers(anyCollection())).thenReturn(Map.of());
    assertThrows(RuntimeException.class, () -> coordinator.match(1, 1, input));
  }

  @Test
  void semanticCacheIsOwnerVersionScopedWhilePricesRevalidateIndependently() {
    var eligibility = mock(ProductEligibilityService.class);
    when(eligibility.offers(anyCollection())).thenReturn(Map.of(1L, Map.of("amount", 499)));
    when(eligibility.offer(1)).thenReturn(Map.of("amount", 499));
    var model = mock(ProductMatchingProvider.class);
    var input = new MatchingInput("cola", null, List.of(), List.of(product(1)), null);
    when(model.match(input)).thenReturn(result(product(1), List.of(7L)));
    var coordinator = new MatchingCoordinator(model, eligibility, new ObjectMapper());
    coordinator.match(1, 1, input);
    coordinator.match(1, 1, input);
    verify(model, times(1)).match(input);
    coordinator.match(2, 1, input);
    coordinator.match(1, 2, input);
    verify(model, times(3)).match(input);
    when(eligibility.offers(anyCollection())).thenReturn(Map.of(1L, Map.of("amount", 599)));
    coordinator.match(1, 2, input);
    verify(model, times(3)).match(input);
    when(eligibility.offers(anyCollection())).thenReturn(Map.of());
    assertThrows(RuntimeException.class, () -> coordinator.match(1, 2, input));
  }

  @Test
  void refusesOtherUsersEvidenceAndExplicitZeroMismatch() {
    var eligibility = mock(ProductEligibilityService.class);
    when(eligibility.offers(anyCollection())).thenReturn(Map.of(1L, Map.of("amount", 499)));
    var model = mock(ProductMatchingProvider.class);
    var in = new MatchingInput("cola", null, List.of(), List.of(product(1)), null);
    when(model.match(in)).thenReturn(result(product(1), List.of(999L)));
    assertThrows(
        RuntimeException.class,
        () -> new MatchingCoordinator(model, eligibility, new ObjectMapper()).match(1, 1, in));
    var regular =
        new Candidate(
            2,
            "Cola Original",
            "Brand",
            "cola",
            BigDecimal.ONE,
            "L",
            1,
            "",
            100,
            100,
            List.of(7L),
            false,
            false);
    assertFalse(
        com.baskettwin.ai.rules.CatalogMatchingRules.eligible(
            regular, new MatchingInput("cola zero", null, List.of(), List.of(regular), null)));
  }
}
