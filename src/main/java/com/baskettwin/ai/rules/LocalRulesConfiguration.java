package com.baskettwin.ai.rules;

import com.baskettwin.ai.contract.*;
import com.baskettwin.ai.dto.AiModels.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.*;

@Configuration
@ConditionalOnExpression("'${app.ai-provider}' == 'ollama' or '${app.ai-provider}' == 'openrouter'")
public class LocalRulesConfiguration {
  @Bean PreferenceInferenceProvider evidencePreferences() {
    return observations -> observations.stream().map(o -> new InferredPreference(o.productId(), o.category(),
        o.count() + .1 * o.recencyScore(), o.count(), new Metadata(Math.min(.95, .4 + .1 * o.count()),
        "ConfirmedEvidenceRules", false, o.receiptIds(), true, "CONFIRMED_EVIDENCE", "Evidence-based ranking; confidence is a heuristic, not model probability."))).toList();
  }
  @Bean ShoppingRecommendationProvider calculatedRecommendations() {
    return in -> new Recommendation(in.completeBaskets() > 0 ? "Compare complete priced baskets. Stock is not verified." : "No complete priced basket is available. Review unknown prices before shopping.",
        new Metadata(1, "BasketCalculationRules", false, List.of(), true, "CALCULATED", "Prices and savings are calculated by Java, not AI."));
  }
}
