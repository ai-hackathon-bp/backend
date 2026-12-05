package com.baskettwin.ai.ollama;

import com.baskettwin.ai.contract.ShoppingListExtractionProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.ai.mock.MockShoppingListExtractionProvider;
import com.baskettwin.product.ProductNormalizer;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnExpression("'${app.ai-provider}' == 'ollama' or '${app.ai-provider}' == 'openrouter'")
public class OllamaShoppingExtraction implements ShoppingListExtractionProvider {
  private final ModelClient client;
  private final MockShoppingListExtractionProvider parser =
      new MockShoppingListExtractionProvider();

  public OllamaShoppingExtraction(ModelClient client) {
    this.client = client;
  }

  public ShoppingExtraction extract(ExtractionInput in) {
    if (in.image() == null && in.fixture() != null) return parser.extract(in);
    var schema =
        AiJson.object(
            "items",
            AiJson.array(
                AiJson.object(
                    "rawText",
                    AiJson.string(),
                    "quantity",
                    AiJson.number(),
                    "unit",
                    AiJson.enumeration("PIECE", "G", "KG", "ML", "L"),
                    "searchTerm",
                    AiJson.string(),
                    "brandHint",
                    AiJson.string())));
    var result =
        client.chat(
            "Read this Hungarian or English shopping list from the supplied text or image. Split"
                + " separate items at newlines, semicolons and list-separating commas (decimal"
                + " commas are part of numbers). Preserve original words in rawText. searchTerm is"
                + " the singular common Hungarian product type for catalog retrieval, e.g. tej,"
                + " kóla, kenyér, mosogatószer. Quantity is requested quantity, not package size: 2"
                + " bottles of 1.5 L cola means 2 PIECE. fél kg kenyér means 0.5 KG bread; negyed"
                + " kiló means 0.25 KG; 2L kóla means 2 L. If quantity is absent use 1 PIECE, do"
                + " not invent brand or package. brandHint is the exact brand explicitly written in"
                + " this item, or empty when no brand is written. Empty items if unreadable. At"
                + " most 50 items.",
            Map.of("shoppingListText", Objects.toString(in.manualText(), "")),
            in.image(),
            schema);
    var items = new ArrayList<Intention>();
    for (var n : AiJson.items(result)) {
      String raw = AiJson.text(n, "rawText", 250, false);
      BigDecimal q =
          AiJson.decimal(n, "quantity", new BigDecimal("0.001"), new BigDecimal("100000"));
      String unit = AiJson.text(n, "unit", 5, false);
      if (!Set.of("PIECE", "G", "KG", "ML", "L").contains(unit)) throw OllamaClient.invalid();
      // An explicit leading amount + dimension is unambiguous ("2 L tej").
      // Do not reinterpret package descriptions such as "2 bottles of 1.5 L cola".
      var dimension =
          java.util.regex.Pattern.compile(
                  "^\\s*(\\d+(?:[.,]\\d+)?)\\s*(kg|ml|g|l)\\b",
                  java.util.regex.Pattern.CASE_INSENSITIVE)
              .matcher(raw);
      if (dimension.find() && !raw.substring(dimension.end()).matches(".*\\d.*")) {
        q = new BigDecimal(dimension.group(1).replace(',', '.'));
        unit = dimension.group(2).toUpperCase(Locale.ROOT);
        if (q.compareTo(new BigDecimal("0.001")) < 0 || q.compareTo(new BigDecimal("100000")) > 0)
          throw OllamaClient.invalid();
      }
      var parsed =
          parser
              .extract(new ExtractionInput(null, raw.replace(';', ' ').replace('\n', ' '), null))
              .items()
              .getFirst();
      String search = n.path("searchTerm").asText(raw);
      String category = ProductNormalizer.category(search + " " + raw);
      String intent = category.equals("other") ? ProductNormalizer.normalize(search) : category;
      if (intent.length() > 100) intent = intent.substring(0, 100);
      String brand = n.path("brandHint").asText(Objects.toString(parsed.brandHint(), ""));
      if (!brand.isBlank()
          && !ProductNormalizer.normalize(raw).contains(ProductNormalizer.normalize(brand)))
        throw OllamaClient.invalid();
      if (brand.length() > 100) throw OllamaClient.invalid();
      items.add(
          new Intention(
              raw,
              intent,
              category,
              q,
              unit,
              brand.isBlank() ? null : brand,
              parsed.packageSizeHint(),
              parsed.dietaryConstraints(),
              .5,
              false));
    }
    return new ShoppingExtraction(
        items,
        new Metadata(
            .5,
            client.provider(),
            false,
            List.of(),
            true,
            "REVIEW_REQUIRED",
            items.isEmpty()
                ? "No readable items found. Enter items manually or try a clearer photo."
                : "Read by AI. Check every item and quantity; confidence is not"
                    + " calibrated."));
  }
}
