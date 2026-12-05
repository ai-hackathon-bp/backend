package com.baskettwin.ai.ollama;

import static org.junit.jupiter.api.Assertions.*;

import com.baskettwin.ai.dto.AiModels.*;
import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.*;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;

class OllamaProvidersTest {
  HttpServer server;
  ObjectMapper json = new ObjectMapper();
  OllamaClient client;
  String answer = "{}";
  int status = 200;
  JsonNode request;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/chat",
        x -> {
          request = json.readTree(x.getRequestBody());
          byte[] out =
              json.writeValueAsBytes(Map.of("done", true, "message", Map.of("content", answer)));
          x.sendResponseHeaders(status, out.length);
          x.getResponseBody().write(out);
          x.close();
        });
    server.start();
    client =
        new OllamaClient(
            json, "http://127.0.0.1:" + server.getAddress().getPort(), "test-local", 5);
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  byte[] image() throws Exception {
    var b = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(2000, 1000, BufferedImage.TYPE_INT_RGB), "png", b);
    return b.toByteArray();
  }

  @Test
  void actualPixelsOverrideFixtureAndAreResized() throws Exception {
    answer = "{\"items\":[{\"rawText\":\"2 L tej\",\"quantity\":2,\"unit\":\"PIECE\"}]}";
    var r =
        new OllamaShoppingExtraction(client)
            .extract(new ExtractionInput("shopping-list", null, "private-hash", image()));
    assertFalse(r.metadata().mocked());
    assertEquals("milk", r.items().getFirst().category());
    assertEquals(new BigDecimal("2"), r.items().getFirst().quantity());
    assertFalse(r.items().getFirst().confirmed());
    assertEquals("L", r.items().getFirst().unit());
    var forwarded =
        Base64.getDecoder().decode(request.path("messages").get(1).path("images").get(0).asText());
    assertEquals(1280, ImageIO.read(new ByteArrayInputStream(forwarded)).getWidth());
    assertFalse(request.toString().contains("private-hash"));
  }

  @Test
  void explicitExamplesStaySyntheticButManualTextUsesLocalInference() {
    var provider = new OllamaShoppingExtraction(client);
    assertTrue(
        provider.extract(new ExtractionInput("shopping-list", null, null)).metadata().mocked());
    assertNull(request);
    answer =
        "{\"items\":[{\"rawText\":\"fél kg"
            + " kenyér\",\"searchTerm\":\"kenyér\",\"quantity\":0.5,\"unit\":\"KG\"}]}";
    var result = provider.extract(new ExtractionInput(null, "fél kg kenyér", null));
    assertFalse(result.metadata().mocked());
    assertEquals(new BigDecimal("0.5"), result.items().getFirst().quantity());
    assertNotNull(request);
  }

  @Test
  void badImageRejectedBeforeInference() {
    var e =
        assertThrows(
            ResponseStatusException.class, () -> PrivateImage.encode(new byte[] {1, 2, 3}));
    assertEquals(400, e.getStatusCode().value());
    assertNull(request);
  }

  @Test
  void invalidAmountsAndIncompleteSchemaRejected() throws Exception {
    answer = "{\"items\":[{\"rawText\":\"milk\",\"quantity\":-2,\"unit\":\"L\"}]}";
    byte[] b = image();
    assertEquals(
        502,
        assertThrows(
                ResponseStatusException.class,
                () ->
                    new OllamaShoppingExtraction(client)
                        .extract(new ExtractionInput(null, null, null, b)))
            .getStatusCode()
            .value());
    answer = "{\"notItems\":[]}";
    assertThrows(
        ResponseStatusException.class,
        () ->
            new OllamaShoppingExtraction(client).extract(new ExtractionInput(null, null, null, b)));
  }

  @Test
  void unavailableModelIsNotMockSuccess() throws Exception {
    status = 503;
    byte[] b = image();
    assertEquals(
        503,
        assertThrows(
                ResponseStatusException.class,
                () ->
                    new OllamaShoppingExtraction(client)
                        .extract(new ExtractionInput(null, null, null, b)))
            .getStatusCode()
            .value());
  }

  @Test
  void malformedModelJsonIsRecoverable() throws Exception {
    answer = "not-json";
    byte[] b = image();
    assertThrows(
        ResponseStatusException.class,
        () ->
            new OllamaShoppingExtraction(client).extract(new ExtractionInput(null, null, null, b)));
  }

  @Test
  void receiptDoesNotInventCatalogIdsAndPreservesCopiedAmounts() throws Exception {
    answer =
        "{\"storeName\":\"Test"
            + " Shop\",\"date\":\"2026-12-01\",\"currency\":\"HUF\",\"total\":599,\"items\":[{\"rawDescription\":\"PEPSI"
            + " MAX\",\"quantity\":1,\"unitPrice\":599,\"lineTotal\":599}]}";
    var r =
        new OllamaReceiptExtraction(client).extract(new ExtractionInput(null, null, null, image()));
    assertFalse(r.metadata().mocked());
    assertNull(r.storeId());
    assertNull(r.items().getFirst().productId());
    assertEquals(new BigDecimal("599"), r.total());
  }

  @Test
  void unsupportedCurrencyRejected() throws Exception {
    answer = "{\"currency\":\"EUR\"}";
    byte[] b = image();
    assertEquals(
        422,
        assertThrows(
                ResponseStatusException.class,
                () ->
                    new OllamaReceiptExtraction(client)
                        .extract(new ExtractionInput(null, null, null, b)))
            .getStatusCode()
            .value());
  }

  @Test
  void longIntentIsBoundedAndOriginalTextRetained() throws Exception {
    String raw = "unrecognized ".repeat(12);
    answer =
        json.writeValueAsString(
            Map.of("items", List.of(Map.of("rawText", raw, "quantity", 1, "unit", "PIECE"))));
    var r =
        new OllamaShoppingExtraction(client)
            .extract(new ExtractionInput(null, null, null, image()));
    assertEquals(100, r.items().getFirst().normalizedIntent().length());
    assertEquals(raw.trim(), r.items().getFirst().rawText());
  }

  @Test
  void datesOutsideStorageAndBusinessRangeRequireCorrection() throws Exception {
    for (String date : List.of("0001-01-01", "2099-12-01")) {
      answer =
          json.writeValueAsString(
              Map.of(
                  "storeName",
                  "Test",
                  "date",
                  date,
                  "currency",
                  "HUF",
                  "total",
                  0,
                  "items",
                  List.of()));
      var r =
          new OllamaReceiptExtraction(client)
              .extract(new ExtractionInput(null, null, null, image()));
      assertTrue(r.metadata().warning().contains("placeholder"));
      assertTrue(r.purchasedAt().isAfter(java.time.Instant.now().minusSeconds(10)));
    }
  }

  Candidate candidate(long id, boolean rejected, String tags, int observations) {
    return new Candidate(
        id,
        "Milk " + id,
        "Brand",
        "milk",
        BigDecimal.ONE,
        "L",
        1,
        tags,
        observations,
        observations,
        List.of(),
        false,
        rejected);
  }

  @Test
  void modelCannotBypassRejectionDietaryOrExplicitChoice() {
    var p = new OllamaProductMatching(client);
    var in =
        new MatchingInput(
            "milk",
            null,
            List.of("lactose-free"),
            List.of(
                candidate(1, true, "lactose-free", 0),
                candidate(2, false, "", 0),
                candidate(3, false, "lactose-free", 0)),
            3L);
    assertEquals(3L, p.match(in).preferred().productId());
    assertNull(request);
  }

  @Test
  void realEvidenceReachesModelAndUnknownIdsAreRejected() {
    var p = new OllamaProductMatching(client);
    answer = "{\"productId\":\"1\"}";
    assertEquals(
        "LOCAL_AI_PERSONALIZED",
        p.match(
                new MatchingInput(
                    "milk",
                    null,
                    List.of(),
                    List.of(candidate(1, false, "", 3), candidate(2, false, "", 0)),
                    null))
            .matchType());
    assertTrue(
        request.path("messages").get(1).path("content").asText().contains("thisUsersPreferences"));
    answer = "{\"productId\":\"99999\"}";
    assertThrows(
        ResponseStatusException.class,
        () ->
            p.match(
                new MatchingInput(
                    "milk",
                    null,
                    List.of(),
                    List.of(candidate(1, false, "", 0), candidate(2, false, "", 0)),
                    null)));
  }

  @Test
  void canonicalExactMatchAndFullDescriptionAreBothPreserved() {
    var in =
        new MatchingInput(
            "Milk 2",
            null,
            List.of(),
            List.of(candidate(1, false, "", 0), candidate(2, false, "", 0)),
            null,
            "Milk 2 brand requested 2 L");
    assertEquals(
        2L, new com.baskettwin.ai.rules.CatalogMatchingRules().match(in).preferred().productId());
    answer = "{\"productId\":\"2\"}";
    new OllamaProductMatching(client).match(in);
    assertTrue(
        request
            .path("messages")
            .get(1)
            .path("content")
            .asText()
            .contains("Milk 2 brand requested 2 L"));
  }

  @Test
  void packageSizeBeforePieceCountIsNotTotalRequestedVolume() throws Exception {
    answer = "{\"items\":[{\"rawText\":\"1 L tej 2 db\",\"quantity\":2,\"unit\":\"PIECE\"}]}";
    var r =
        new OllamaShoppingExtraction(client)
            .extract(new ExtractionInput(null, null, null, image()));
    assertEquals(new BigDecimal("2"), r.items().getFirst().quantity());
    assertEquals("PIECE", r.items().getFirst().unit());
  }
}
