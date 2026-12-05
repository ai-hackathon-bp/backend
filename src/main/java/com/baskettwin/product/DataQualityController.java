package com.baskettwin.product;

import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('ADMIN')")
public class DataQualityController {
  private final ProductEligibilityService eligibility;
  private final Db db;
  @org.springframework.beans.factory.annotation.Autowired private CatalogMaintenance maintenance;
  @org.springframework.beans.factory.annotation.Autowired private CatalogMaintenanceJobs jobs;

  public DataQualityController(ProductEligibilityService eligibility, Db db) {
    this.eligibility = eligibility;
    this.db = db;
  }

  @GetMapping("/data-quality")
  public Map<String, Object> quality() {
    return Map.of(
        "catalog",
        eligibility.report(),
        "crawlExecutions",
        db.rows("SELECT * FROM catalog_crawl_executions ORDER BY id DESC LIMIT 50"));
  }

  @PostMapping("/catalog/validate")
  public Map<String, Object> validate() {
    return eligibility.validateCatalog();
  }

  @PostMapping("/catalog/canonicalize")
  public Map<String, Object> canonicalize(
      @RequestParam(defaultValue = "true") boolean dryRun,
      @RequestParam(defaultValue = "100") int limit) {
    return maintenance.run(!dryRun, limit);
  }

  @GetMapping("/catalog/metrics")
  public Map<String, Object> metrics() {
    return maintenance.metrics();
  }

  @PostMapping("/catalog/canonicalize/jobs")
  @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
  public CatalogMaintenanceJobs.Job startCanonicalization(
      @RequestParam(defaultValue = "true") boolean dryRun,
      @RequestParam(defaultValue = "100") int limit) {
    return jobs.start(dryRun, limit);
  }

  @GetMapping("/catalog/canonicalize/jobs/latest")
  public org.springframework.http.ResponseEntity<CatalogMaintenanceJobs.Job> latestCanonicalization() {
    var job = jobs.latest();
    return job == null ? org.springframework.http.ResponseEntity.noContent().build()
        : org.springframework.http.ResponseEntity.ok(job);
  }
}
