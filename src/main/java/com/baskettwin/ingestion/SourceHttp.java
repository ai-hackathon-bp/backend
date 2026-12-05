package com.baskettwin.ingestion;

import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SourceHttp {
  private final HttpClient client =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(8))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final ObjectMapper json;
  private final String agent;
  private final Map<String, Long> next = new HashMap<>();

  public SourceHttp(ObjectMapper json, @Value("${app.contact}") String contact) {
    this.json = json;
    this.agent = "BasketTwin/0.1 (" + contact + ")";
  }

  public synchronized JsonNode get(String source, String url, int intervalMillis) {
    return request(source, url, null, intervalMillis);
  }

  public synchronized JsonNode post(String source, String url, String body, int intervalMillis) {
    return request(source, url, body, intervalMillis);
  }

  private JsonNode request(String source, String url, String body, int intervalMillis) {
    for (int attempt = 0; attempt < 3; attempt++) {
      long delay = Math.max(0, next.getOrDefault(source, 0L) - System.currentTimeMillis());
      if (delay > 15000) throw new IllegalStateException("Source cooldown active; retry later");
      pause(delay);
      next.put(source, System.currentTimeMillis() + intervalMillis);
      try {
        var b =
            HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", agent)
                .header("Accept", "application/json");
        if (body == null) b.GET();
        else
          b.header("Content-Type", "application/x-www-form-urlencoded")
              .POST(HttpRequest.BodyPublishers.ofString(body));
        var r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() == 200) return json.readTree(r.body());
        if (r.statusCode() == 429 || r.statusCode() >= 500) {
          long retry =
              retryAfter(r.headers().firstValue("Retry-After").orElse(null), Instant.now());
          long wait = Math.max((1L << attempt) * 1000, retry);
          next.put(source, System.currentTimeMillis() + wait);
          if (wait > 15000 || attempt == 2)
            throw new IllegalStateException(
                "Source temporarily unavailable (HTTP " + r.statusCode() + "); cooldown retained");
          pause(wait);
          continue;
        }
        throw new IllegalStateException("Source request rejected (HTTP " + r.statusCode() + ")");
      } catch (java.io.IOException e) {
        if (attempt == 2) throw new IllegalStateException("Source network or response failure");
        pause((1L << attempt) * 1000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Source request interrupted");
      }
    }
    throw new IllegalStateException("Source unavailable");
  }

  public static long retryAfter(String value, Instant now) {
    if (value == null) return 0;
    try {
      return Math.max(0, Long.parseLong(value) * 1000);
    } catch (NumberFormatException e) {
      try {
        return Math.max(
            0,
            Duration.between(
                    now,
                    ZonedDateTime.parse(
                            value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant())
                .toMillis());
      } catch (Exception ignored) {
        return 0;
      }
    }
  }

  private static void pause(long millis) {
    if (millis <= 0) return;
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted");
    }
  }
}
