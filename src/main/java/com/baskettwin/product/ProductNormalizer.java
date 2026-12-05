package com.baskettwin.product;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;

public final class ProductNormalizer {
  private ProductNormalizer() {}

  public static String normalize(String s) {
    return Normalizer.normalize(Objects.toString(s, ""), Normalizer.Form.NFD)
        .replaceAll("\\p{M}", "")
        .toLowerCase(Locale.ROOT)
        .replace(',', '.')
        .replaceAll("[^a-z0-9. ]", " ")
        .replaceAll("\\s+", " ")
        .trim();
  }

  public static String category(String s) {
    String n = normalize(s);
    String[][] aliases = {
      {"cola", "cola", "kola", "pepsi", "coca"},
      {"milk", "milk", "tej", "mizo"},
      {"eggs", "eggs", "egg", "tojas"},
      {"bread", "bread", "kenyer"},
      {"pasta", "pasta", "teszta", "spaghetti"},
      {"rice", "rice", "rizs"},
      {"yogurt", "yogurt", "joghurt"},
      {"cheese", "cheese", "sajt"},
      {"fruit", "apple", "banana", "alma", "banan", "fruit"},
      {"vegetables", "potato", "tomato", "onion", "burgonya", "paradicsom", "hagyma"}
    };
    for (var a : aliases) for (int i = 1; i < a.length; i++) if (n.contains(a[i])) return a[0];
    return "other";
  }

  public record PackageSize(BigDecimal amount, String unit, int multipack) {}

  public static Optional<PackageSize> packageSize(String text) {
    var m =
        Pattern.compile(
                "(?:(\\d+)\\s*[x×]\\s*)?(\\d+(?:[.,]\\d+)?)\\s*(kg|ml|g|l|db|pcs)\\b",
                Pattern.CASE_INSENSITIVE)
            .matcher(text);
    if (!m.find()) return Optional.empty();
    return Optional.of(
        new PackageSize(
            new BigDecimal(m.group(2).replace(',', '.')),
            switch (m.group(3).toLowerCase()) {
              case "db", "pcs" -> "PIECE";
              default -> m.group(3).toUpperCase();
            },
            m.group(1) == null ? 1 : Integer.parseInt(m.group(1))));
  }
}
