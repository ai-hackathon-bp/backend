package com.baskettwin.ai.ollama;

import com.fasterxml.jackson.databind.JsonNode;

/** Transport boundary shared by validated extraction and personalized matching. */
public interface ModelClient {
  String provider();

  JsonNode chat(String instructions, Object data, byte[] image, JsonNode schema);

  default boolean remote() {
    return false;
  }
}
