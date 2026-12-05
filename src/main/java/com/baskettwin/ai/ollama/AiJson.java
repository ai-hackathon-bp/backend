package com.baskettwin.ai.ollama;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.*;

final class AiJson {
  private static final ObjectMapper JSON = new ObjectMapper();
  static JsonNode string() { return JSON.valueToTree(Map.of("type", "string")); }
  static JsonNode number() { return JSON.valueToTree(Map.of("type", "number")); }
  static JsonNode enumeration(String... values) { return JSON.valueToTree(Map.of("type", "string", "enum", values)); }
  static JsonNode array(JsonNode items) { return JSON.valueToTree(Map.of("type", "array", "items", items, "maxItems", 50)); }
  static JsonNode object(Object... fields) {
    var props = JSON.createObjectNode();
    for (int i=0; i<fields.length; i+=2) props.set((String) fields[i], (JsonNode) fields[i+1]);
    var schema = JSON.createObjectNode(); schema.put("type", "object"); schema.set("properties", props);
    schema.put("additionalProperties", false); var required = schema.putArray("required"); props.fieldNames().forEachRemaining(required::add);
    return schema;
  }
  static String text(JsonNode n, String key, int max, boolean empty) {
    var v = n.path(key);
    if (!v.isTextual() || v.asText().length() > max || (!empty && v.asText().isBlank())) throw OllamaClient.invalid();
    return v.asText().trim();
  }
  static BigDecimal decimal(JsonNode n, String key, BigDecimal min, BigDecimal max) {
    var v = n.path(key); if (!v.isNumber()) throw OllamaClient.invalid();
    BigDecimal d = v.decimalValue();
    if (d.compareTo(min)<0 || d.compareTo(max)>0 || d.scale()>6) throw OllamaClient.invalid();
    return d;
  }
  static JsonNode items(JsonNode n) {
    var a = n.path("items"); if (!a.isArray() || a.size()>50) throw OllamaClient.invalid(); return a;
  }
}
