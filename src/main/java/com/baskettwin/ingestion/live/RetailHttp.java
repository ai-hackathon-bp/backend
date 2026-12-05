package com.baskettwin.ingestion.live;

import com.baskettwin.ingestion.SourceHttp;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Fixed public hosts, bounded responses, no login/cookie/challenge handling. */
@Component
public class RetailHttp {
  private static final Set<String> HOSTS =
      Set.of(
          "arfigyelo.gvh.hu",
          "www.lidl.hu",
          "www.penny.hu",
          "auchan.hu",
          "www.cooponline.hu",
          "www.groby.hu",
          "www.spar.hu");
  private final HttpClient client =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(8))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final ObjectMapper json;
  private final String agent;
  private final Map<String, Long> next = new HashMap<>();
  private final Map<String, Rules> robots = new HashMap<>();
  private final java.util.concurrent.ScheduledExecutorService deadlines =
      java.util.concurrent.Executors.newSingleThreadScheduledExecutor(
          r -> {
            var t = new Thread(r, "retail-body-deadline");
            t.setDaemon(true);
            return t;
          });

  private record Rules(String text, Instant checked) {}

  public RetailHttp(ObjectMapper json, @Value("${app.contact}") String contact) {
    this.json = json;
    agent = "BasketTwin/0.2 (" + contact + ")";
  }

  public JsonNode json(String url) {
    try {
      return json.readTree(text(url));
    } catch (IOException e) {
      throw new IllegalStateException("Source did not return valid JSON");
    }
  }

  public synchronized String text(String url) {
    URI uri = URI.create(url);
    if (!"https".equals(uri.getScheme())
        || !HOSTS.contains(uri.getHost())
        || uri.getPort() != -1
        || uri.getUserInfo() != null)
      throw new IllegalArgumentException("Source URL is outside the configured public hosts");
    Rules rules = robots.get(uri.getHost());
    if (rules == null || rules.checked().isBefore(Instant.now().minusSeconds(3600))) {
      String policy = fetch(URI.create("https://" + uri.getHost() + "/robots.txt"), true);
      rules = new Rules(policy, Instant.now());
      robots.put(uri.getHost(), rules);
    }
    if (!allowed(
        rules.text(),
        uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())))
      throw new IllegalStateException("Source robots policy excludes this path");
    return fetch(uri, false);
  }

  private String fetch(URI uri, boolean robotsFile) {
    long wait = next.getOrDefault(uri.getHost(), 0L) - System.currentTimeMillis();
    if (wait > 15000) throw new IllegalStateException("Source cooldown active; retry later");
    if (wait > 0)
      try {
        Thread.sleep(wait);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Refresh cancelled");
      }
    next.put(uri.getHost(), System.currentTimeMillis() + 1000);
    try {
      var request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(30))
              .header("User-Agent", agent)
              .header("Accept", "application/json,text/html,text/plain;q=0.9")
              .GET()
              .build();
      var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
      try (var body = response.body()) {
        var expired = new java.util.concurrent.atomic.AtomicBoolean();
        var deadline =
            deadlines.schedule(
                () -> {
                  expired.set(true);
                  try {
                    body.close();
                  } catch (IOException ignored) {
                  }
                },
                30,
                java.util.concurrent.TimeUnit.SECONDS);
        try {
          int status = response.statusCode();
          if (robotsFile && status == 404) return "";
          if (status != 200) {
            if (status == 429 || status >= 500)
              next.put(
                  uri.getHost(),
                  System.currentTimeMillis()
                      + Math.max(
                          60000,
                          SourceHttp.retryAfter(
                              response.headers().firstValue("Retry-After").orElse(null),
                              Instant.now())));
            throw new IllegalStateException(
                "Source returned HTTP " + status + "; no access restrictions bypassed");
          }
          byte[] bytes = body.readNBytes(8 * 1024 * 1024 + 1);
          if (expired.get())
            throw new IllegalStateException("Source response body deadline exceeded");
          if (bytes.length > 8 * 1024 * 1024)
            throw new IllegalStateException("Source response exceeds 8 MB limit");
          return new String(bytes, StandardCharsets.UTF_8);
        } finally {
          deadline.cancel(false);
        }
      }
    } catch (IOException e) {
      throw new IllegalStateException("Source network failure; last good data retained");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Refresh cancelled");
    }
  }

  @jakarta.annotation.PreDestroy
  public void stop() {
    deadlines.shutdownNow();
  }

  public static boolean allowed(String robots, String path) {
    if (robots.stripLeading().startsWith("<")) return true;
    boolean applies = false, seenRule = false;
    int best = -1;
    boolean allow = true;
    for (String line : robots.split("\\R")) {
      String[] pair = line.split("#", 2)[0].trim().split(":", 2);
      if (pair.length != 2) continue;
      String key = pair[0].trim().toLowerCase(Locale.ROOT), value = pair[1].trim();
      if (key.equals("user-agent")) {
        if (seenRule) {
          applies = false;
          seenRule = false;
        }
        applies |= value.equals("*") || value.toLowerCase(Locale.ROOT).startsWith("baskettwin");
      } else if (key.equals("allow") || key.equals("disallow")) {
        seenRule = true;
        if (!applies || value.isBlank()) continue;
        boolean exact = value.endsWith("$");
        String rule = exact ? value.substring(0, value.length() - 1) : value;
        String expression =
            Arrays.stream(rule.split("\\*", -1))
                    .map(Pattern::quote)
                    .collect(java.util.stream.Collectors.joining(".*"))
                + (exact ? "$" : ".*");
        if (path.matches(expression)
            && (value.length() > best || value.length() == best && key.equals("allow"))) {
          best = value.length();
          allow = key.equals("allow");
        }
      }
    }
    return allow;
  }
}
