package com.baskettwin.common;

import java.math.BigDecimal;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class Db {
  public final JdbcTemplate jdbc;

  public Db(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public List<Map<String, Object>> rows(String sql, Object... args) {
    return jdbc.queryForList(sql, args).stream().map(Db::camel).toList();
  }

  public Map<String, Object> one(String sql, Object... args) {
    var r = rows(sql, args);
    if (r.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Record not found");
    return r.getFirst();
  }

  public long insert(String sql, Object... args) {
    var keys = new GeneratedKeyHolder();
    jdbc.update(
        c -> {
          var s = c.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS);
          for (int i = 0; i < args.length; i++) s.setObject(i + 1, args[i]);
          return s;
        },
        keys);
    return Objects.requireNonNull(keys.getKey()).longValue();
  }

  public int update(String sql, Object... args) {
    return jdbc.update(sql, args);
  }

  public static long id(Map<String, Object> r, String k) {
    return ((Number) r.get(k)).longValue();
  }

  public static String str(Map<String, Object> r, String k) {
    return Objects.toString(r.get(k), "");
  }

  public static BigDecimal money(Map<String, Object> r, String k) {
    return new BigDecimal(Objects.toString(r.get(k), "0"));
  }

  public static boolean bool(Map<String, Object> r, String k) {
    var v = r.get(k);
    return Boolean.TRUE.equals(v) || (v instanceof Number n && n.intValue() != 0);
  }

  public static Map<String, Object> camel(Map<String, Object> row) {
    var result = new LinkedHashMap<String, Object>();
    row.forEach(
        (k, v) -> {
          var s = new StringBuilder();
          boolean upper = false;
          for (char c : k.toCharArray()) {
            if (c == '_') {
              upper = true;
            } else {
              s.append(upper ? Character.toUpperCase(c) : c);
              upper = false;
            }
          }
          result.put(s.toString(), v);
        });
    return result;
  }

  public static void require(boolean condition, String message) {
    if (!condition) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
  }

  public static void conflict(boolean condition) {
    if (!condition)
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, "This record changed. Reload and try again.");
  }
}
