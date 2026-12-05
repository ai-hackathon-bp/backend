package com.baskettwin.ai.contract;

import com.baskettwin.ai.dto.AiModels.*;

public interface ReceiptExtractionProvider {
  ReceiptExtraction extract(ExtractionInput input);
}
