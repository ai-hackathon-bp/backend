package com.baskettwin.ai.contract;

import com.baskettwin.ai.dto.AiModels.*;

public interface PreferenceInferenceProvider {
  java.util.List<InferredPreference> infer(java.util.List<Observation> observations);
}
