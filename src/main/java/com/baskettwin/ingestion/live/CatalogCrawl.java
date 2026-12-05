package com.baskettwin.ingestion.live;

import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A durable frontier, not a per-run product/page cutoff. Fetches happen outside DB transactions.
 */
@Service
public class CatalogCrawl {
  private final Db db;
  private final TransactionTemplate tx;

  public CatalogCrawl(Db db, TransactionTemplate tx) {
    this.db = db;
    this.tx = new TransactionTemplate(tx.getTransactionManager());
    this.tx.setIsolationLevel(
        org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
  }

  Db database() {
    return db;
  }

  @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60000)
  public void recoverAbandonedExecutions() {
    db.update(
        "UPDATE catalog_crawl_executions e SET"
            + " e.stop_reason='CANCELLED',e.finished_at=CURRENT_TIMESTAMP(6) WHERE e.finished_at IS"
            + " NULL AND NOT EXISTS(SELECT 1 FROM catalog_crawl_leases l WHERE"
            + " l.source_id=e.source_id AND l.expires_at>CURRENT_TIMESTAMP(6))");
  }

  public static String canonicalUrl(String value) {
    var u = java.net.URI.create(value).normalize();
    String query = u.getRawQuery();
    if (query != null)
      query =
          Arrays.stream(query.split("&"))
              .filter(p -> !p.startsWith("utm_") && !p.startsWith("fbclid="))
              .collect(java.util.stream.Collectors.joining("&"));
    return u.getScheme().toLowerCase(Locale.ROOT)
        + "://"
        + u.getRawAuthority().toLowerCase(Locale.ROOT)
        + u.getRawPath()
        + (query == null || query.isBlank() ? "" : "?" + query);
  }

  public boolean completedToday(String source) {
    var rows =
        db.rows(
            "SELECT status,finished_at FROM catalog_crawls WHERE source_id=? ORDER BY id DESC LIMIT"
                + " 1",
            source);
    if (rows.isEmpty()
        || !"COMPLETE".equals(rows.getFirst().get("status"))
        || rows.getFirst().get("finishedAt") == null) return false;
    var finish = ((java.sql.Timestamp) rows.getFirst().get("finishedAt")).toInstant();
    var zone = java.time.ZoneId.of("Europe/Budapest");
    return finish.atZone(zone).toLocalDate().equals(java.time.LocalDate.now(zone));
  }

  public long begin(String source) {
    var old =
        db.rows("SELECT * FROM catalog_crawls WHERE source_id=? ORDER BY id DESC LIMIT 1", source);
    if (!old.isEmpty() && !"COMPLETE".equals(old.getFirst().get("status"))) {
      long id = Db.id(old.getFirst(), "id");
      db.update(
          "UPDATE catalog_crawl_pages SET state='PENDING',attempts=0,error_reason=NULL WHERE"
              + " crawl_id=? AND state IN ('FETCHING','FAILED')",
          id);
      db.update(
          "UPDATE catalog_crawls SET status='RUNNING',error_reason=NULL,finished_at=NULL WHERE"
              + " id=?",
          id);
      return id;
    }
    return db.insert("INSERT INTO catalog_crawls(source_id) VALUES(?)", source);
  }

  public void add(long crawl, String url, String kind) {
    url = canonicalUrl(url);
    Db.require(url.length() <= 2000, "Source URL too long");
    int inserted =
        db.update(
            "INSERT IGNORE INTO catalog_crawl_pages(crawl_id,url_hash,url,kind,depth)"
                + " VALUES(?,?,?,?,?)",
            crawl,
            LiveCatalog.hash(url),
            url,
            kind,
            CrawlBudget.childDepth(kind));
    CrawlBudget.discovered(inserted);
    if (inserted == 0
        && CrawlBudget.current() != null
        && Set.of("GVH", "GROBY", "COOP", "AUCHAN").contains(kind)
        && !db.rows(
                "SELECT id FROM catalog_crawl_pages WHERE crawl_id=? AND url_hash=? AND"
                    + " state='FETCHING'",
                crawl,
                LiveCatalog.hash(url))
            .isEmpty()) throw new CrawlBudget.Stop("REPEATED_CURSOR");
    if (kind.equals("PRODUCT"))
      db.update(
          "UPDATE catalog_crawl_pages SET state=IF(state='DONE' AND"
              + " records=0,'PENDING',state),kind='PRODUCT' WHERE crawl_id=? AND url_hash=? AND"
              + " kind='DISCOVERY'",
          crawl,
          LiveCatalog.hash(url));
  }

  public Map<String, Object> next(long crawl) {
    var rows =
        db.rows(
            "SELECT * FROM catalog_crawl_pages WHERE crawl_id=? AND state='PENDING' ORDER BY CASE"
                + " kind WHEN 'SITEMAP' THEN 0 WHEN 'COOP' THEN 1 WHEN 'DISCOVERY' THEN 2 WHEN"
                + " 'PRODUCT' THEN 3 ELSE 0 END,id LIMIT 1",
            crawl);
    if (rows.isEmpty()) return null;
    var row = rows.getFirst();
    if (CrawlBudget.current() != null) CrawlBudget.current().page(row);
    db.update(
        "UPDATE catalog_crawl_pages SET"
            + " state='FETCHING',attempts=attempts+1,updated_at=CURRENT_TIMESTAMP(6) WHERE id=?",
        row.get("id"));
    return row;
  }

  public void commit(
      long crawl,
      Map<String, Object> page,
      String content,
      int records,
      Integer expected,
      Runnable importAndDiscover) {
    for (int attempt = 0; ; attempt++)
      try {
        tx.executeWithoutResult(
            status -> {
              if (records > 0
                  && Set.of("GVH", "GROBY", "AUCHAN", "COOP").contains(Db.str(page, "kind"))
                  && !db.rows(
                          "SELECT id FROM catalog_crawl_pages WHERE crawl_id=? AND kind=? AND"
                              + " content_hash=? AND id<>? AND state='DONE' AND"
                              + " SUBSTRING_INDEX(url,'?',1)=?",
                          crawl,
                          page.get("kind"),
                          LiveCatalog.hash(content),
                          page.get("id"),
                          Db.str(page, "url").split("\\?", 2)[0])
                      .isEmpty()) throw new CrawlBudget.Stop("REPEATED_CONTENT");
              importAndDiscover.run();
              db.update(
                  "UPDATE catalog_crawl_pages SET"
                      + " state='DONE',records=?,expected_total=?,content_hash=?,error_reason=NULL,updated_at=CURRENT_TIMESTAMP(6)"
                      + " WHERE id=?",
                  records,
                  expected,
                  LiveCatalog.hash(content),
                  page.get("id"));
              db.update(
                  "UPDATE catalog_crawls SET updated_at=CURRENT_TIMESTAMP(6) WHERE id=?", crawl);
            });
        CrawlBudget.completedPage();
        return;
      } catch (org.springframework.dao.TransientDataAccessException ex) {
        if (attempt >= 2) throw ex;
      }
  }

  public void canonicalize(long crawl, Map<String, Object> page, String target) {
    tx.executeWithoutResult(
        status -> {
          add(crawl, target, Db.str(page, "kind"));
          db.update(
              "UPDATE catalog_crawl_pages SET kind='ALIAS',state='DONE',records=0,error_reason=NULL"
                  + " WHERE id=?",
              page.get("id"));
        });
  }

  @org.springframework.beans.factory.annotation.Autowired
  private com.baskettwin.product.CanonicalCatalog canonical;

  @org.springframework.transaction.annotation.Transactional
  public void product(long crawl, String external, long product) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");
    product = canonical.canonical(product);
    int inserted =
        db.update(
            "INSERT IGNORE INTO catalog_crawl_products VALUES(?,?,?)",
            crawl,
            LiveCatalog.cut(external, 120),
            product);
    CrawlBudget.product(inserted);
  }

  public void streamProduct(long crawl, String stream, String external) {
    db.update(
        "INSERT IGNORE INTO catalog_crawl_stream_products(crawl_id,stream_hash,external_id)"
            + " VALUES(?,?,?)",
        crawl,
        LiveCatalog.hash(stream),
        LiveCatalog.cut(external, 120));
  }

  public void coveredAuchan(long crawl, Collection<String> externals) {
    if (externals.isEmpty()) return;
    var args = new ArrayList<Object>();
    args.add(crawl);
    args.addAll(externals);
    db.update(
        "UPDATE catalog_crawl_pages SET state='DONE',records=1,updated_at=CURRENT_TIMESTAMP(6)"
            + " WHERE crawl_id=? AND kind='PRODUCT' AND state='PENDING' AND"
            + " SUBSTRING_INDEX(url,'.p-',-1) IN ("
            + String.join(",", Collections.nCopies(externals.size(), "?"))
            + ")",
        args.toArray());
  }

  public void covered(long crawl, String url) {
    db.update(
        "UPDATE catalog_crawl_pages SET state='DONE',records=1,updated_at=CURRENT_TIMESTAMP(6)"
            + " WHERE crawl_id=? AND url_hash=? AND kind='PRODUCT' AND state='PENDING'",
        crawl,
        LiveCatalog.hash(url));
  }

  public void unavailable(Map<String, Object> page, String reason) {
    db.update(
        "UPDATE catalog_crawl_pages SET"
            + " state='UNAVAILABLE',error_reason=?,updated_at=CURRENT_TIMESTAMP(6) WHERE id=?",
        reason,
        page.get("id"));
  }

  public void interrupted(long crawl, RuntimeException ex) {
    db.update(
        "UPDATE catalog_crawls SET"
            + " status='INCOMPLETE',error_reason=?,updated_at=CURRENT_TIMESTAMP(6) WHERE id=? AND"
            + " status='RUNNING'",
        LiveCatalog.cut(Objects.toString(ex.getMessage(), "Interrupted"), 900),
        crawl);
  }

  public void paused(Map<String, Object> page) {
    db.update(
        "UPDATE catalog_crawl_pages SET"
            + " state='PENDING',attempts=GREATEST(0,attempts-1),updated_at=CURRENT_TIMESTAMP(6)"
            + " WHERE id=? AND state='FETCHING'",
        page.get("id"));
  }

  public void failed(long crawl, Map<String, Object> page, Exception error) {
    db.update(
        "UPDATE catalog_crawl_pages SET"
            + " state='FAILED',error_reason=?,updated_at=CURRENT_TIMESTAMP(6) WHERE id=?",
        LiveCatalog.cut(Objects.toString(error.getMessage(), "Source failure"), 900),
        page.get("id"));
    db.update("UPDATE catalog_crawls SET updated_at=CURRENT_TIMESTAMP(6) WHERE id=?", crawl);
  }

  public int finish(long crawl) {
    long left =
        Db.id(
            db.one(
                "SELECT COUNT(*) n FROM catalog_crawl_pages WHERE crawl_id=? AND state NOT IN"
                    + " ('DONE','UNAVAILABLE')",
                crawl),
            "n");
    if (left == 0) {
      left += reconcileStreams(crawl, "GVH", "&offset=");
      left += reconcileStreams(crawl, "COOP", "?");
      var auchan =
          db.one(
              "SELECT COALESCE(MIN(expected_total),0) minimum,COALESCE(SUM(records),0)"
                  + " seen,COALESCE(MAX(expected_total),0) expected FROM catalog_crawl_pages WHERE"
                  + " crawl_id=? AND kind='AUCHAN' AND state='DONE'",
              crawl);
      long auchanDistinct =
          Db.id(
              db.one(
                  "SELECT COUNT(*) n FROM catalog_crawl_stream_products WHERE crawl_id=? AND"
                      + " stream_hash=?",
                  crawl,
                  LiveCatalog.hash("auchan-products")),
              "n");
      if (Db.id(auchan, "minimum") != Db.id(auchan, "expected")
          || Db.id(auchan, "expected") != auchanDistinct
          || Db.id(auchan, "expected") != Db.id(auchan, "seen")) {
        left++;
        db.update(
            "DELETE FROM catalog_crawl_stream_products WHERE crawl_id=? AND stream_hash=?",
            crawl,
            LiveCatalog.hash("auchan-products"));
        db.update(
            "UPDATE catalog_crawl_pages SET state='PENDING' WHERE crawl_id=? AND kind='AUCHAN'",
            crawl);
      }
      var groby =
          db.one(
              "SELECT COALESCE(MIN(expected_total),0) minimum,COALESCE(SUM(records),0)"
                  + " seen,COALESCE(MAX(expected_total),0) expected FROM catalog_crawl_pages WHERE"
                  + " crawl_id=? AND kind='GROBY' AND state='DONE'",
              crawl);
      long distinct =
          Db.id(
              db.one("SELECT COUNT(*) n FROM catalog_crawl_products WHERE crawl_id=?", crawl), "n");
      if (Db.id(groby, "minimum") != Db.id(groby, "expected")
          || Db.id(groby, "seen") != Db.id(groby, "expected")
          || Db.id(groby, "expected") > 0 && distinct != Db.id(groby, "expected")) {
        left++;
        db.update("DELETE FROM catalog_crawl_products WHERE crawl_id=?", crawl);
        db.update(
            "UPDATE catalog_crawl_pages SET state='PENDING' WHERE crawl_id=? AND kind='GROBY'",
            crawl);
      }
    }
    int count =
        ((Number)
                db.one("SELECT COUNT(*) n FROM catalog_crawl_products WHERE crawl_id=?", crawl)
                    .get("n"))
            .intValue();
    db.update(
        "UPDATE catalog_crawls SET status=?,finished_at=CURRENT_TIMESTAMP(6),error_reason=? WHERE"
            + " id=?",
        left == 0 ? "COMPLETE" : "INCOMPLETE",
        left == 0 ? null : left + " pages failed or pending; rerun resumes them",
        crawl);
    if (left > 0)
      throw new IllegalStateException(
          "Catalog incomplete: " + left + " failed/pending pages; progress retained for retry");
    return count;
  }

  private int reconcileStreams(long crawl, String kind, String separator) {
    int failed = 0;
    var streams =
        db.rows(
            "SELECT SUBSTRING_INDEX(url,?,1) stream,SUM(records) total,MAX(expected_total)"
                + " expected,MIN(expected_total) minimum FROM catalog_crawl_pages WHERE crawl_id=?"
                + " AND kind=? AND state='DONE' GROUP BY SUBSTRING_INDEX(url,?,1)",
            separator,
            crawl,
            kind,
            separator);
    for (var stream : streams) {
      String key = stream.get("stream").toString(), hash = LiveCatalog.hash(key);
      long seen =
          Db.id(
              db.one(
                  "SELECT COUNT(*) n FROM catalog_crawl_stream_products WHERE crawl_id=? AND"
                      + " stream_hash=?",
                  crawl,
                  hash),
              "n");
      if (stream.get("expected") != null
          && seen == Db.id(stream, "expected")
          && seen == Db.id(stream, "total")
          && Objects.equals(stream.get("minimum"), stream.get("expected"))) continue;
      failed++;
      db.update(
          "DELETE FROM catalog_crawl_stream_products WHERE crawl_id=? AND stream_hash=?",
          crawl,
          hash);
      db.update(
          "UPDATE catalog_crawl_pages SET state='PENDING' WHERE crawl_id=? AND kind=? AND"
              + " SUBSTRING_INDEX(url,?,1)=?",
          crawl,
          kind,
          separator,
          key);
    }
    return failed;
  }

  public List<Map<String, Object>> progress() {
    return db.rows(
        "SELECT c.*,(SELECT COUNT(*) FROM catalog_crawl_pages p WHERE p.crawl_id=c.id)"
            + " discovered_pages,(SELECT COUNT(*) FROM catalog_crawl_pages p WHERE p.crawl_id=c.id"
            + " AND p.state='DONE') completed_pages,(SELECT COUNT(*) FROM catalog_crawl_pages p"
            + " WHERE p.crawl_id=c.id AND p.state='FAILED') failed_pages,(SELECT COUNT(*) FROM"
            + " catalog_crawl_pages p WHERE p.crawl_id=c.id AND p.state='UNAVAILABLE')"
            + " unavailable_pages,(SELECT COUNT(*) FROM catalog_crawl_products p WHERE"
            + " p.crawl_id=c.id) catalogued_products FROM catalog_crawls c WHERE c.id IN (SELECT"
            + " MAX(id) FROM catalog_crawls GROUP BY source_id) ORDER BY c.source_id");
  }
}
