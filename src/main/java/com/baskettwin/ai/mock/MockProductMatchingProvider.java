package com.baskettwin.ai.mock;
import com.baskettwin.ai.contract.ProductMatchingProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.ai.rules.CatalogMatchingRules;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
@Component
@ConditionalOnProperty(name="app.ai-provider", havingValue="mock", matchIfMissing=true)
public class MockProductMatchingProvider implements ProductMatchingProvider {
  private final CatalogMatchingRules rules = new CatalogMatchingRules();
  public ProductMatch match(MatchingInput in) {
    var r = rules.match(in); var m = r.metadata();
    return new ProductMatch(r.preferred(), r.alternatives(), r.matchType(), r.explanation(),
        new Metadata(m.confidence(), "MockProductMatchingProvider", true, m.evidenceReceiptIds(), m.humanCorrectionSupported(), m.status(), m.warning()));
  }
}
