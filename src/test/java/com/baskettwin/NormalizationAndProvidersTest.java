package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;

import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.ai.mock.*;
import com.baskettwin.ingestion.SourceHttp;
import com.baskettwin.product.ProductNormalizer;
import com.baskettwin.receipt.Reconciliation;
import com.baskettwin.storage.UploadStorage;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class NormalizationAndProvidersTest {
  @Test
  void hungarianAccentsAndDecimalSizes() {
    assertEquals("2 uveg kola", ProductNormalizer.normalize(" 2 üveg KÓLA! "));
    assertEquals("cola", ProductNormalizer.category("kóla"));
    assertEquals(
        new BigDecimal("1.5"),
        ProductNormalizer.packageSize("PEPSI MAX 1,5L").orElseThrow().amount());
    assertEquals(6, ProductNormalizer.packageSize("6 x 330 ml").orElseThrow().multipack());
  }

  @Test
  void arbitraryImagesAreNeverPretendedOcr() {
    var s =
        new MockShoppingListExtractionProvider().extract(new ExtractionInput(null, null, "abc"));
    assertTrue(s.items().isEmpty());
    assertTrue(s.metadata().mocked());
    assertTrue(s.metadata().warning().contains("not interpreted"));
    assertTrue(
        new MockReceiptExtractionProvider()
            .extract(new ExtractionInput(null, null, "abc"))
            .items()
            .isEmpty());
  }

  @Test
  void manualHungarianListPreservesQuantities() {
    var e =
        new MockShoppingListExtractionProvider()
            .extract(new ExtractionInput(null, "2 üveg kóla\n1 liter tej\n10 tojás", null));
    assertEquals(3, e.items().size());
    assertEquals(new BigDecimal("2"), e.items().getFirst().quantity());
    assertEquals("eggs", e.items().get(2).category());
  }

  private Candidate candidate(
      long id, String brand, int count, boolean explicit, boolean rejected, String tags) {
    return new Candidate(
        id,
        brand + " cola",
        brand,
        "cola",
        new BigDecimal("1500"),
        "ML",
        1,
        tags,
        count,
        count,
        List.of(1L),
        explicit,
        rejected);
  }

  @Test
  void hardRequirementsOverrideHistoryAndRejectedChoices() {
    var p = new MockProductMatchingProvider();
    var candidates =
        List.of(
            candidate(1, "Coca-Cola", 20, false, false, ""),
            candidate(2, "Pepsi", 3, false, false, "sugar-free"));
    assertEquals(
        2,
        p.match(new MatchingInput("cola", "Pepsi", List.of(), candidates, null))
            .preferred()
            .productId());
    assertEquals(
        2,
        p.match(new MatchingInput("cola", null, List.of("sugar-free"), candidates, null))
            .preferred()
            .productId());
    assertNull(
        p.match(new MatchingInput("cola", "Coca-Cola", List.of("sugar-free"), candidates, null))
            .preferred());
    assertNull(
        p.match(
                new MatchingInput(
                    "cola",
                    null,
                    List.of(),
                    List.of(candidate(2, "Pepsi", 20, true, true, "")),
                    null))
            .preferred());
  }

  @Test
  void explicitPreferenceOverridesObservedFrequency() {
    var p = new MockProductMatchingProvider();
    assertEquals(
        2,
        p.match(
                new MatchingInput(
                    "cola",
                    null,
                    List.of(),
                    List.of(
                        candidate(1, "Coca-Cola", 20, false, false, ""),
                        candidate(2, "Pepsi", 1, true, false, "")),
                    null))
            .preferred()
            .productId());
  }

  @Test
  void reconciliationDistinguishesSubstitutionUnknownAndUnplanned() {
    assertEquals("EXACT_MATCH", Reconciliation.classify(1L, 1L, "cola", "cola"));
    assertEquals("SUBSTITUTION", Reconciliation.classify(2L, 1L, "cola", "cola"));
    assertEquals("UNKNOWN", Reconciliation.classify(null, 1L, null, "cola"));
    assertEquals("UNPLANNED_PURCHASE", Reconciliation.classify(2L, null, "cola", null));
  }

  @Test
  void rejectsDisguisedFiles() {
    assertThrows(
        IllegalArgumentException.class,
        () -> UploadStorage.detect("<script>bad</script>".getBytes()));
    assertEquals(
        "image/png", UploadStorage.detect(new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10}));
  }

  @Test
  void retryAfterSupportsDateAndSeconds() {
    var now = Instant.parse("2026-01-01T00:00:00Z");
    assertEquals(5000, SourceHttp.retryAfter("5", now));
    assertEquals(60000, SourceHttp.retryAfter("Thu, 01 Jan 2026 00:01:00 GMT", now));
    assertEquals(0, SourceHttp.retryAfter("invalid", now));
  }
}
