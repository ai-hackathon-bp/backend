package com.baskettwin.ai.ollama;

import com.baskettwin.ai.contract.ShoppingListExtractionProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.ai.mock.MockShoppingListExtractionProvider;
import com.baskettwin.product.ProductNormalizer;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.ai-provider", havingValue = "ollama")
public class OllamaShoppingExtraction implements ShoppingListExtractionProvider {
  private final OllamaClient client;
  private final MockShoppingListExtractionProvider parser = new MockShoppingListExtractionProvider();
  public OllamaShoppingExtraction(OllamaClient client) { this.client = client; }
  public ShoppingExtraction extract(ExtractionInput in) {
    if (in.image() == null) {
      var r = parser.extract(in);
      if (in.fixture() != null) return r;
      return new ShoppingExtraction(r.items(), new Metadata(1, "ManualTextRules", false, List.of(), true,
          "REVIEW_REQUIRED", "Manual text parsed using rules. Please review quantities and requirements."));
    }
    var schema = AiJson.object("items", AiJson.array(AiJson.object("rawText", AiJson.string(),
        "quantity", AiJson.number(), "unit", AiJson.enumeration("PIECE", "G", "KG", "ML", "L"))));
    var result = client.chat("Read this shopping list image, in Hungarian or English. Extract only visible shopping items, preserving the original wording in rawText. Ignore headings. Quantity is requested quantity, not package size: 2 bottles of 1.5 L cola means quantity 2, unit PIECE. If quantity is absent use 1 PIECE. Empty items if unreadable. At most 50 items.",
        Map.of("task", "shopping list transcription"), in.image(), schema);
    var items = new ArrayList<Intention>();
    for (var n : AiJson.items(result)) {
      String raw = AiJson.text(n, "rawText", 250, false);
      BigDecimal q = AiJson.decimal(n, "quantity", new BigDecimal("0.001"), new BigDecimal("100000"));
      String unit = AiJson.text(n, "unit", 5, false);
      if (!Set.of("PIECE", "G", "KG", "ML", "L").contains(unit)) throw OllamaClient.invalid();
      // An explicit leading amount + dimension is unambiguous ("2 L tej").
      // Do not reinterpret package descriptions such as "2 bottles of 1.5 L cola".
      var dimension = java.util.regex.Pattern.compile("^\\s*(\\d+(?:[.,]\\d+)?)\\s*(kg|ml|g|l)\\b", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(raw);
      if (dimension.find() && !raw.substring(dimension.end()).matches(".*\\d.*")) {
        q = new BigDecimal(dimension.group(1).replace(',', '.'));
        unit = dimension.group(2).toUpperCase(Locale.ROOT);
        if (q.compareTo(new BigDecimal("0.001")) < 0 || q.compareTo(new BigDecimal("100000")) > 0) throw OllamaClient.invalid();
      }
      var parsed = parser.extract(new ExtractionInput(null, raw.replace(';', ' ').replace('\n', ' '), null)).items().getFirst();
      String intent = parsed.normalizedIntent();
      if (intent.length() > 100) intent = intent.substring(0, 100);
      items.add(new Intention(raw, intent, ProductNormalizer.category(raw), q, unit,
          parsed.brandHint(), parsed.packageSizeHint(), parsed.dietaryConstraints(), .5, false));
    }
    return new ShoppingExtraction(items, new Metadata(.5, client.provider(), false, List.of(), true,
        "REVIEW_REQUIRED", items.isEmpty() ? "No readable items found. Enter items manually or try a clearer photo."
        : "Read by the local AI. Check every item and quantity; confidence is not calibrated."));
  }
}
