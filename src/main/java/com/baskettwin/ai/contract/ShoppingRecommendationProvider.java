package com.baskettwin.ai.contract;

import com.baskettwin.ai.dto.AiModels.*;

public interface ShoppingRecommendationProvider {
  Recommendation recommend(RecommendationInput input);
}
