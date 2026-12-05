package com.baskettwin.ingestion.live;

import com.baskettwin.common.Db;
import java.time.*;
import java.util.*;

/** A bounded execution of a durable crawl. The HTTP layer shares the same thread context. */
public final class CrawlBudget implements AutoCloseable {
  private static final ThreadLocal<CrawlBudget> CURRENT = new ThreadLocal<>();

  public static class Stop extends IllegalStateException {
    public final String reason;

    public Stop(String reason) {
      super(reason);
      this.reason = reason;
    }
  }

  private final Db db;
  private final long execution, crawlId;
  private final LiveSettings config;
  private final long deadline;
  private final String source, owner = UUID.randomUUID().toString();
  private int pages,
      requests,
      products,
      duplicates,
      emptyPages,
      depth,
      frontier,
      newThisPage,
      frontierThisPage;
  private String kind = "", reason = "SOURCE_ERROR";

  public CrawlBudget(Db db, long crawl, String source, LiveSettings config) {
    this(db, source, config, () -> crawl);
  }

  public long crawlId() {
    return crawlId;
  }

  public CrawlBudget(
      Db db, String source, LiveSettings config, java.util.function.LongSupplier begin) {
    this.db = db;
    this.source = source;
    this.config = config;
    deadline = System.nanoTime() + Duration.ofSeconds(config.maxRuntimeSeconds).toNanos();
    db.update(
        "INSERT IGNORE INTO catalog_crawl_leases(source_id,owner,expires_at)"
            + " VALUES(?,'',CURRENT_TIMESTAMP(6))",
        source);
    int acquired =
        db.update(
            "UPDATE catalog_crawl_leases SET"
                + " owner=?,expires_at=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6)) WHERE"
                + " source_id=? AND expires_at<=CURRENT_TIMESTAMP(6)",
            owner,
            config.maxRuntimeSeconds + 60,
            source);
    Db.conflict(acquired == 1);
    try {
      // The expired lease proves these unfinished executions no longer own this source.
      db.update(
          "UPDATE catalog_crawl_executions SET"
              + " stop_reason='CANCELLED',finished_at=CURRENT_TIMESTAMP(6) WHERE source_id=? AND"
              + " finished_at IS NULL",
          source);
      crawlId = begin.getAsLong();
      execution =
          db.insert(
              "INSERT INTO catalog_crawl_executions(crawl_id,source_id) VALUES(?,?)",
              crawlId,
              source);
    } catch (RuntimeException ex) {
      db.update(
          "UPDATE catalog_crawl_leases SET expires_at=CURRENT_TIMESTAMP(6) WHERE source_id=? AND"
              + " owner=?",
          source,
          owner);
      throw ex;
    }
    CURRENT.set(this);
  }

  public static CrawlBudget current() {
    return CURRENT.get();
  }

  public static void check() {
    if (current() != null) current().time();
  }

  private void time() {
    if (Thread.currentThread().isInterrupted()) throw new Stop("CANCELLED");
    if (System.nanoTime() >= deadline) throw new Stop("MAX_RUNTIME_REACHED");
  }

  public static long remainingMillis() {
    check();
    return current() == null
        ? 30000
        : Math.max(1, (current().deadline - System.nanoTime()) / 1000000);
  }

  public static void request() {
    if (current() != null) {
      var b = current();
      b.time();
      if (b.requests >= b.config.maxRequests) throw new Stop("MAX_REQUESTS_REACHED");
      b.requests++;
      b.persist();
    }
  }

  public void page(Map<String, Object> page) {
    time();
    if (pages >= config.crawlMaxPages) throw new Stop("MAX_PAGES_REACHED");
    depth = ((Number) page.getOrDefault("depth", 0)).intValue();
    if (depth > config.maxDepth) throw new Stop("MAX_DEPTH_REACHED");
    pages++;
    kind = Db.str(page, "kind");
    newThisPage = 0;
    frontierThisPage = 0;
    persist();
  }

  public static int childDepth(String childKind) {
    var b = current();
    if (b == null || b.pages == 0) return 0;
    return Set.of("GVH", "GROBY", "COOP", "AUCHAN").contains(childKind) ? b.depth : b.depth + 1;
  }

  public static void discovered(int inserted) {
    if (current() != null && inserted > 0) {
      current().frontier += inserted;
      current().frontierThisPage += inserted;
    }
  }

  public static void product(int inserted) {
    if (current() != null && inserted > 0) {
      current().products += inserted;
      current().newThisPage += inserted;
    }
  }

  public static void completedPage() {
    var b = current();
    if (b == null) return;
    boolean pagination = Set.of("GVH", "GROBY", "COOP", "AUCHAN").contains(b.kind);
    if (b.newThisPage == 0 && (pagination || b.frontierThisPage == 0)) b.emptyPages++;
    else b.emptyPages = 0;
    b.persist();
    if (b.emptyPages >= b.config.maxNoProgress) throw new Stop("NO_NEW_PRODUCTS");
  }

  public void stopped(String reason) {
    this.reason = reason;
    if (reason.equals("REPEATED_CONTENT") || reason.equals("REPEATED_CURSOR")) duplicates++;
  }

  private void persist() {
    db.update(
        "UPDATE catalog_crawl_executions SET pages=?,requests=?,unique_products=?,duplicate_pages=?"
            + " WHERE id=?",
        pages,
        requests,
        products,
        duplicates,
        execution);
  }

  public void close() {
    try {
      persist();
      db.update(
          "UPDATE catalog_crawl_executions SET stop_reason=?,finished_at=CURRENT_TIMESTAMP(6) WHERE"
              + " id=?",
          reason,
          execution);
      db.update(
          "UPDATE catalog_crawl_leases SET expires_at=CURRENT_TIMESTAMP(6) WHERE source_id=? AND"
              + " owner=?",
          source,
          owner);
    } finally {
      CURRENT.remove();
    }
  }
}
