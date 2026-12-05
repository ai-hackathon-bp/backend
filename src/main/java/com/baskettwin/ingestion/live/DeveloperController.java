package com.baskettwin.ingestion.live;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/dev")
public class DeveloperController {
  private final LiveRefreshService refresh;
  private final LiveSettings config;

  public DeveloperController(LiveRefreshService refresh, LiveSettings config) {
    this.refresh = refresh;
    this.config = config;
  }

  private void enabled() {
    if (!config.devTools)
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Developer tools disabled");
  }

  @GetMapping("/state")
  public Map<String, Object> state() {
    enabled();
    return refresh.state();
  }

  @PostMapping("/refresh")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public Map<String, Object> start(
      @RequestParam(defaultValue = "all") String source,
      @RequestParam(defaultValue = "true") boolean sample) {
    enabled();
    return refresh.start(source, sample);
  }

  @GetMapping("/samples")
  public List<Map<String, Object>> samples(@RequestParam String source) {
    enabled();
    return refresh.samples(source);
  }

  @GetMapping("/documents")
  public List<Map<String, Object>> documents() {
    enabled();
    return refresh.documents();
  }
}
