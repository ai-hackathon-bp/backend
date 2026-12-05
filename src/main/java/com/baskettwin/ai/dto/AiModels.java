package com.baskettwin.ai.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class AiModels {
  private AiModels() {}

  public record Metadata(
      double confidence,
      String provider,
      boolean mocked,
      List<Long> evidenceReceiptIds,
      boolean humanCorrectionSupported,
      String status,
      String warning) {
    public static Metadata mock(String provider, double confidence, String warning) {
      return new Metadata(confidence, provider, true, List.of(), true, "REVIEW_REQUIRED", warning);
    }
  }

  public record ExtractionInput(String fixture, String manualText, String fileHash, byte[] image) {
    public ExtractionInput(String fixture, String manualText, String fileHash) {
      this(fixture, manualText, fileHash, null);
    }

    @Override
    public String toString() {
      return "ExtractionInput[private input]";
    }
  }

  public record Intention(
      String rawText,
      String normalizedIntent,
      String category,
      BigDecimal quantity,
      String unit,
      String brandHint,
      String packageSizeHint,
      List<String> dietaryConstraints,
      double confidence,
      boolean confirmed) {}

  public record ShoppingExtraction(List<Intention> items, Metadata metadata) {}

  public record ReceiptLine(
      String rawDescription,
      String normalizedDescription,
      Long productId,
      BigDecimal quantity,
      BigDecimal unitPrice,
      BigDecimal lineTotal,
      String barcode,
      double confidence) {}

  public record ReceiptExtraction(
      String storeName,
      Long storeId,
      Instant purchasedAt,
      String currency,
      BigDecimal total,
      List<ReceiptLine> items,
      Metadata metadata) {}

  public record Candidate(
      long productId,
      String name,
      String brand,
      String category,
      BigDecimal packageAmount,
      String packageUnit,
      int multipack,
      String dietaryTags,
      double historyScore,
      int observationCount,
      List<Long> receiptIds,
      boolean explicitPreference,
      boolean rejected,
      boolean packageKnown,
      Map<String, Object> currentOffer) {
    public Candidate(
        long productId,
        String name,
        String brand,
        String category,
        BigDecimal packageAmount,
        String packageUnit,
        int multipack,
        String dietaryTags,
        double historyScore,
        int observationCount,
        List<Long> receiptIds,
        boolean explicitPreference,
        boolean rejected,
        boolean packageKnown) {
      this(
          productId,
          name,
          brand,
          category,
          packageAmount,
          packageUnit,
          multipack,
          dietaryTags,
          historyScore,
          observationCount,
          receiptIds,
          explicitPreference,
          rejected,
          packageKnown,
          null);
    }

    public Candidate withOffer(Map<String, Object> offer) {
      return new Candidate(
          productId,
          name,
          brand,
          category,
          packageAmount,
          packageUnit,
          multipack,
          dietaryTags,
          historyScore,
          observationCount,
          receiptIds,
          explicitPreference,
          rejected,
          packageKnown,
          offer);
    }

    public Candidate(
        long productId,
        String name,
        String brand,
        String category,
        BigDecimal packageAmount,
        String packageUnit,
        int multipack,
        String dietaryTags,
        double historyScore,
        int observationCount,
        List<Long> receiptIds,
        boolean explicitPreference,
        boolean rejected) {
      this(
          productId,
          name,
          brand,
          category,
          packageAmount,
          packageUnit,
          multipack,
          dietaryTags,
          historyScore,
          observationCount,
          receiptIds,
          explicitPreference,
          rejected,
          true);
    }
  }

  public record MatchingInput(
      String intent,
      String brandHint,
      List<String> dietaryConstraints,
      List<Candidate> candidates,
      Long explicitProductId,
      String description,
      BigDecimal quantity,
      String unit,
      String packageHint,
      List<Candidate> personalContext) {
    public MatchingInput(
        String intent,
        String brandHint,
        List<String> dietaryConstraints,
        List<Candidate> candidates,
        Long explicitProductId,
        String description) {
      this(
          intent,
          brandHint,
          dietaryConstraints,
          candidates,
          explicitProductId,
          description,
          BigDecimal.ONE,
          "PIECE",
          null,
          List.of());
    }

    public MatchingInput(
        String intent,
        String brandHint,
        List<String> dietaryConstraints,
        List<Candidate> candidates,
        Long explicitProductId) {
      this(intent, brandHint, dietaryConstraints, candidates, explicitProductId, intent);
    }
  }

  public record ProductMatch(
      Candidate preferred,
      List<Candidate> alternatives,
      String matchType,
      String explanation,
      Metadata metadata) {}

  public record Observation(
      long productId, String category, int count, double recencyScore, List<Long> receiptIds) {}

  public record InferredPreference(
      long productId, String category, double score, int count, Metadata metadata) {}

  public record RecommendationInput(
      int completeBaskets, Long cheapestStoreId, BigDecimal savings) {}

  public record Recommendation(String message, Metadata metadata) {}
}
