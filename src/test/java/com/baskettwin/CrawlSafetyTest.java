package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.live.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class CrawlSafetyTest {
  private Db database() {
    var db = mock(Db.class);
    when(db.update(anyString(), any(Object[].class))).thenReturn(1);
    when(db.insert(anyString(), any(Object[].class))).thenReturn(1L);
    return db;
  }

  @Test
  void accessDenialAndRateLimitingStopTheEntireExecution() throws Exception {
    for (int status : List.of(403, 429)) {
      var db = database();
      var config = new LiveSettings();
      var transport = mock(HttpClient.class);
      var response = mock(HttpResponse.class);
      when(response.statusCode()).thenReturn(status);
      when(response.body()).thenReturn(new ByteArrayInputStream(new byte[0]));
      when(response.headers())
          .thenReturn(HttpHeaders.of(Map.of("Retry-After", List.of("120")), (a, b) -> true));
      when(transport.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
          .thenReturn(response);
      var http = new RetailHttp(new ObjectMapper(), "automated-fixture");
      ReflectionTestUtils.setField(http, "client", transport);
      try (var budget = new CrawlBudget(db, 1, "gvh", config)) {
        var stop =
            assertThrows(
                CrawlBudget.Stop.class, () -> http.text("https://arfigyelo.gvh.hu/api/test"));
        assertEquals(status == 403 ? "SOURCE_BLOCKED" : "RATE_LIMITED", stop.reason);
        budget.stopped(stop.reason);
        verify(transport, times(1))
            .send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
      } finally {
        http.stop();
      }
    }
  }

  @Test
  void depthAndCancellationCannotRunPastBounds() {
    var config = new LiveSettings();
    config.maxDepth = 3;
    try (var budget = new CrawlBudget(database(), 1, "gvh", config)) {
      assertEquals(
          "MAX_DEPTH_REACHED",
          assertThrows(
                  CrawlBudget.Stop.class, () -> budget.page(Map.of("kind", "PRODUCT", "depth", 4)))
              .reason);
      Thread.currentThread().interrupt();
      try {
        assertEquals("CANCELLED", assertThrows(CrawlBudget.Stop.class, CrawlBudget::check).reason);
      } finally {
        Thread.interrupted();
      }
      budget.stopped("CANCELLED");
    }
  }

  @Test
  void executionDeadlineIncludesCooldownAndNetworkWait() throws Exception {
    var config = new LiveSettings();
    config.maxRuntimeSeconds = 1;
    var http = new RetailHttp(new ObjectMapper(), "automated-fixture");
    ReflectionTestUtils.setField(
        http,
        "next",
        new java.util.concurrent.ConcurrentHashMap<>(
            Map.of("arfigyelo.gvh.hu", System.currentTimeMillis() + 60000)));
    try (var budget = new CrawlBudget(database(), 1, "gvh", config)) {
      var stop =
          assertThrows(
              CrawlBudget.Stop.class, () -> http.text("https://arfigyelo.gvh.hu/api/test"));
      assertEquals("MAX_RUNTIME_REACHED", stop.reason);
      budget.stopped(stop.reason);
    } finally {
      http.stop();
    }
  }

  @Test
  void canonicalUrlsPreserveCursorsAndStripTracking() {
    assertEquals(
        "https://www.groby.hu/items?page=2",
        CatalogCrawl.canonicalUrl(
            "https://www.groby.hu/a/../items?page=2&utm_source=test#section"));
  }
}
