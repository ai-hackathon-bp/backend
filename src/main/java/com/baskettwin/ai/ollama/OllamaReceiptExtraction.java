package com.baskettwin.ai.ollama;

import com.baskettwin.ai.contract.ReceiptExtractionProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.ai.mock.MockReceiptExtractionProvider;
import com.baskettwin.product.ProductNormalizer;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
@ConditionalOnExpression("'${app.ai-provider}' == 'ollama' or '${app.ai-provider}' == 'openrouter'")
public class OllamaReceiptExtraction implements ReceiptExtractionProvider {
  private final ModelClient client;
  public OllamaReceiptExtraction(ModelClient client) { this.client = client; }
  public ReceiptExtraction extract(ExtractionInput in) {
    if (in.image() == null) {
      if (in.fixture() != null) return new MockReceiptExtractionProvider().extract(in);
      return new ReceiptExtraction("", null, Instant.now(), "HUF", BigDecimal.ZERO, List.of(),
          new Metadata(0, "ManualEntry", false, List.of(), true, "REVIEW_REQUIRED", "Enter and confirm the receipt details manually."));
    }
    var line = AiJson.object("rawDescription", AiJson.string(), "quantity", AiJson.number(), "unitPrice", AiJson.number(), "lineTotal", AiJson.number());
    var schema = AiJson.object("storeName", AiJson.string(), "date", AiJson.string(), "currency", AiJson.string(), "total", AiJson.number(), "items", AiJson.array(line));
    var r = client.chat("Read this Hungarian or English receipt. Copy visible purchased product lines only, at most 50. Exclude payment/change/tax/subtotal rows. Include separately charged deposits as separate lines. Copy monetary values, do not calculate or invent prices. Return storeName, date as YYYY-MM-DD or empty if unreadable, currency HUF for Ft, total paid, and items. Unknown numeric values use 0; quantity defaults to 1. Empty items if unreadable.", Map.of("task", "receipt transcription"), in.image(), schema);
    String currency = AiJson.text(r, "currency", 10, true);
    if (!Set.of("HUF", "Ft", "FT", "").contains(currency)) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Only HUF receipts are supported. This receipt was not saved; check the currency.");
    var items = new ArrayList<ReceiptLine>();
    for (var n : AiJson.items(r)) {
      String raw = AiJson.text(n, "rawDescription", 250, false);
      var quantity = AiJson.decimal(n, "quantity", new BigDecimal("0.001"), new BigDecimal("100000"));
      var price = AiJson.decimal(n, "unitPrice", BigDecimal.ZERO, new BigDecimal("100000000"));
      var total = AiJson.decimal(n, "lineTotal", BigDecimal.ZERO, new BigDecimal("100000000"));
      items.add(new ReceiptLine(raw, ProductNormalizer.normalize(raw), null, quantity, price, total, null, .5));
    }
    String date = AiJson.text(r, "date", 10, true);
    Instant purchased = Instant.now(); boolean unknownDate = true;
    if (!date.isBlank()) try {
      var d = LocalDate.parse(date);
      if (!d.isBefore(LocalDate.of(2000, 1, 1)) && !d.isAfter(LocalDate.now(ZoneId.of("Europe/Budapest")))) {
        purchased = d.atStartOfDay(ZoneId.of("Europe/Budapest")).toInstant(); unknownDate = false;
      }
    } catch (DateTimeException ignored) {}
    return new ReceiptExtraction(AiJson.text(r, "storeName", 150, true), null, purchased, "HUF",
        AiJson.decimal(r, "total", BigDecimal.ZERO, new BigDecimal("100000000")), items,
        new Metadata(.5, client.provider(), false, List.of(), true, "REVIEW_REQUIRED",
            "Read by AI. Check all amounts and choose catalog products before confirming. Confidence is not calibrated."
            + (unknownDate ? " Date unreadable: today's date is a placeholder; correct it." : "")));
  }
}
