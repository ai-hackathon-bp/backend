package com.baskettwin.ai.ollama;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.baskettwin.common.Db;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class SubstitutionSemanticsTest {
  @Test
  void batchesUniqueIntentProductPairsAndBoundsModelCalls() {
    Db db = mock(Db.class);
    ModelClient client = mock(ModelClient.class);
    var provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(client);
    when(client.provider()).thenReturn("test");
    var json = new ObjectMapper();
    var service = new SubstitutionSemantics(db, provider, json);
    when(client.chat(anyString(), any(), isNull(), any()))
        .thenAnswer(
            inv -> {
              var input = (List<Map<String, Object>>) inv.getArgument(1);
              var out = json.createObjectNode();
              for (var p : input)
                out.putObject(p.get("key").toString())
                    .put("compatible", "yes")
                    .put("reason", "Compatible supplied type");
              return out;
            });
    var product =
        Map.<String, Object>of(
            "id",
            1L,
            "name",
            "Milk",
            "brand",
            "Brand",
            "packageAmount",
            1,
            "packageUnit",
            "L",
            "multipack",
            1,
            "dietaryTags",
            "");
    var item =
        Map.<String, Object>of("intent", "milk", "rawText", "milk", "dietaryConstraints", "");
    var pairs = new ArrayList<SubstitutionSemantics.Pair>();
    for (int i = 0; i < 80; i++) {
      var pair = new SubstitutionSemantics.Pair("key" + i, item, product, product, true);
      pairs.add(pair);
      pairs.add(pair);
    }
    var result = service.evaluate(1, 2, 3, pairs, true);
    assertEquals(48, result.size());
    verify(client, times(2)).chat(anyString(), any(), isNull(), any());
    clearInvocations(client);
    service.evaluate(1, 2, 3, pairs, false);
    verifyNoInteractions(client);
  }

  @Test
  void referenceDietaryLabelsDoNotBecomeRequestRequirements() {
    Db db = mock(Db.class);
    ModelClient client = mock(ModelClient.class);
    var provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(client);
    when(client.provider()).thenReturn("test");
    var json = new ObjectMapper();
    var service = new SubstitutionSemantics(db, provider, json);
    var reference =
        Map.<String, Object>of(
            "id",
            1L,
            "name",
            "Gluten-free frankfurter",
            "brand",
            "Brand",
            "packageAmount",
            500,
            "packageUnit",
            "G",
            "multipack",
            1,
            "dietaryTags",
            "gluten-free,lactose-free");
    var candidate = new HashMap<>(reference);
    candidate.put("id", 2L);
    candidate.put("name", "Ordinary frankfurter");
    candidate.put("dietaryTags", "");
    var broad =
        Map.<String, Object>of(
            "rawText", "virsli", "intent", "frankfurter", "dietaryConstraints", "");
    var explicit =
        Map.<String, Object>of(
            "rawText",
            "gluténmentes virsli",
            "intent",
            "frankfurter",
            "dietaryConstraints",
            "gluten-free");
    when(client.chat(anyString(), any(), isNull(), any()))
        .thenAnswer(
            inv -> {
              var input = (List<Map<String, Object>>) inv.getArgument(1);
              assertEquals("", input.get(0).get("hardDietary"));
              assertEquals("gluten-free", input.get(1).get("hardDietary"));
              var soft = (Map<String, Object>) input.get(0).get("softPreferenceReference");
              assertEquals("gluten-free,lactose-free", soft.get("dietary"));
              assertTrue(
                  ((String) inv.getArgument(0))
                      .contains("SOFT preferences, never additional requirements"));
              return json.readTree(
                  "{\"p0\":{\"compatible\":\"yes\",\"reason\":\"Ordinary"
                      + " frankfurter\"},\"p1\":{\"compatible\":\"no\",\"reason\":\"Explicit"
                      + " dietary requirement\"}}");
            });
    var result =
        service.evaluate(
            1,
            2,
            3,
            List.of(
                new SubstitutionSemantics.Pair("broad", broad, reference, candidate, true),
                new SubstitutionSemantics.Pair("explicit", explicit, reference, candidate, true)),
            true);
    assertTrue(result.get("broad").compatible());
    assertFalse(result.get("explicit").compatible());
  }

  @Test
  void keyIgnoresPricesButIncludesOwnerTwinAndCatalog() {
    var provider = mock(ObjectProvider.class);
    var service = new SubstitutionSemantics(mock(Db.class), provider, new ObjectMapper());
    var item = Map.<String, Object>of("intent", "milk", "rawText", "milk", "productId", 1L);
    var p = new HashMap<String, Object>(Map.of("id", 2L, "identityVersion", 1));
    String k = service.key(1, 2, 3, item, null, p, "");
    p.put("price", 999);
    assertEquals(k, service.key(1, 2, 3, item, null, p, ""));
    assertNotEquals(k, service.key(2, 2, 3, item, null, p, ""));
    assertNotEquals(k, service.key(1, 3, 3, item, null, p, ""));
    assertNotEquals(k, service.key(1, 2, 4, item, null, p, ""));
  }
}
