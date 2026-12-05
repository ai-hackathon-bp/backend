package com.baskettwin.storage;

import com.baskettwin.common.Db;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
public class UploadStorage {
  private final Db db;
  private final Path root;
  private final boolean demo;
  private final int retention;

  public record StoredFile(long id, String hash, String mime) {}

  public UploadStorage(
      Db db,
      @Value("${app.upload-directory}") String path,
      @Value("${app.demo}") boolean demo,
      @Value("${app.upload-retention-days}") int retention) {
    this.db = db;
    this.root = Path.of(path).toAbsolutePath().normalize();
    this.demo = demo;
    this.retention = retention;
    try {
      Files.createDirectories(root);
    } catch (IOException e) {
      throw new IllegalStateException("Upload directory unavailable", e);
    }
  }

  public void requireDemo(long user) {
    Db.require(
        demo && Db.bool(db.one("SELECT demo FROM users WHERE id=?", user), "demo"),
        "Demo fixtures require a demo session");
  }

  public static String hash(byte[] bytes) {
    try {
      return HexFormat.of()
          .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  public StoredFile save(long user, MultipartFile file) {
    Db.require(
        !file.isEmpty() && file.getSize() <= 8 * 1024 * 1024,
        "Image must be between 1 byte and 8 MB");
    try {
      byte[] bytes = file.getBytes();
      String mime = detect(bytes);
      Db.require(
          mime.equals(file.getContentType()),
          "File contents do not match JPG, PNG, or WebP MIME type");
      String hash = hash(bytes);
      var existing =
          db.rows(
              "SELECT id,mime_type FROM uploaded_files WHERE user_id=? AND sha256=? LIMIT 1",
              user,
              hash);
      if (!existing.isEmpty()) return new StoredFile(Db.id(existing.getFirst(), "id"), hash, mime);
      String name = UUID.randomUUID().toString();
      Path target = root.resolve(name);
      Files.write(target, bytes, StandardOpenOption.CREATE_NEW);
      try {
        long id =
            db.insert(
                "INSERT INTO uploaded_files(user_id,storage_name,sha256,mime_type) VALUES(?,?,?,?)",
                user,
                name,
                hash,
                mime);
        return new StoredFile(id, hash, mime);
      } catch (RuntimeException e) {
        Files.deleteIfExists(target);
        throw e;
      }
    } catch (IOException e) {
      throw new ResponseStatusException(
          HttpStatus.INTERNAL_SERVER_ERROR, "Upload could not be stored");
    }
  }

  public static String detect(byte[] b) {
    if (b.length >= 8
        && b[0] == (byte) 137
        && b[1] == 80
        && b[2] == 78
        && b[3] == 71
        && b[4] == 13
        && b[5] == 10
        && b[6] == 26
        && b[7] == 10) return "image/png";
    if (b.length >= 3 && b[0] == (byte) 255 && b[1] == (byte) 216 && b[2] == (byte) 255)
      return "image/jpeg";
    if (b.length >= 12
        && new String(b, 0, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF")
        && new String(b, 8, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("WEBP"))
      return "image/webp";
    throw new IllegalArgumentException("Unsupported image contents");
  }

  public String fixtureHash(String fixture) {
    try (var in = new ClassPathResource("fixtures/" + fixture + ".png").getInputStream()) {
      return hash(in.readAllBytes());
    } catch (IOException e) {
      throw new IllegalArgumentException("Unknown demo fixture");
    }
  }

  public String fixtureFor(String hash) {
    if (!demo) return null;
    for (String name : List.of("shopping-list", "pepsi-1", "pepsi-2", "pepsi-3")) {
      try (var in = new ClassPathResource("fixtures/" + name + ".png").getInputStream()) {
        if (hash(in.readAllBytes()).equals(hash)) return name;
      } catch (IOException ignored) {
      }
    }
    return null;
  }

  public Map<String, Object> info(long user, long id) {
    return db.one("SELECT * FROM uploaded_files WHERE id=? AND user_id=?", id, user);
  }

  public byte[] read(long user, long id) {
    try {
      return Files.readAllBytes(safe(Db.str(info(user, id), "storageName")));
    } catch (IOException e) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Image expired or removed");
    }
  }

  private Path safe(String name) {
    Path p = root.resolve(name).normalize();
    if (!p.getParent().equals(root)) throw new IllegalArgumentException("Invalid file path");
    return p;
  }

  public void delete(long user, long id) {
    var f = info(user, id);
    try {
      Files.deleteIfExists(safe(Db.str(f, "storageName")));
      db.update("DELETE FROM uploaded_files WHERE id=? AND user_id=?", id, user);
    } catch (IOException e) {
      throw new IllegalStateException("Image deletion failed", e);
    }
  }

  public void deleteAll(long user) {
    for (var f : db.rows("SELECT id FROM uploaded_files WHERE user_id=?", user))
      delete(user, Db.id(f, "id"));
  }

  @Scheduled(cron = "0 30 4 * * *", zone = "Europe/Budapest")
  public void retention() {
    if (retention < 1) return;
    for (var f :
        db.rows(
            "SELECT id,user_id FROM uploaded_files WHERE"
                + " created_at<DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL ? DAY)",
            retention)) delete(Db.id(f, "userId"), Db.id(f, "id"));
  }
}
