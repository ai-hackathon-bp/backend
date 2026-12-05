package com.baskettwin.ai.contract;

import com.baskettwin.ai.dto.AiModels.*;

public interface ShoppingListExtractionProvider {
  ShoppingExtraction extract(ExtractionInput input);
}
