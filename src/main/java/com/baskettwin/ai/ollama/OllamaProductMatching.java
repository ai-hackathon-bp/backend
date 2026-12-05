package com.baskettwin.ai.ollama;

import com.baskettwin.ai.contract.ProductMatchingProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.ai.rules.CatalogMatchingRules;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.ai-provider", havingValue = "ollama")
public class OllamaProductMatching implements ProductMatchingProvider {
  private final OllamaClient client;
  private final CatalogMatchingRules rules = new CatalogMatchingRules();
  public OllamaProductMatching(OllamaClient client) { this.client = client; }
  public ProductMatch match(MatchingInput in) {
    var ranked = rules.match(in);
    // Explicit choices, observed preferences and hard constraints outrank model suggestions.
    if (ranked.preferred() == null || !"CATALOG".equals(ranked.matchType()) || ranked.alternatives().isEmpty()) return ranked;
    var allowed = new ArrayList<Candidate>(); allowed.add(ranked.preferred()); allowed.addAll(ranked.alternatives());
    var ids = new ArrayList<String>(); ids.add("0"); allowed.forEach(c -> ids.add(Long.toString(c.productId())));
    var schema = AiJson.object("productId", AiJson.enumeration(ids.toArray(String[]::new)));
    var result = client.chat("Choose the best matching grocery catalog product for the shopping intention. Only select a supplied productId. Respect the product type, requested package and description. Return 0 if no product fits. Do not invent a product.",
        Map.of("intention", in.intent(), "description", Objects.toString(in.description(), in.intent()), "candidates", allowed.stream().map(c -> Map.of("productId", Long.toString(c.productId()), "name", c.name(), "brand", c.brand(), "packageAmount", c.packageAmount(), "packageUnit", c.packageUnit())).toList()), null, schema);
    String id = AiJson.text(result, "productId", 20, false);
    if (!ids.contains(id)) throw OllamaClient.invalid();
    var selected = allowed.stream().filter(c -> Long.toString(c.productId()).equals(id)).findFirst().orElse(null);
    return new ProductMatch(selected, allowed.stream().filter(c -> c != selected).toList(), selected == null ? "UNRESOLVED" : "LOCAL_AI",
        selected == null ? "No confident catalog match. Please choose a product." : "Suggested by the local AI from compatible catalog products. Please review.",
        new Metadata(selected == null ? 0 : .5, client.provider(), false, List.of(), true, "REVIEW_REQUIRED", "Confidence is an uncalibrated heuristic."));
  }
}
