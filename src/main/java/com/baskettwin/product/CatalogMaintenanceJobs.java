package com.baskettwin.product;

import com.baskettwin.common.Db;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** One bounded admin job per process; no catalog scan runs on a polling request. */
@Service
public class CatalogMaintenanceJobs {
  public record Job(
      String id, String status, boolean dryRun, Instant startedAt, Instant finishedAt,
      Map<String, Object> result, String error) {
    public boolean busy() { return status.equals("RUNNING"); }
  }

  private final CatalogMaintenance maintenance;
  private final ExecutorService worker = Executors.newSingleThreadExecutor(
      Thread.ofPlatform().daemon().name("catalog-maintenance").factory());
  private volatile Job latest;

  public CatalogMaintenanceJobs(CatalogMaintenance maintenance) { this.maintenance = maintenance; }

  public Job latest() { return latest; }

  public synchronized Job start(boolean dryRun, int limit) {
    Db.require(limit >= 1 && limit <= 1000, "Merge limit must be 1–1000");
    if (latest != null && latest.busy())
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Catalog maintenance is already running");
    Job job = new Job(UUID.randomUUID().toString(), "RUNNING", dryRun, Instant.now(), null, null, null);
    latest = job;
    worker.submit(() -> execute(job, limit));
    return job;
  }

  private void execute(Job job, int limit) {
    try {
      Map<String, Object> result = maintenance.run(!job.dryRun(), limit);
      latest = new Job(job.id(), "COMPLETE", job.dryRun(), job.startedAt(), Instant.now(), result, null);
    } catch (Exception e) {
      // Do not expose SQL, credentials or provider responses in a browser-visible error.
      org.slf4j.LoggerFactory.getLogger(getClass()).warn("Catalog job {} failed ({})", job.id(), e.getClass().getSimpleName());
      latest = new Job(job.id(), "FAILED", job.dryRun(), job.startedAt(), Instant.now(), null,
          "Catalog maintenance failed. Preview again before applying changes.");
    }
  }

  @PreDestroy
  public void close() { worker.shutdownNow(); }
}
