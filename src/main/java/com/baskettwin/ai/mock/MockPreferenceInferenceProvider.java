package com.baskettwin.ai.mock;

import com.baskettwin.ai.contract.*;
import com.baskettwin.ai.dto.AiModels.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.ai-provider", havingValue = "mock", matchIfMissing = true)
public class MockPreferenceInferenceProvider implements PreferenceInferenceProvider {
  public List<InferredPreference> infer(List<Observation> observations) {
    return observations.stream()
        .map(
            o ->
                new InferredPreference(
                    o.productId(),
                    o.category(),
                    o.count() + .1 * o.recencyScore(),
                    o.count(),
                    new Metadata(
                        Math.min(.95, .4 + .1 * o.count()),
                        "MockPreferenceInferenceProvider",
                        true,
                        o.receiptIds(),
                        true,
                        "CONFIRMED_EVIDENCE",
                        "Confidence is an uncalibrated heuristic.")))
        .toList();
  }
}
