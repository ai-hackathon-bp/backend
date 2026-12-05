package com.baskettwin.ingestion;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.adapter.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Service;

@Service
public class SourceRegistry implements ApplicationRunner {
  private final Db db;
  private final Map<String, SourceAdapter> adapters = new LinkedHashMap<>();
  private final ConcurrentMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(SourceRegistry.class);

  public SourceRegistry(Db db, List<SourceAdapter> all) {
    this.db = db;
    all.forEach(a -> adapters.put(a.id(), a));
  }

  @Override
  public void run(ApplicationArguments args) {
    for (var s : db.rows("SELECT * FROM data_sources")) {
      String id = Db.str(s, "id");
      adapters.putIfAbsent(
          id, new DisabledSourceAdapter(id, Db.str(s, "scope"), Db.str(s, "blocker")));
      db.update("UPDATE data_sources SET enabled=? WHERE id=?", adapters.get(id).enabled(), id);
    }
  }

  public List<Map<String, Object>> list() {
    var sources =
        db.rows(
            "SELECT d.*,s.last_success,s.last_failure,s.last_error,s.imported_count FROM"
                + " data_sources d LEFT JOIN source_sync_state s ON s.source_id=d.id ORDER BY"
                + " d.enabled DESC,d.id");
    for (var s : sources) {
      var a = adapters.get(Db.str(s, "id"));
      s.put("capabilities", a == null ? Set.of() : a.capabilities());
    }
    return sources;
  }

  public Map<String, Object> sync(String id) {
    var adapter = adapters.get(id);
    Db.require(adapter != null && adapter.enabled(), "Source is disabled or unknown");
    return run(id, adapter::sync);
  }

  public Map<String, Object> run(String id, java.util.function.IntSupplier operation) {
    var lock = locks.computeIfAbsent(id, k -> new ReentrantLock());
    Db.conflict(lock.tryLock());
    long run;
    try {
      run = db.insert("INSERT INTO ingestion_runs(source_id,status) VALUES(?,'RUNNING')", id);
    } catch (RuntimeException e) {
      lock.unlock();
      throw e;
    }
    try {
      int count = operation.getAsInt();
      db.update(
          "UPDATE ingestion_runs SET"
              + " status='SUCCESS',finished_at=CURRENT_TIMESTAMP(6),imported_count=? WHERE id=?",
          count,
          run);
      db.update(
          "INSERT INTO source_sync_state(source_id,last_success,imported_count)"
              + " VALUES(?,CURRENT_TIMESTAMP(6),?) ON DUPLICATE KEY UPDATE"
              + " last_success=CURRENT_TIMESTAMP(6),imported_count=VALUES(imported_count),last_error=NULL",
          id,
          count);
      log.info("source_sync source={} status=SUCCESS imported={}", id, count);
      return db.one("SELECT * FROM ingestion_runs WHERE id=?", run);
    } catch (RuntimeException e) {
      String error =
          e instanceof IllegalStateException
                  || e instanceof IllegalArgumentException
                  || e instanceof org.springframework.web.server.ResponseStatusException
              ? Objects.toString(e.getMessage(), "Source failed")
              : "Source failure; last known good data retained";
      if (error.length() > 900) error = error.substring(0, 900);
      db.update(
          "UPDATE ingestion_runs SET"
              + " status='FAILED',finished_at=CURRENT_TIMESTAMP(6),error_reason=? WHERE id=?",
          error,
          run);
      db.update(
          "INSERT INTO source_sync_state(source_id,last_failure,last_error)"
              + " VALUES(?,CURRENT_TIMESTAMP(6),?) ON DUPLICATE KEY UPDATE"
              + " last_failure=CURRENT_TIMESTAMP(6),last_error=VALUES(last_error)",
          id,
          error);
      log.warn("source_sync source={} status=FAILED", id);
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_GATEWAY, error);
    } finally {
      lock.unlock();
    }
  }

  public boolean enabled(String id) {
    return adapters.containsKey(id) && adapters.get(id).enabled();
  }
}
