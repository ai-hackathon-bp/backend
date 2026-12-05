package com.baskettwin.ai.mock;

import com.baskettwin.ai.contract.*;
import com.baskettwin.ai.dto.AiModels.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.ai-provider", havingValue = "mock", matchIfMissing = true)
public class MockShoppingRecommendationProvider implements ShoppingRecommendationProvider {
  public Recommendation recommend(RecommendationInput in) {
    return new Recommendation(
        in.completeBaskets() > 0
            ? "Compare complete priced baskets. Stock is not verified."
            : "No complete priced basket is available. Review unknown prices before shopping.",
        Metadata.mock(
            "MockShoppingRecommendationProvider",
            1,
            "Prices and savings are calculated by Java, not AI."));
  }
}
