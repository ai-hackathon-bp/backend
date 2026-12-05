package com.baskettwin.ai.ollama;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;

class OpenRouterClientTest {
  final ObjectMapper json = new ObjectMapper();
  final AtomicReference<JsonNode> sent = new AtomicReference<>();
  HttpServer server;
  OpenRouterClient client;
  int status = 200;
  String response;

  @BeforeEach
  void setup() throws Exception {
    response = reply("{\"productId\":\"42\"}", "stop");
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/chat",
        exchange -> {
          assertEquals(
              "Bearer test-server-secret", exchange.getRequestHeaders().getFirst("Authorization"));
          sent.set(json.readTree(exchange.getRequestBody()));
          if (status == 302) exchange.getResponseHeaders().set("Location", "/unexpected");
          byte[] body = response.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status, body.length);
          try (var out = exchange.getResponseBody()) {
            out.write(body);
          }
        });
    server.start();
    client =
        new OpenRouterClient(
            json,
            "test-server-secret",
            "deepseek/deepseek-v4.1-flash",
            5,
            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/chat"));
  }

  @AfterEach
  void cleanup() {
    client.stop();
    server.stop(0);
  }

  String reply(String content, String reason) throws Exception {
    return json.writeValueAsString(
        Map.of(
            "choices",
            List.of(Map.of("finish_reason", reason, "message", Map.of("content", content)))));
  }

  JsonNode call(byte[] image) {
    return client.chat(
        "Choose one product",
        Map.of("preferences", List.of(42)),
        image,
        AiJson.object("productId", AiJson.enumeration("0", "42")));
  }

  @Test
  void sendsStrictSchemaAndOwnerContextToRequestedModel() {
    assertEquals("42", call(null).path("productId").asText());
    assertEquals("deepseek/deepseek-v4.1-flash", sent.get().path("model").asText());
    assertTrue(sent.get().path("response_format").path("json_schema").path("strict").asBoolean());
    assertTrue(sent.get().path("provider").path("require_parameters").asBoolean());
    assertEquals("deny", sent.get().path("provider").path("data_collection").asText());
    assertFalse(sent.get().has("tools"));
    assertFalse(sent.get().toString().contains("test-server-secret"));
    assertTrue(client.remote());
    assertEquals("openrouter/deepseek/deepseek-v4.1-flash", client.provider());
  }

  @Test
  void imagesAreReencodedAsJpegDataNotPublicUrls() throws Exception {
    var png = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "png", png);
    call(png.toByteArray());
    String url =
        sent.get()
            .path("messages")
            .path(1)
            .path("content")
            .path(1)
            .path("image_url")
            .path("url")
            .asText();
    assertTrue(url.startsWith("data:image/jpeg;base64,"));
    byte[] bytes = Base64.getDecoder().decode(url.split(",", 2)[1]);
    assertEquals((byte) 0xff, bytes[0]);
    assertEquals((byte) 0xd8, bytes[1]);
  }

  @Test
  void unknownCandidateAndExtraFieldsAreRejected() throws Exception {
    response = reply("{\"productId\":\"99\"}", "stop");
    assertThrows(ResponseStatusException.class, () -> call(null));
    response = reply("{\"productId\":\"42\",\"extra\":true}", "stop");
    assertThrows(ResponseStatusException.class, () -> call(null));
    response = reply("{}", "stop");
    assertThrows(ResponseStatusException.class, () -> call(null));
  }

  @Test
  void partialAndMalformedJsonDoNotBecomeMatches() throws Exception {
    response = reply("{\"productId\":\"42\"}", "length");
    assertThrows(ResponseStatusException.class, () -> call(null));
    response = reply("{\"productId\":\"42\"} trailing", "stop");
    assertThrows(ResponseStatusException.class, () -> call(null));
  }

  @Test
  void upstreamErrorsDoNotExposeSecretOrRequestBody() {
    status = 401;
    response = "test-server-secret private image and preference data";
    var e = assertThrows(ResponseStatusException.class, () -> call(null));
    assertEquals(503, e.getStatusCode().value());
    assertFalse(e.toString().contains("test-server-secret"));
    status = 429;
    assertEquals(
        429, assertThrows(ResponseStatusException.class, () -> call(null)).getStatusCode().value());
  }

  @Test
  void oversizedAndRedirectResponsesAreRejected() {
    response = " ".repeat(131073);
    assertThrows(ResponseStatusException.class, () -> call(null));
    status = 302;
    response = "redirect";
    assertThrows(ResponseStatusException.class, () -> call(null));
  }

  @Test
  void missingCloudKeyFailsConfiguration() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new OpenRouterClient(json, "", "deepseek/deepseek-v4.1-flash", 90));
  }
}
