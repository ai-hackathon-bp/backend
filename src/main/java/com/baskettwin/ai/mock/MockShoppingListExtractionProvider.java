package com.baskettwin.ai.mock;

import com.baskettwin.ai.contract.*;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.product.ProductNormalizer;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.ai-provider", havingValue = "mock", matchIfMissing = true)
public class MockShoppingListExtractionProvider implements ShoppingListExtractionProvider {
  public ShoppingExtraction extract(ExtractionInput in) {
    boolean fixture = "shopping-list".equals(in.fixture());
    String text =
        fixture
            ? "2 bottles of cola\n1 L milk\n10 eggs\nBread"
            : Objects.toString(in.manualText(), "");
    var items = new ArrayList<Intention>();
    for (String raw : text.split("[\n;]")) {
      if (raw.isBlank()) continue;
      String n = ProductNormalizer.normalize(raw);
      var matcher = java.util.regex.Pattern.compile("^(\\d+(?:\\.\\d+)?)\\s*").matcher(n);
      BigDecimal q = matcher.find() ? new BigDecimal(matcher.group(1)) : BigDecimal.ONE;
      String unit = "PIECE";
      var size = ProductNormalizer.packageSize(raw);
      if (size.isPresent()) {
        q = size.get().amount();
        unit = size.get().unit();
      }
      String category = ProductNormalizer.category(raw);
      String brand =
          n.contains("pepsi")
              ? "Pepsi"
              : n.contains("coca") ? "Coca-Cola" : n.contains("mizo") ? "Mizo" : null;
      var dietary = new ArrayList<String>();
      if (n.contains("lactose free") || n.contains("laktozmentes")) dietary.add("lactose-free");
      if (n.contains("sugar free")
          || n.contains("cukormentes")
          || n.contains("max")
          || n.contains("zero")) dietary.add("sugar-free");
      if (n.contains("vegan")) dietary.add("vegan");
      if (n.contains("gluten free") || n.contains("glutenmentes")) dietary.add("gluten-free");
      items.add(
          new Intention(
              raw.trim(),
              category.equals("other") ? n : category,
              category,
              q,
              unit,
              brand,
              null,
              dietary,
              fixture ? .96 : 1,
              false));
    }
    return new ShoppingExtraction(
        items,
        Metadata.mock(
            "MockShoppingListExtractionProvider",
            fixture ? .96 : 0,
            fixture
                ? "Demo fixture: synthetic shopping list. No OCR was performed."
                : text.isBlank()
                    ? "This image was not interpreted. OCR is mocked. Please enter and review your"
                          + " items manually."
                    : "Manual text parsed using deterministic rules. Please review quantities and"
                          + " requirements."));
  }
}
