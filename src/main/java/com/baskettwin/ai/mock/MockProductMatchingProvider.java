package com.baskettwin.ai.mock;

import com.baskettwin.ai.contract.*;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.product.ProductNormalizer;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.ai-provider", havingValue = "mock", matchIfMissing = true)
public class MockProductMatchingProvider implements ProductMatchingProvider {
  public ProductMatch match(MatchingInput in) {
    var allowed =
        in.candidates().stream()
            .filter(c -> !c.rejected())
            .filter(
                c ->
                    in.brandHint() == null
                        || in.brandHint().isBlank()
                        || ProductNormalizer.normalize(c.brand())
                            .equals(ProductNormalizer.normalize(in.brandHint())))
            .filter(
                c ->
                    in.dietaryConstraints().stream()
                        .allMatch(t -> Arrays.asList(c.dietaryTags().split(",")).contains(t)))
            .sorted(
                Comparator.<Candidate>comparingDouble(c -> score(c, in))
                    .reversed()
                    .thenComparingLong(Candidate::productId))
            .toList();
    if (allowed.isEmpty())
      return new ProductMatch(
          null,
          List.of(),
          "UNRESOLVED",
          "No product meets these requirements. Please edit or confirm a compatible product.",
          Metadata.mock("MockProductMatchingProvider", 0, null));
    var c = allowed.getFirst();
    boolean explicit =
        Objects.equals(in.explicitProductId(), c.productId()) || c.explicitPreference();
    String reason =
        explicit
            ? "Your explicit product choice."
            : c.observationCount() > 0
                ? "You purchased "
                    + c.name()
                    + " on "
                    + c.observationCount()
                    + " confirmed receipts."
                : "Catalog candidate matching your requirements. Please confirm this choice.";
    return new ProductMatch(
        c,
        allowed.subList(1, Math.min(allowed.size(), 6)),
        explicit ? "EXPLICIT" : c.observationCount() > 0 ? "PURCHASE_HISTORY" : "CATALOG",
        reason,
        new Metadata(
            explicit
                ? 1
                : c.observationCount() > 0 ? Math.min(.95, .5 + c.observationCount() * .08) : .5,
            "MockProductMatchingProvider",
            true,
            c.receiptIds(),
            true,
            "REVIEW_REQUIRED",
            null));
  }

  private double score(Candidate c, MatchingInput in) {
    return (Objects.equals(in.explicitProductId(), c.productId()) ? 100000 : 0)
        + (c.explicitPreference() ? 10000 : 0)
        + c.historyScore() * 10
        + (ProductNormalizer.normalize(in.intent()).equals(ProductNormalizer.normalize(c.name()))
            ? 100
            : 0);
  }
}
