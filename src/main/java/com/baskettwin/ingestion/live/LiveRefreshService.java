package com.baskettwin.ingestion.live;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.SourceRegistry;
import com.baskettwin.ingestion.adapter.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class LiveRefreshService {
  private final Db db;
  private final SourceRegistry registry;
  private final LiveSettings config;
  private final ObjectMapper json;
  private final Map<String, SourceAdapter> adapters = new LinkedHashMap<>();
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final ExecutorService sourceWorkers = Executors.newFixedThreadPool(7);
  @org.springframework.beans.factory.annotation.Autowired private CatalogCrawl crawls;
  private final AtomicBoolean busy = new AtomicBoolean();

  public LiveRefreshService(
      Db db,
      SourceRegistry registry,
      LiveSettings config,
      ObjectMapper json,
      List<SourceAdapter> sources) {
    this.db = db;
    this.registry = registry;
    this.config = config;
    this.json = json;
    sources.stream()
        .filter(s -> s instanceof GVHArfigyeloAdapter || s instanceof RetailPageAdapter)
        .forEach(s -> adapters.put(s.id(), s));
  }

  @EventListener(ApplicationReadyEvent.class)
  public void startup() {
    db.update(
        "UPDATE live_refresh_jobs SET"
            + " status='INTERRUPTED',finished_at=CURRENT_TIMESTAMP(6),error_reason='Application"
            + " restarted; run again' WHERE status IN ('RUNNING','QUEUED')");
    if (config.enabled && config.onStartup) start("all", false, true);
  }

  @Scheduled(cron = "${app.live.cron:0 15 6 * * *}", zone = "Europe/Budapest")
  public void daily() {
    if (config.enabled && !busy.get()) start("all", false);
  }

  public Map<String, Object> start(String source, boolean sample) {
    return start(source, sample, false);
  }

  private Map<String, Object> start(String source, boolean sample, boolean resumeStartup) {
    Db.require(config.enabled, "Live data refresh is disabled");
    config.validate();
    Db.require(source.equals("all") || adapters.containsKey(source), "Unknown live source");
    if (!source.equals("all")) Db.require(adapters.get(source).enabled(), "Source is disabled");
    Db.conflict(busy.compareAndSet(false, true));
    long id;
    try {
      id =
          db.insert(
              "INSERT INTO live_refresh_jobs(source_id,sample,status) VALUES(?,?,'QUEUED')",
              source,
              sample);
    } catch (RuntimeException e) {
      busy.set(false);
      throw e;
    }
    worker.execute(() -> run(id, source, sample, resumeStartup));
    return db.one("SELECT * FROM live_refresh_jobs WHERE id=?", id);
  }

  private void run(long id, String selected, boolean sample, boolean resumeStartup) {
    var result = new LinkedHashMap<String, Object>();
    int failed = 0, passed = 0;
    try {
      db.update("UPDATE live_refresh_jobs SET status='RUNNING' WHERE id=?", id);
      var pending = new LinkedHashMap<String, Future<Map<String, Object>>>();
      for (var adapter : adapters.values()) {
        if (!adapter.enabled() || !selected.equals("all") && !adapter.id().equals(selected))
          continue;
        if (resumeStartup && crawls.completedToday(adapter.id())) {
          result.put(adapter.id(), Map.of("status", "ALREADY_COMPLETE_TODAY"));
          passed++;
          continue;
        }
        pending.put(
            adapter.id(),
            sourceWorkers.submit(
                () ->
                    registry.run(
                        adapter.id(),
                        () ->
                            adapter instanceof GVHArfigyeloAdapter g
                                ? g.sync(sample)
                                : ((RetailPageAdapter) adapter).sync(sample))));
      }
      while (!pending.isEmpty()) {
        var iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
          var entry = iterator.next();
          if (!entry.getValue().isDone()) continue;
          try {
            result.put(entry.getKey(), entry.getValue().get());
            passed++;
          } catch (Exception ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            result.put(
                entry.getKey(),
                Map.of(
                    "status",
                    "FAILED",
                    "message",
                    LiveCatalog.cut(Objects.toString(cause.getMessage(), "Source failed"), 900)));
            failed++;
          }
          iterator.remove();
          db.update(
              "UPDATE live_refresh_jobs SET result=? WHERE id=?",
              json.writeValueAsString(result),
              id);
        }
        if (!pending.isEmpty()) Thread.sleep(500);
      }
      String status = passed == 0 ? "FAILED" : failed > 0 ? "PARTIAL" : "SUCCESS";
      db.update(
          "UPDATE live_refresh_jobs SET status=?,finished_at=CURRENT_TIMESTAMP(6),result=? WHERE"
              + " id=?",
          status,
          json.writeValueAsString(result),
          id);
    } catch (Exception e) {
      db.update(
          "UPDATE live_refresh_jobs SET"
              + " status='FAILED',finished_at=CURRENT_TIMESTAMP(6),error_reason=? WHERE id=?",
          LiveCatalog.cut(Objects.toString(e.getMessage(), "Refresh failed"), 900),
          id);
    } finally {
      busy.set(false);
    }
  }

  public Map<String, Object> state() {
    var state = new LinkedHashMap<String, Object>();
    state.put("busy", busy.get());
    state.put("catalogCrawls", crawls.progress());
    state.put(
        "executions", db.rows("SELECT * FROM catalog_crawl_executions ORDER BY id DESC LIMIT 30"));
    state.put(
        "executionLimits",
        Map.of(
            "pages",
            config.crawlMaxPages,
            "requests",
            config.maxRequests,
            "seconds",
            config.maxRuntimeSeconds,
            "depth",
            config.maxDepth,
            "noProgress",
            config.maxNoProgress));
    state.put(
        "collectionMode", "bounded catalog executions; durable pagination and sitemap traversal");
    state.put("enabled", config.enabled);
    state.put("catalogMode", config.catalog ? "live" : "demo");
    state.put(
        "schedule",
        Map.of("cron", config.cron, "timezone", "Europe/Budapest", "onStartup", config.onStartup));
    state.put(
        "bounds",
        Map.of(
            "maxProducts",
            config.maxProducts,
            "maxStores",
            config.maxStores,
            "maxPages",
            config.maxPages,
            "latitude",
            config.latitude,
            "longitude",
            config.longitude,
            "radiusKm",
            config.radius));
    state.put(
        "counts",
        db.one(
            "SELECT (SELECT COUNT(*) FROM products WHERE synthetic=false AND catalog_active=true)"
                + " products,(SELECT COUNT(*) FROM stores WHERE synthetic=false) stores,(SELECT"
                + " COUNT(*) FROM price_observations WHERE synthetic=false) observations,(SELECT"
                + " COUNT(*) FROM current_offers c JOIN price_observations p ON"
                + " p.id=c.observation_id WHERE p.synthetic=false AND"
                + " p.valid_until>CURRENT_TIMESTAMP(6)) currentOffers,(SELECT COUNT(*) FROM"
                + " retail_listings) listings"));
    state.put("sources", registry.list());
    state.put("jobs", db.rows("SELECT * FROM live_refresh_jobs ORDER BY id DESC LIMIT 20"));
    state.put("runs", db.rows("SELECT * FROM ingestion_runs ORDER BY id DESC LIMIT 30"));
    return state;
  }

  public List<Map<String, Object>> samples(String source) {
    if (source.equals("gvh"))
      return db.rows(
          "SELECT p.name,o.amount,o.currency,o.price_type,o.price_scope,o.source_url,o.observed_at"
              + " fetched_at,o.valid_until,o.membership_required,o.deposit,s.name store FROM"
              + " current_offers c JOIN price_observations o ON o.id=c.observation_id JOIN products"
              + " p ON p.id=o.product_id JOIN stores s ON s.id=o.store_id WHERE o.source_id='gvh'"
              + " ORDER BY o.id DESC LIMIT 30");
    return db.rows(
        "SELECT * FROM retail_listings WHERE source_id=? ORDER BY fetched_at DESC,id DESC LIMIT 30",
        source);
  }

  public List<Map<String, Object>> documents() {
    return db.rows("SELECT * FROM source_documents ORDER BY fetched_at DESC LIMIT 100");
  }

  @PreDestroy
  public void stop() {
    worker.shutdownNow();
    sourceWorkers.shutdownNow();
  }
}
