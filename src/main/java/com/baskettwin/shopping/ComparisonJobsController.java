package com.baskettwin.shopping;

import com.baskettwin.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class ComparisonJobsController {
  private final ComparisonJobs jobs;
  public ComparisonJobsController(ComparisonJobs jobs) { this.jobs = jobs; }
  public record Search(@NotNull @Pattern(regexp = "[a-zA-Z0-9-]{8,80}") String requestId,
      @Valid @NotNull ShoppingController.Location location) {}
  @PostMapping("/shopping-lists/{id}/comparison-jobs")
  public ComparisonJobs.Snapshot start(@PathVariable long id, @Valid @RequestBody Search search) {
    return jobs.start(CurrentUser.id(), id, search.requestId(), search.location());
  }
  @GetMapping("/comparison-jobs/{id}")
  public ComparisonJobs.Snapshot get(@PathVariable String id) { return jobs.get(CurrentUser.id(), id); }
}
