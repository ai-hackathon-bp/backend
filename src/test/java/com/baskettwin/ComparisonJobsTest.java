package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.baskettwin.shopping.*;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;

@Timeout(8)
class ComparisonJobsTest {
  ComparisonService service = mock(ComparisonService.class);
  ShoppingService shopping = mock(ShoppingService.class);
  ComparisonJobs jobs = new ComparisonJobs(service, shopping);
  ShoppingController.Location location = new ShoppingController.Location(47.5, 19.05, 1);
  @AfterEach void close() { jobs.close(); }
  void finished(String id) throws Exception {
    while (jobs.get(1, id).status().equals("RUNNING")) Thread.sleep(10);
  }
  @Test void streamsBeforeCompletionDeduplicatesAndIsolatesOwners() throws Exception {
    var partial = new CountDownLatch(1); var release = new CountDownLatch(1);
    when(service.createProgressive(eq(1L), eq(2L), anyDouble(), anyDouble(), anyDouble(), any()))
        .thenAnswer(call -> {
          Consumer<Map<String, Object>> callback = call.getArgument(5);
          callback.accept(Map.of("baskets", java.util.List.of(Map.of("id", 7))));
          partial.countDown();
          assertTrue(release.await(5, TimeUnit.SECONDS));
          return Map.of("id", 10);
        });
    var first = jobs.start(1, 2, "request-one", location);
    assertTrue(partial.await(2, TimeUnit.SECONDS));
    assertEquals("RUNNING", jobs.get(1, first.id()).status());
    assertNotNull(jobs.get(1, first.id()).result().get("baskets"));
    assertEquals(first.id(), jobs.start(1, 2, "request-one", location).id());
    assertEquals(404, assertThrows(ResponseStatusException.class, () -> jobs.get(9, first.id())).getStatusCode().value());
    assertEquals(409, assertThrows(ResponseStatusException.class, () -> jobs.start(1, 2, "different", location)).getStatusCode().value());
    release.countDown(); finished(first.id());
    assertEquals("COMPLETE", jobs.get(1, first.id()).status());
    assertEquals(10, jobs.get(1, first.id()).result().get("id"));
    verify(service, times(1)).createProgressive(eq(1L), eq(2L), anyDouble(), anyDouble(), anyDouble(), any());
  }
  @Test void failureIsSanitizedAndCanBeRetried() throws Exception {
    when(service.createProgressive(anyLong(), anyLong(), anyDouble(), anyDouble(), anyDouble(), any()))
        .thenThrow(new IllegalStateException("private SQL"));
    var failed = jobs.start(1, 2, "failure-one", location); finished(failed.id());
    assertEquals("FAILED", jobs.get(1, failed.id()).status());
    assertFalse(jobs.get(1, failed.id()).error().contains("SQL"));
    doReturn(Map.of("id", 20)).when(service).createProgressive(anyLong(), anyLong(), anyDouble(), anyDouble(), anyDouble(), any());
    var retry = jobs.start(1, 2, "retry-one", location); finished(retry.id());
    assertEquals("COMPLETE", jobs.get(1, retry.id()).status());
  }
}
