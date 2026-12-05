package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baskettwin.ingestion.live.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class RetailPageAdapterTest {
  private LiveSettings settings(String source) {
    var config = new LiveSettings();
    config.enabled = true;
    config.sources = source;
    config.maxProducts = 2;
    config.maxStores = 5;
    config.maxPages = 2;
    config.latitude = 47.4979;
    config.longitude = 19.0402;
    config.radius = 5;
    return config;
  }

  @Test
  void homepageCannotExceedRecordBudget() {
    var http = mock(RetailHttp.class);
    var parser = mock(RetailParser.class);
    var catalog = mock(LiveCatalog.class);
    String url = "https://www.groby.hu/";
    when(http.text(url)).thenReturn("<html></html>");
    var now = Instant.now();
    var rows =
        java.util.stream.IntStream.range(0, 5)
            .mapToObj(
                i ->
                    new LiveCatalog.Listing(
                        "id" + i,
                        "Product " + i,
                        BigDecimal.TEN,
                        "REGULAR",
                        "ONLINE_STORE",
                        "",
                        url,
                        now,
                        now.plusSeconds(86400),
                        ""))
            .toList();
    when(parser.parse(eq("groby"), anyString(), eq(url), any())).thenReturn(rows);
    when(catalog.listing(eq("groby"), any())).thenReturn(true);
    var adapter =
        new RetailPageAdapter(
            "groby", "ONLINE_STORE", List.of(url), http, parser, catalog, settings("groby"));
    assertEquals(2, adapter.sync(false));
    verify(catalog, times(2)).listing(eq("groby"), any());
  }

  @Test
  void leafletDiscoveryExcludesUnrelatedDocumentsAndDeduplicatesLinks() {
    var http = mock(RetailHttp.class);
    var parser = mock(RetailParser.class);
    var catalog = mock(LiveCatalog.class);
    String url = "https://www.spar.hu/",
        leaflet = "https://www.spar.hu/ajanlatok/spar/261203-1-spar-szorolap";
    when(http.text(url))
        .thenReturn(
            "<a href='/privacy.pdf'>Privacy</a><a href='"
                + leaflet
                + "'>SPAR offers</a><a href='"
                + leaflet
                + "'>Again</a>");
    when(parser.parse(eq("spar"), anyString(), eq(url), any())).thenReturn(List.of());
    var adapter =
        new RetailPageAdapter(
            "spar", "DOCUMENT_DISCOVERY", List.of(url), http, parser, catalog, settings("spar"));
    assertEquals(1, adapter.sync(false));
    verify(catalog).document("spar", leaflet, "SPAR offers");
    verifyNoMoreInteractions(catalog);
    assertFalse(RetailPageAdapter.leafletLink("spar", "https://www.spar.hu/content/privacy.pdf"));
  }
}
