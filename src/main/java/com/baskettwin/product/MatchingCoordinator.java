package com.baskettwin.product;

import com.baskettwin.ai.contract.ProductMatchingProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.ai.rules.CatalogMatchingRules;
import com.baskettwin.common.Db;
import com.baskettwin.ingestion.live.LiveCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Service
public class MatchingCoordinator {
  private record Cached(ProductMatch value, long expires) {}

  private final Map<String, Cached> cache = new ConcurrentHashMap<>();
  private final ProductMatchingProvider provider;
  private final ProductEligibilityService eligibility;
  private final ObjectMapper json;

  public MatchingCoordinator(
      ProductMatchingProvider provider, ProductEligibilityService eligibility, ObjectMapper json) {
    this.provider = provider;
    this.eligibility = eligibility;
    this.json = json;
  }

  public ProductMatch match(long owner, long version, MatchingInput in) {
    if (in.explicitProductId() == null
        && ProductNormalizer.category(in.intent()).equals("other")
        && in.personalContext().isEmpty()
        && in.candidates().stream()
            .noneMatch(c -> c.explicitPreference() || c.observationCount() > 0)
        && in.intent()
            .toLowerCase(java.util.Locale.ROOT)
            .matches(".*(valami|nasi|reggeli|snack|breakfast|usual).*"))
      return new ProductMatch(
          null,
          List.of(),
          "NEEDS_CLARIFICATION",
          "Which kind of product do you mean? Add a category, brand or product name.",
          new Metadata(0, "Clarification", false, List.of(), true, "REVIEW_REQUIRED", null));
    String key;
    try {
      key =
          LiveCatalog.hash(
              owner
                  + ":"
                  + version
                  + ":"
                  + json.writeValueAsString(
                      List.of(
                          in.intent(),
                          Objects.toString(in.brandHint(), ""),
                          in.dietaryConstraints(),
                          Objects.toString(in.explicitProductId(), ""),
                          in.description(),
                          in.quantity(),
                          in.unit(),
                          Objects.toString(in.packageHint(), ""),
                          in.candidates().stream()
                              .map(
                                  c ->
                                      List.of(
                                          c.productId(),
                                          c.name(),
                                          c.brand(),
                                          c.packageAmount(),
                                          c.packageUnit(),
                                          c.multipack(),
                                          c.dietaryTags(),
                                          c.historyScore(),
                                          c.observationCount(),
                                          c.explicitPreference(),
                                          c.rejected()))
                              .toList(),
                          in.personalContext().stream().map(Candidate::productId).toList())));
    } catch (Exception e) {
      throw new IllegalStateException("Cannot prepare matching context");
    }
    if (cache.size() > 512) cache.clear();
    var cached = cache.get(key);
    var result =
        cached != null && cached.expires() > System.currentTimeMillis()
            ? cached.value()
            : provider.match(in);
    var freshOffers =
        eligibility.offers(in.candidates().stream().map(Candidate::productId).toList());
    var allowed =
        in.candidates().stream()
            .filter(
                c -> CatalogMatchingRules.eligible(c, in) && freshOffers.containsKey(c.productId()))
            .map(Candidate::productId)
            .toList();
    Db.require(
        result.preferred() == null || allowed.contains(result.preferred().productId()),
        "AI selected a product without verified price evidence");
    Db.require(
        result.alternatives().stream().allMatch(c -> allowed.contains(c.productId())),
        "AI alternative is outside eligible candidates");
    var evidence =
        in.personalContext().stream()
            .flatMap(c -> c.receiptIds().stream())
            .collect(java.util.stream.Collectors.toSet());
    in.candidates().forEach(c -> evidence.addAll(c.receiptIds()));
    Db.require(
        evidence.containsAll(result.metadata().evidenceReceiptIds()),
        "AI cited evidence outside this user's context");
    cache.put(key, new Cached(result, System.currentTimeMillis() + 120000));
    return result;
  }
}
