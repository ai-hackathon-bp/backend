package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baskettwin.ingestion.PriceImportService;
import com.baskettwin.ingestion.adapter.GVHArfigyeloAdapter;
import com.baskettwin.ingestion.live.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;

class GVHAdapterTest {
  final ObjectMapper json = new ObjectMapper();
  final RetailHttp http = mock(RetailHttp.class);
  final LiveCatalog catalog = mock(LiveCatalog.class);
  final PriceImportService importer = mock(PriceImportService.class);

  GVHArfigyeloAdapter adapter(String snapshot) throws Exception {
    reset(http, catalog, importer);
    var config = new LiveSettings();
    config.enabled = true;
    config.sources = "gvh";
    config.maxProducts = 2;
    config.maxStores = 2;
    config.maxPages = 1;
    config.latitude = 47.4979;
    config.longitude = 19.0402;
    config.radius = 5;
    when(http.json(anyString()))
        .thenAnswer(
            call -> {
              String url = call.getArgument(0);
              String data;
              if (url.endsWith("/chain-stores"))
                data = "{\"chainStores\":[{\"uuid\":\"chain\",\"name\":\"Real chain\"}]}";
              else if (url.endsWith("/shops"))
                data =
                    "{\"shops\":[{\"uuid\":\"a\",\"chainStoreUuid\":\"chain\",\"location\":{\"latitude\":47.4979,\"longitude\":19.0402}},{\"uuid\":\"b\",\"chainStoreUuid\":\"chain\",\"location\":{\"latitude\":47.498,\"longitude\":19.0402}}]}";
              else if (url.endsWith("/categories"))
                data =
                    "{\"categories\":[{\"id\":1,\"path\":\"/tej/uht_28\",\"categoryNodes\":[]}]}";
              else if (url.contains("/products-by-category/"))
                data =
                    "{\"products\":[{\"id\":\"5991234567890\",\"name\":\"Milk\",\"returnFee\":50}],\"count\":1}";
              else data = snapshot;
              return json.readTree(data);
            });
    when(catalog.store(any(), anyString()))
        .thenAnswer(
            call ->
                call.<com.fasterxml.jackson.databind.JsonNode>getArgument(0)
                        .path("uuid")
                        .asText()
                        .equals("a")
                    ? 7L
                    : 8L);
    when(catalog.product(any())).thenReturn(42L);
    when(importer.reconcileSnapshot(anyString(), anyLong(), anyList(), anyList(), any()))
        .thenReturn(new PriceImportService.ImportResult(2, 0, List.of()));
    return new GVHArfigyeloAdapter(http, catalog, importer, config);
  }

  @Test
  void malformedSnapshotsNeverReachCurrentOfferReconciliation() throws Exception {
    for (String snapshot :
        List.of(
            "{\"shops\":[{\"shopUuid\":\"a\",\"prices\":null}]}",
            "{\"shops\":[{\"shopUuid\":\"a\"}]}",
            "{\"shops\":[{\"prices\":[]}]}",
            "{\"shops\":[{\"shopUuid\":\"a\",\"prices\":[{\"type\":\"NORMAL\",\"amount\":\"unknown\"}]}]}",
            "{\"shops\":[{\"shopUuid\":\"a\",\"prices\":[{\"type\":\"NEW_TYPE\",\"amount\":100}]}]}")) {
      var source = adapter(snapshot);
      assertThrows(IllegalStateException.class, () -> source.sync(true));
      verifyNoInteractions(importer);
    }
  }

  @Test
  void explicitlyEmptySnapshotCanWithdrawOffers() throws Exception {
    adapter("{\"shops\":[]}").sync(true);
    verify(importer)
        .reconcileSnapshot(eq("gvh"), eq(42L), eq(List.of(7L, 8L)), eq(List.of()), any());
  }

  @Test
  void exactShopPricesDepositAndLoyaltyArePreserved() throws Exception {
    adapter(
            "{\"shops\":[{\"shopUuid\":\"a\",\"prices\":[{\"type\":\"NORMAL\",\"amount\":249}]},{\"shopUuid\":\"b\",\"prices\":[{\"type\":\"NORMAL\",\"amount\":399},{\"type\":\"LOYALTY\",\"amount\":299}]}]}")
        .sync(true);
    verify(importer)
        .reconcileSnapshot(
            eq("gvh"),
            eq(42L),
            eq(List.of(7L, 8L)),
            argThat(
                rows ->
                    rows.size() == 3
                        && rows.get(0).get("storeId").equals("7")
                        && rows.get(0).get("amount").equals("249")
                        && rows.get(1).get("storeId").equals("8")
                        && rows.get(1).get("amount").equals("399")
                        && rows.get(2).get("membershipRequired").equals("true")
                        && rows.stream()
                            .allMatch(
                                row ->
                                    row.get("deposit").equals("50")
                                        && row.get("availability").equals("UNKNOWN"))),
            any());
  }

  @Test
  void mergedSourceAliasesReconcileAsOneCompleteSnapshot() throws Exception {
    var source =
        adapter(
            "{\"shops\":[{\"shopUuid\":\"a\",\"prices\":[{\"type\":\"NORMAL\",\"amount\":249}]}]}");
    when(catalog.gvhSkus(42L))
        .thenReturn(List.of(new LiveCatalog.GvhSku("alias-not-in-sample", "0")));
    source.sync(true);
    verify(importer, times(1))
        .reconcileSnapshot(
            eq("gvh"),
            eq(42L),
            eq(List.of(7L, 8L)),
            argThat(
                rows ->
                    rows.size() == 2
                        && !rows.get(0).get("externalId").equals(rows.get(1).get("externalId"))),
            any());
    verify(http).json(contains("/product/alias-not-in-sample/shop/"));
  }
}
