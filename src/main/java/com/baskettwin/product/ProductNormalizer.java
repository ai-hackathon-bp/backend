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
    String n = searchText(s);
    String[][] aliases = {
      {"cola", "cola", "kola", "pepsi", "coca"},
      {"yogurt", "yogurt", "joghurt", "kefir", "turo"},
      {"cheese", "cheese", "sajt", "trappista"},
      {"candy", "szaloncukor", "christmas candy"},
      {"chocolate", "csokolade", "chocolate", "tejcsokolade"},
      {"frankfurter", "virsli", "frankfurter", "frankfurters", "wiener", "fustli"},
      {
        "cold-cuts",
        "felvagott",
        "cold cuts",
        "deli meat",
        "sonka",
        "ham",
        "parizsi",
        "mortadella",
        "szalami",
        "salami",
        "téliszalámi"
      },
      {"plant-drink", "mandulaital", "zabital", "szojaital", "almond drink", "oat drink"},
      {"cream", "tejszin", "cream", "tejfol"},
      {"milk", "milk", "tej"},
      {"eggs", "eggs", "egg", "tojas"},
      {"bread", "bread", "kenyer", "rozskenyer", "feherkenyer", "cipo"},
      {"pasta", "pasta", "teszta", "spaghetti", "spagetti"},
      {"rice", "rice", "rizs"},
      {"fruit", "apple", "banana", "alma", "banan", "fruit"},
      {"vegetables", "potato", "tomato", "onion", "burgonya", "paradicsom", "hagyma"}
    };
    for (var a : aliases)
      for (int i = 1; i < a.length; i++)
        if (Pattern.compile("\\b" + Pattern.quote(a[i]) + "\\b").matcher(n).find()) return a[0];
    return "other";
  }

  /** Search spelling only; identity normalization remains stable. */
  public static String searchText(String s) {
    return normalize(s)
        .replaceAll("\\b(fel)?kemenysajt\\b", "$1kemeny sajt")
        .replaceAll("\\btombsajt\\b", "tomb sajt")
        .replaceAll("\\b(csirkemell|pulykamell|pulyka|gep)sonka\\b", "$1 sonka")
        .replaceAll("\\b(baromfi|sertes|pulyka)parizsi\\b", "$1 parizsi")
        .replaceAll("\\bteliszalami\\b", "teli szalami");
  }

  public static String dietaryTags(String name) {
    String n = normalize(name);
    var tags = new ArrayList<String>();
    if (n.contains("laktozmentes") || n.contains("lactose free")) tags.add("lactose-free");
    if (n.contains("glutenmentes") || n.contains("gluten free")) tags.add("gluten-free");
    if (n.contains("cukormentes")
        || n.contains("sugar free")
        || category(n).equals("cola") && (n.contains("zero") || n.contains("pepsi max")))
      tags.add("sugar-free");
    if (n.contains("vegan")) tags.add("vegan");
    return String.join(",", tags);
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
