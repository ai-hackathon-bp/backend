package com.baskettwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.baskettwin.product.CatalogMaintenance;
import com.baskettwin.product.CatalogMaintenanceJobs;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.springframework.web.server.ResponseStatusException;

@Timeout(5)
class CatalogMaintenanceJobsTest {
  CatalogMaintenance maintenance = mock(CatalogMaintenance.class);
  CatalogMaintenanceJobs jobs = new CatalogMaintenanceJobs(maintenance);
  @AfterEach void close() { jobs.close(); }

  void finished() throws Exception {
    while (jobs.latest().busy()) Thread.sleep(10);
  }

  @Test void returnsImmediatelyPollsWithoutRescanningAndRejectsConcurrentWork() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(maintenance.run(false, 100)).thenAnswer(call -> {
      started.countDown();
      assertTrue(release.await(3, TimeUnit.SECONDS));
      return Map.of("candidateDuplicates", 2);
    });
    var accepted = jobs.start(true, 100);
    assertTrue(started.await(1, TimeUnit.SECONDS));
    assertEquals("RUNNING", accepted.status());
    for (int i = 0; i < 10; i++) assertEquals(accepted.id(), jobs.latest().id());
    assertEquals(409, assertThrows(ResponseStatusException.class, () -> jobs.start(false, 100)).getStatusCode().value());
    release.countDown();
    finished();
    assertEquals("COMPLETE", jobs.latest().status());
    assertEquals(2, jobs.latest().result().get("candidateDuplicates"));
    assertNotNull(jobs.latest().finishedAt());
    verify(maintenance, times(1)).run(false, 100);
  }

  @Test void reportsFailureWithoutLeakingDetailsAndAllowsNewPreview() throws Exception {
    when(maintenance.run(true, 100)).thenThrow(new IllegalStateException("private SQL and credentials"));
    jobs.start(false, 100);
    finished();
    assertEquals("FAILED", jobs.latest().status());
    assertFalse(jobs.latest().error().contains("private"));
    assertNull(jobs.latest().result());
    when(maintenance.run(false, 100)).thenReturn(Map.of("dryRun", true));
    jobs.start(true, 100);
    finished();
    assertEquals("COMPLETE", jobs.latest().status());
    assertTrue(jobs.latest().dryRun());
  }

  @Test void validatesBeforeScheduling() {
    assertNull(jobs.latest());
    assertEquals(400, assertThrows(ResponseStatusException.class, () -> jobs.start(true, 0)).getStatusCode().value());
    assertThrows(ResponseStatusException.class, () -> jobs.start(true, 1001));
    verifyNoInteractions(maintenance);
    assertNull(jobs.latest());
  }
}
