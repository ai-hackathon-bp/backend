package com.baskettwin.ai.ollama;

import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.Base64;
import javax.imageio.ImageIO;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Decode bounded pixels before allocating the full image; never forward metadata. */
final class PrivateImage {
  static String encode(byte[] bytes) {
    if (bytes == null || bytes.length == 0 || bytes.length > 8 * 1024 * 1024) throw invalid();
    try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
      var readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw invalid();
      var reader = readers.next();
      try {
        reader.setInput(input);
        int w = reader.getWidth(0), h = reader.getHeight(0);
        if (w < 1 || h < 1 || (long) w * h > 32_000_000) throw invalid();
        var image = reader.read(0);
        double scale = Math.min(1, 1280.0 / Math.max(w, h));
        var resized = new BufferedImage(Math.max(1, (int) (w * scale)), Math.max(1, (int) (h * scale)), BufferedImage.TYPE_INT_RGB);
        var g = resized.createGraphics();
        try {
          g.setColor(Color.WHITE); g.fillRect(0, 0, resized.getWidth(), resized.getHeight());
          g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
          g.drawImage(image, 0, 0, resized.getWidth(), resized.getHeight(), null);
        } finally { g.dispose(); }
        var out = new ByteArrayOutputStream(); ImageIO.write(resized, "jpg", out);
        return Base64.getEncoder().encodeToString(out.toByteArray());
      } finally { reader.dispose(); }
    } catch (IOException e) { throw invalid(); }
  }
  private static ResponseStatusException invalid() {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a readable JPG, PNG or WebP image under 8 MB and 32 megapixels, or enter items manually.");
  }
}
