package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.PriceImportService;
import com.baskettwin.ingestion.live.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;

class ShopQuoteRefreshTest {
  @Test
  void oneFailedProductDoesNotPreventOtherIntentionsReceivingQuotes() throws Exception {
    var db = mock(Db.class);
    var http = mock(RetailHttp.class);
    var importer = mock(PriceImportService.class);
    var settings = new LiveSettings();
    settings.enabled = true;
    settings.catalog = true;
    settings.sources = "gvh";
    when(db.rows(startsWith("SELECT external_id,store_id")))
        .thenReturn(List.of(Map.of("externalId", "shop", "storeId", 7L)));
    when(db.rows(startsWith("SELECT external_id,raw_data"), anyLong()))
        .thenAnswer(
            call ->
                List.of(
                    Map.of(
                        "externalId",
                        call.<Long>getArgument(1) == 1L ? "failed" : "good",
                        "rawData",
                        "{}")));
    when(http.interactiveJson(contains("/failed/"), anyLong()))
        .thenThrow(new IllegalStateException("Unavailable source product"));
    when(http.interactiveJson(contains("/good/"), anyLong()))
        .thenReturn(new ObjectMapper().readTree("{\"shops\":[]}"));
    when(importer.reconcileSnapshot(anyString(), anyLong(), anyList(), anyList(), any()))
        .thenReturn(new PriceImportService.ImportResult(0, 0, List.of()));
    var warnings =
        new ShopQuoteRefresh(db, http, importer, settings, new ObjectMapper())
            .refresh(List.of(1L, 2L), List.of(7L));
    assertEquals(1, warnings.size());
    verify(importer).reconcileSnapshot(eq("gvh"), eq(2L), eq(List.of(7L)), eq(List.of()), any());
    verify(importer, never()).reconcileSnapshot(eq("gvh"), eq(1L), anyList(), anyList(), any());
  }

  @Test
  void sourceChainMetadataOnlyNarrowsQueriesAndDoesNotInventPhysicalPrices() throws Exception {
    var db = mock(Db.class);
    var http = mock(RetailHttp.class);
    var importer = mock(PriceImportService.class);
    var settings = new LiveSettings();
    settings.enabled = true;
    settings.catalog = true;
    settings.sources = "gvh";
    when(db.rows(startsWith("SELECT external_id,store_id")))
        .thenReturn(List.of(Map.of("externalId", "spar-shop", "storeId", 7L, "chain", "SPAR")));
    when(db.rows(startsWith("SELECT external_id,raw_data"), anyLong()))
        .thenAnswer(
            call ->
                List.of(
                    Map.of(
                        "externalId",
                        "product-" + call.getArgument(1),
                        "rawData",
                        "{\"pricesOfChainStores\":[{\"name\":\""
                            + (call.<Long>getArgument(1) == 1L ? "Auchan" : "Spar")
                            + "\"}]}")));
    when(http.interactiveJson(contains("product-2"), anyLong()))
        .thenReturn(new ObjectMapper().readTree("{\"shops\":[]}"));
    when(importer.reconcileSnapshot(anyString(), anyLong(), anyList(), anyList(), any()))
        .thenReturn(new PriceImportService.ImportResult(0, 0, List.of()));
    assertTrue(
        new ShopQuoteRefresh(db, http, importer, settings, new ObjectMapper())
            .refresh(List.of(1L, 2L), List.of(7L))
            .isEmpty());
    verify(http, never()).interactiveJson(contains("product-1"), anyLong());
    verify(importer).reconcileSnapshot(eq("gvh"), eq(2L), eq(List.of(7L)), eq(List.of()), any());
  }

  @Test
  void mergedAliasesOnlyRequestTheirOwnApplicableChains() throws Exception {
    var db = mock(Db.class);
    var http = mock(RetailHttp.class);
    var importer = mock(PriceImportService.class);
    var settings = new LiveSettings();
    settings.enabled = true;
    settings.catalog = true;
    settings.sources = "gvh";
    when(db.rows(startsWith("SELECT external_id,store_id")))
        .thenReturn(List.of(Map.of("externalId", "spar-shop", "storeId", 7L, "chain", "SPAR")));
    when(db.rows(startsWith("SELECT external_id,raw_data"), anyLong()))
        .thenReturn(
            List.of(
                Map.of(
                    "externalId",
                    "auchan-only",
                    "rawData",
                    "{\"pricesOfChainStores\":[{\"name\":\"Auchan\"}]}"),
                Map.of(
                    "externalId",
                    "spar-only",
                    "rawData",
                    "{\"pricesOfChainStores\":[{\"name\":\"Spar\"}]}")));
    when(http.interactiveJson(contains("auchan-only"), anyLong()))
        .thenThrow(new IllegalStateException("No price in unrelated retailer"));
    when(http.interactiveJson(contains("spar-only"), anyLong()))
        .thenReturn(
            new ObjectMapper()
                .readTree(
                    "{\"shops\":[{\"shopUuid\":\"spar-shop\",\"prices\":[{\"type\":\"NORMAL\",\"amount\":759}]}]}"));
    when(importer.reconcileSnapshot(anyString(), anyLong(), anyList(), anyList(), any()))
        .thenReturn(new PriceImportService.ImportResult(1, 0, List.of()));
    assertTrue(
        new ShopQuoteRefresh(db, http, importer, settings, new ObjectMapper())
            .refresh(List.of(1L), List.of(7L))
            .isEmpty());
    verify(http, never()).interactiveJson(contains("auchan-only"), anyLong());
    verify(importer)
        .reconcileSnapshot(
            eq("gvh"),
            eq(1L),
            eq(List.of(7L)),
            argThat(rows -> rows.size() == 1 && rows.getFirst().get("amount").equals("759")),
            any());
  }
}
