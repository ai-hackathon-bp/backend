package com.baskettwin.storage;

import com.baskettwin.common.Db;
import com.baskettwin.security.CurrentUser;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/uploads")
public class UploadController {
  private final UploadStorage storage;

  public UploadController(UploadStorage storage) {
    this.storage = storage;
  }

  @GetMapping("/{id}")
  public ResponseEntity<byte[]> get(@PathVariable long id) {
    var f = storage.info(CurrentUser.id(), id);
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(Db.str(f, "mimeType")))
        .header("Cache-Control", "private, no-store")
        .header("X-Content-Type-Options", "nosniff")
        .body(storage.read(CurrentUser.id(), id));
  }

  @DeleteMapping("/{id}")
  public Map<String, String> delete(@PathVariable long id) {
    storage.delete(CurrentUser.id(), id);
    return Map.of("status", "DELETED");
  }
}
