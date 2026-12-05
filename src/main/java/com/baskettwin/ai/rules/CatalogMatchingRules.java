package com.baskettwin.ai.rules;

import com.baskettwin.ai.contract.*;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.product.ProductNormalizer;
import java.util.*;

public class CatalogMatchingRules implements ProductMatchingProvider {
  public ProductMatch match(MatchingInput in) {
    var allowed =
        in.candidates().stream()
            .filter(c -> eligible(c, in))
            .filter(
                c ->
                    in.brandHint() == null
                        || in.brandHint().isBlank()
                        || brandMatches(c, in.brandHint()))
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
          "No verified priced product found. Please edit the item or refresh prices.",
          new Metadata(0, "CatalogMatchingRules", false, List.of(), true, "REVIEW_REQUIRED", null));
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
            "CatalogMatchingRules",
            false,
            c.receiptIds(),
            true,
            "REVIEW_REQUIRED",
            null));
  }

  public static boolean eligible(Candidate c, MatchingInput in) {
    String request = ProductNormalizer.normalize(in.description() + " " + in.intent());
    boolean zero = request.matches(".*\\b(zero|cukormentes|sugar free)\\b.*");
    return com.baskettwin.product.ProductIntent.compatible(
            in.description() + " " + in.intent(), c.name(), c.category())
        && (!zero
            || c.dietaryTags().contains("sugar-free")
            || ProductNormalizer.normalize(c.name())
                .matches(".*\\b(zero|cukormentes|sugar free)\\b.*"))
        && !c.rejected()
        && (in.brandHint() == null || in.brandHint().isBlank() || brandMatches(c, in.brandHint()))
        && in.dietaryConstraints().stream()
            .allMatch(t -> Arrays.asList(c.dietaryTags().split(",")).contains(t));
  }

  private static boolean brandMatches(Candidate c, String hint) {
    String brand = ProductNormalizer.normalize(c.brand()),
        requested = ProductNormalizer.normalize(hint);
    if (brand.equals(requested)) return true;
    // GVH omits a brand field. A literal whole-word name match is reviewable evidence;
    // it does not invent brand metadata or relax a known conflicting brand.
    return c.brand().equals("Not specified by source")
        && (" " + ProductNormalizer.normalize(c.name()) + " ").contains(" " + requested + " ");
  }

  private double score(Candidate c, MatchingInput in) {
    return (Objects.equals(in.explicitProductId(), c.productId()) ? 100000 : 0)
        + (c.explicitPreference() ? 10000 : 0)
        + c.historyScore() * 10
        + com.baskettwin.product.ProductIntent.relevance(
            in.description() + " " + in.intent(), c.name(), c.category())
        + (ProductNormalizer.normalize(in.intent()).equals(ProductNormalizer.normalize(c.name()))
            ? 100
            : 0);
  }
}
