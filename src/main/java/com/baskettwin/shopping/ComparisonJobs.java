package com.baskettwin.shopping;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Owner-scoped, bounded work; snapshots avoid proxy buffering and long HTTP requests. */
@Service
public class ComparisonJobs {
  public record Snapshot(String id, String status, Map<String, Object> result, String error) {}
  private static class Job {
    final long owner, list;
    final String request;
    final ShoppingController.Location location;
    volatile Instant touched = Instant.now();
    volatile Snapshot snapshot;
    Job(long owner, long list, String request, ShoppingController.Location location) {
      this.owner = owner; this.list = list; this.request = request; this.location = location;
      snapshot = new Snapshot(UUID.randomUUID().toString(), "RUNNING", null, null);
    }
  }
  private final Map<String, Job> jobs = new HashMap<>();
  private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
      new ArrayBlockingQueue<>(8), r -> { var t = new Thread(r, "basket-comparison"); t.setDaemon(true); return t; });
  private final ComparisonService comparisons;
  private final ShoppingService shopping;
  public ComparisonJobs(ComparisonService comparisons, ShoppingService shopping) {
    this.comparisons = comparisons; this.shopping = shopping;
  }

  public synchronized Snapshot start(long owner, long list, String request, ShoppingController.Location location) {
    shopping.get(owner, list);
    jobs.values().removeIf(j -> !j.snapshot.status().equals("RUNNING") && j.touched.isBefore(Instant.now().minusSeconds(1800)));
    for (var j : jobs.values()) {
      if (j.owner != owner) continue;
      if (j.request.equals(request)) {
        if (j.list != list || !j.location.equals(location)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Search request changed. Start a new search.");
        return j.snapshot;
      }
      if (j.snapshot.status().equals("RUNNING")) throw new ResponseStatusException(HttpStatus.CONFLICT, "A search is already running. Wait for it to finish, then retry.");
    }
    if (jobs.size() >= 256) {
      var oldest = jobs.values().stream().filter(j -> !j.snapshot.status().equals("RUNNING")).min(Comparator.comparing(j -> j.touched));
      oldest.ifPresent(j -> jobs.remove(j.snapshot.id()));
    }
    var job = new Job(owner, list, request, location);
    jobs.put(job.snapshot.id(), job);
    try { workers.execute(() -> run(job)); }
    catch (RejectedExecutionException e) {
      jobs.remove(job.snapshot.id());
      throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Search is busy. Please retry shortly.");
    }
    return job.snapshot;
  }

  private void run(Job j) {
    try {
      var l = j.location;
      var result = comparisons.createProgressive(j.owner, j.list, l.latitude(), l.longitude(), l.radius(),
          partial -> j.snapshot = new Snapshot(j.snapshot.id(), "RUNNING", partial, null));
      j.snapshot = new Snapshot(j.snapshot.id(), "COMPLETE", result, null);
    } catch (Exception e) {
      j.snapshot = new Snapshot(j.snapshot.id(), "FAILED", j.snapshot.result(), "Could not finish comparing shops. Please retry.");
    } finally { j.touched = Instant.now(); }
  }

  public synchronized Snapshot get(long owner, String id) {
    var job = jobs.get(id);
    if (job == null || job.owner != owner) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Search expired. Please start again.");
    return job.snapshot;
  }
  @PreDestroy public void close() { workers.shutdownNow(); }
}
