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
          "api.groby.hu",
          "www.spar.hu");
  private final HttpClient client =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(8))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final ObjectMapper json;
  private final String agent;
  private final Map<String, Long> next = new java.util.concurrent.ConcurrentHashMap<>();
  private final Map<String, Rules> robots = new java.util.concurrent.ConcurrentHashMap<>();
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

  // The webshop's documented-in-client anonymous grant; no customer account or cookies.
  private String auchanGuestToken;
  private Instant auchanGuestExpires = Instant.EPOCH;

  public synchronized JsonNode auchanProducts(int page) {
    if (auchanGuestToken == null || Instant.now().isAfter(auchanGuestExpires)) {
      var guest = postJson("https://auchan.hu/fe-api/get-token", Map.of("grant_type", "anonymous"));
      if (!guest.path("access_token").isTextual() || guest.path("access_token").asText().isBlank())
        throw new IllegalStateException("Auchan anonymous guest session unavailable");
      auchanGuestToken =
          guest.path("token_type").asText("Bearer") + " " + guest.path("access_token").asText();
      auchanGuestExpires =
          Instant.now().plusSeconds(Math.max(1, guest.path("expires_in").asLong(300) - 30));
    }
    return json("https://auchan.hu/api/v2/products?itemsPerPage=100&page=" + page);
  }

  private final Map<String, java.util.concurrent.locks.ReentrantLock> locks =
      new java.util.concurrent.ConcurrentHashMap<>();
  private final ThreadLocal<Integer> redirects = ThreadLocal.withInitial(() -> 0);
  private final ThreadLocal<Long> interactiveDeadline = new ThreadLocal<>();

  public JsonNode interactiveJson(String url, long deadlineNanos) {
    interactiveDeadline.set(deadlineNanos);
    try {
      return json(url);
    } finally {
      interactiveDeadline.remove();
    }
  }

  private long remainingMillis() {
    return Math.min(
        CrawlBudget.remainingMillis(),
        interactiveDeadline.get() == null
            ? 30000
            : Math.max(1, (interactiveDeadline.get() - System.nanoTime()) / 1000000));
  }

  public String text(String url) {
    return request(url, null);
  }

  public JsonNode postJson(String url, Object body) {
    try {
      return json.readTree(request(url, json.writeValueAsString(body)));
    } catch (IOException ex) {
      throw new IllegalStateException("Invalid public API response");
    }
  }

  private String request(String url, String body) {
    URI checked = URI.create(url);
    var lock =
        locks.computeIfAbsent(
            Objects.toString(checked.getHost(), ""),
            key -> new java.util.concurrent.locks.ReentrantLock(true));
    try {
      if (interactiveDeadline.get() == null && CrawlBudget.current() == null)
        lock.lockInterruptibly();
      else if (!lock.tryLock(remainingMillis(), java.util.concurrent.TimeUnit.MILLISECONDS))
        throw new TransientFailure("Quote refresh deadline reached");
      try {
        for (int attempt = 0; ; attempt++)
          try {
            return locked(url, body);
          } catch (TransientFailure ex) {
            if (attempt >= 2 || interactiveDeadline.get() != null) throw ex;
          }
      } finally {
        lock.unlock();
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new TransientFailure("Source request interrupted");
    }
  }

  private String locked(String url, String body) {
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
      throw new CrawlBudget.Stop("SOURCE_BLOCKED");
    return fetch(uri, false, body);
  }

  private String fetch(URI uri, boolean robotsFile) {
    return fetch(uri, robotsFile, null);
  }

  private String fetch(URI uri, boolean robotsFile, String payload) {
    CrawlBudget.check();
    long wait = next.getOrDefault(uri.getHost(), 0L) - System.currentTimeMillis();

    if (interactiveDeadline.get() != null && wait + 500 >= remainingMillis())
      throw new TransientFailure("Quote refresh deferred during source cooldown");
    if (CrawlBudget.current() != null && wait >= CrawlBudget.remainingMillis())
      throw new CrawlBudget.Stop("MAX_RUNTIME_REACHED");
    if (wait > 0)
      try {
        Thread.sleep(wait);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Refresh cancelled");
      }
    next.put(uri.getHost(), System.currentTimeMillis() + 1000);
    try {
      var builder = HttpRequest.newBuilder(uri);
      if (uri.getHost().equals("auchan.hu")) {
        builder
            .header("Accept-Language", "hu")
            .header("Origin", "https://auchan.hu")
            .header("Referer", "https://auchan.hu/");
        if (uri.getPath().equals("/api/v2/products") && auchanGuestToken != null)
          builder.header("Authorization", auchanGuestToken);
      }
      var request =
          builder
              .timeout(Duration.ofMillis(Math.min(30000, remainingMillis())))
              .header("User-Agent", agent)
              .header("Accept", "application/json,text/html,text/plain;q=0.9")
              .method(
                  payload == null ? "GET" : "POST",
                  payload == null
                      ? HttpRequest.BodyPublishers.noBody()
                      : HttpRequest.BodyPublishers.ofString(payload))
              .header("Content-Type", "application/json")
              .build();
      CrawlBudget.request();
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
                Math.min(30000, remainingMillis()),
                java.util.concurrent.TimeUnit.MILLISECONDS);
        try {
          int status = response.statusCode();
          if (robotsFile && status == 404) return "";
          if (payload == null && Set.of(301, 302, 307, 308).contains(status)) {
            String target =
                uri.resolve(response.headers().firstValue("Location").orElseThrow()).toString();
            if (redirects.get() >= 4) throw new IllegalStateException("Source redirect loop");
            redirects.set(redirects.get() + 1);
            try {
              return text(target);
            } finally {
              redirects.set(redirects.get() - 1);
            }
          }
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
            if (CrawlBudget.current() != null && status == 429)
              throw new CrawlBudget.Stop("RATE_LIMITED");
            if (status == 403) throw new CrawlBudget.Stop("SOURCE_BLOCKED");
            if (status == 404 || status == 410) throw new MissingResource(status);
            if (status == 429 || status == 408 || status >= 500)
              throw new TransientFailure(
                  "Source temporarily unavailable (HTTP " + status + "); retry later");
            throw new IllegalStateException(
                "Source returned HTTP " + status + "; no access restrictions bypassed");
          }
          int maxBytes =
              (uri.getPath().endsWith(".xml") || uri.getPath().endsWith(".xml.gz"))
                  ? 32 * 1024 * 1024
                  : 8 * 1024 * 1024;
          byte[] bytes = body.readNBytes(maxBytes + 1);
          if (expired.get())
            throw new IllegalStateException("Source response body deadline exceeded");
          if (bytes.length > maxBytes)
            throw new IllegalStateException("Source response exceeds bounded document size");
          if (bytes.length > 1 && bytes[0] == (byte) 0x1f && bytes[1] == (byte) 0x8b) {
            try (var gzip = new java.util.zip.GZIPInputStream(new ByteArrayInputStream(bytes))) {
              bytes = gzip.readNBytes(32 * 1024 * 1024 + 1);
              if (bytes.length > 32 * 1024 * 1024)
                throw new IllegalStateException("Expanded sitemap exceeds 32 MB");
            }
          }
          return new String(bytes, StandardCharsets.UTF_8);
        } finally {
          deadline.cancel(false);
        }
      }
    } catch (IOException e) {
      next.put(uri.getHost(), System.currentTimeMillis() + 10000);
      throw new TransientFailure("Source network failure; last good data retained");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Refresh cancelled");
    }
  }

  public static class TransientFailure extends IllegalStateException {
    public TransientFailure(String message) {
      super(message);
    }
  }

  public static class MissingResource extends IllegalStateException {
    public MissingResource(int status) {
      super("Source product no longer available (HTTP " + status + ")");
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
