package com.baskettwin.product;

import java.util.*;
import java.util.regex.Pattern;

/** Shared intention gates for retrieval, default recommendations and store alternatives. */
public final class ProductIntent {
  private ProductIntent() {}

  private static boolean word(String text, String term) {
    return Pattern.compile("\\b" + Pattern.quote(term) + "\\b").matcher(text).find();
  }

  public static boolean compatible(String request, String name, String category) {
    String q = ProductNormalizer.searchText(request), n = ProductNormalizer.searchText(name);
    String family = ProductNormalizer.category(q), actual = ProductNormalizer.category(n);
    if (!family.equals("other") && !family.equals(category) && !family.equals(actual)) return false;
    if (family.equals("candy")
        && (!word(n, "szaloncukor")
            || n.matches(".*\\b(akaszto|disz|csomagolo|zacsk[oó]|hook|hanger)\\b.*"))) return false;
    if (family.equals("cold-cuts")
        && (!actual.equals("cold-cuts")
            || n.matches(
                ".*\\b(pizza|szendvics|sandwich|salata|krem|chips|teszta|croissant)\\b.*")))
      return false;
    String[][] types =
        switch (family) {
          case "cold-cuts" ->
              new String[][] {{"sonka", "ham"}, {"parizsi"}, {"szalami", "salami"}, {"mortadella"}};
          case "cheese" ->
              new String[][] {
                {"gouda"},
                {"trappista"},
                {"camembert"},
                {"brie"},
                {"edami", "edam"},
                {"mozzarella"},
                {"cheddar"},
                {"parmezan", "parmigiano"},
                {"pecorino"},
                {"grana padano"},
                {"emmentali", "emmentaler"}
              };
          case "candy" ->
              new String[][] {
                {"kokusz", "coconut"},
                {"marcipan", "marzipan"},
                {"zsele", "jelly"},
                {"karamell", "caramel"},
                {"mogyoro", "hazelnut"},
                {"mandula", "almond"},
                {"narancs", "orange"},
                {"rum"},
                {"dio", "walnut"}
              };
          default -> new String[0][];
        };
    for (var type : types)
      if (Arrays.stream(type).anyMatch(t -> stem(q, t))
          && Arrays.stream(type).noneMatch(t -> stem(n, t))) return false;
    if (family.equals("cream")) {
      if (word(q, "tejfol") && !word(n, "tejfol")) return false;
      if (word(q, "tejszin") && !word(n, "tejszin")) return false;
    }
    if (family.equals("milk")
        && !q.matches(
            ".*\\b(kakao|cocoa|csokolade|chocolate|vanilia|vanilla|eper|strawberry|nov(enyi)?|plant|zab|oat|mandula|almond)\\b.*")
        && n.matches(
            ".*\\b(kakao|cocoa|csokolade|chocolate|vanilia|vanilla|eper|strawberry|nov(enyi)?|plant|zab|oat|mandula|almond|tejberizs|dessert|por|powder)\\b.*"))
      return false;
    if (family.equals("cheese")) {
      if (word(q, "kemeny") || q.contains("hard cheese") && !q.contains("semi hard")) {
        if (word(n, "felkemeny") || n.contains("semi hard")) return false;
        if (!word(n, "kemeny")
            && !n.matches(".*\\b(parmezan|parmigiano|pecorino)\\b.*")
            && !n.contains("grana padano")
            && !n.contains("hard cheese")) return false;
      }
      if (word(q, "felkemeny") && !word(n, "felkemeny") && !n.contains("semi hard")) return false;
    }
    return true;
  }

  private static boolean stem(String text, String term) {
    return Pattern.compile("\\b" + Pattern.quote(term) + "[a-z]*\\b").matcher(text).find();
  }

  /** Only genuinely broad new families may bypass semantic substitution approval. */
  public static boolean broadRequest(String request) {
    return Set.of(
            "felvagott",
            "cold cuts",
            "deli meat",
            "szaloncukor",
            "christmas candy",
            "sajt",
            "cheese",
            "kemeny sajt",
            "hard cheese",
            "felkemeny sajt",
            "tejfol",
            "tejszin",
            "cream",
            "sour cream")
        .contains(ProductNormalizer.searchText(request));
  }

  public static double relevance(String request, String name, String category) {
    if (!compatible(request, name, category)) return -10000;
    String q = ProductNormalizer.searchText(request), n = ProductNormalizer.searchText(name);
    double score = ProductNormalizer.category(q).equals("other") ? 0 : 20;
    for (String token : new LinkedHashSet<>(Arrays.asList(q.split(" ")))) {
      if (token.length() < 3
          || token.matches(".*[0-9].*")
          || Set.of("piece", "requested").contains(token)) continue;
      if (word(n, token)) score += 30;
      else if (n.contains(token)) score += 5;
    }
    return score;
  }
}
