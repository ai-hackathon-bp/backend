package com.baskettwin.shopping;

import com.baskettwin.common.Db;
import com.baskettwin.pricing.BasketCalculator;
import com.baskettwin.product.*;
import java.util.*;
import java.util.regex.*;

public final class SubstitutionRules {
  private SubstitutionRules() {}

  public record Match(int score, String type, String reason, boolean needsSemantic) {}

  public static boolean allowed(Map<String, Object> item) {
    if (item.get("substitutionAllowed") != null) return Db.bool(item, "substitutionAllowed");
    return Db.str(item, "brandHint").isBlank() && !Db.bool(item, "explicitChoice");
  }

  public static Match match(
      Map<String, Object> item,
      Map<String, Object> preferred,
      Map<String, Object> p,
      String global) {
    String category = Db.str(item, "categoryId"),
        name = ProductNormalizer.normalize(Db.str(p, "name"));
    String requested =
        ProductNormalizer.normalize(Db.str(item, "rawText") + " " + Db.str(item, "intent"));
    if (!ProductIntent.compatible(requested, Db.str(p, "name"), Db.str(p, "categoryId")))
      return null;
    if (!Db.bool(p, "packageKnown")
        || !Db.bool(p, "catalogActive")
        || p.get("mergedIntoProductId") != null) return null;
    if (!category.equals("other") && !category.equals(Db.str(p, "categoryId"))) return null;
    // Retailer titles containing "Wiener" can misclassify Viennese coffee as frankfurters.
    if (category.equals("frankfurter") && name.matches(".*\\b(kave|kaffee|coffee)\\b.*"))
      return null;
    String requirements = global + "," + Db.str(item, "dietaryConstraints");
    for (String tag : requirements.split(","))
      if (!tag.isBlank()
          && !Arrays.asList(Db.str(p, "dietaryTags").split(",")).contains(tag.trim())) return null;
    try {
      BasketCalculator.quantityMultiplier(
          Db.money(item, "quantity"),
          Db.str(item, "unit"),
          Db.money(p, "packageAmount"),
          Db.str(p, "packageUnit"),
          ((Number) p.get("multipack")).intValue(),
          Db.bool(p, "variableWeight"));
    } catch (IllegalArgumentException ex) {
      return null;
    }
    if (category.equals("milk")) {
      boolean plant =
          name.matches(
              ".*\\b(almond|mandula|zab|oat|soy|szoja|kokusz|coconut|rizsital|nov(enyi)?|plant)\\b.*");
      boolean wantsPlant =
          requested.matches(".*\\b(almond|mandula|zab|oat|soy|szoja|kokusz|coconut|plant)\\b.*")
              || requirements.contains("vegan");
      if (plant != wantsPlant) return null;
      if (name.matches(
              ".*\\b(csokolade|chocolate|kakao|cocoa|vanilla|vanilia|eper|strawberry|cream|tejszin|dessert|tejberizs|por|powder)\\b.*")
          && !requested.matches(
              ".*\\b(csokolade|chocolate|kakao|cocoa|vanilla|vanilia|eper|strawberry|por|powder)\\b.*"))
        return null;
    }
    String[][] explicitTypes = {
      {"apple", "alma"},
      {"banana", "banan"},
      {"potato", "burgonya", "krumpli"},
      {"tomato", "paradicsom"},
      {"onion", "hagyma"},
      {"cherry", "cseresznye", "meggy"},
      {"lemon", "citrom"},
      {"lime"},
      {"orange", "narancs"},
      {"vanilla", "vanilia"},
      {"strawberry", "eper"},
      {"chocolate", "csokolade"},
      {"rye", "rozs"},
      {"wholegrain", "teljes kiorlesu"},
      {"sliced", "szeletelt"},
      {"chicken", "csirke"},
      {"turkey", "pulyka"},
      {"pork", "sertes"},
      {"spaghetti", "spagetti"},
      {"penne"},
      {"basmati"},
      {"brown rice", "barna rizs"},
      {"caffeine free", "koffeinmentes"},
      {"uht"},
      {"esl"}
    };
    for (var type : explicitTypes)
      if (Arrays.stream(type).anyMatch(t -> word(requested, t))
          && Arrays.stream(type).noneMatch(t -> word(name, t))) return null;
    boolean broadCategory =
        !Set.of("milk", "cola", "bread", "frankfurter").contains(category)
            && !ProductIntent.broadRequest(Db.str(item, "rawText"));
    String explicitFat = fat(Db.str(item, "rawText"));
    if (!explicitFat.isEmpty() && !explicitFat.equals(fat(Db.str(p, "name")))) return null;
    if (requested.matches(".*\\b(zero|max|cukormentes|sugar free)\\b.*")
        && !Db.str(p, "dietaryTags").contains("sugar-free")) return null;
    if (preferred != null && Db.id(preferred, "id") == Db.id(p, "id"))
      return new Match(100, "EXACT_PRODUCT", "Your preferred product", false);
    if (!allowed(item)) return null;
    String hint = ProductNormalizer.normalize(Db.str(item, "brandHint"));
    if (!hint.isBlank() && item.get("substitutionAllowed") == null && !name.contains(hint))
      return null;
    if (preferred == null)
      return new Match(
          60,
          "RELAXED_PREFERENCE",
          "Compatible with the shopping intention; no preferred product",
          broadCategory);
    boolean sameBrand =
        ProductIdentity.knownBrand(Db.str(p, "brand"))
            && ProductNormalizer.normalize(Db.str(p, "brand"))
                .equals(ProductNormalizer.normalize(Db.str(preferred, "brand")));
    boolean sameVariant = features(p).equals(features(preferred));
    if (sameBrand && sameVariant)
      return new Match(
          90,
          "SAME_BRAND_VARIANT",
          "Same brand and variant in a compatible package",
          broadCategory);
    if (sameVariant)
      return new Match(
          75, "EQUIVALENT_PRODUCT", "Equivalent product from another brand", broadCategory);
    return new Match(
        60, "RELAXED_PREFERENCE", "Compatible alternative with a different soft preference", true);
  }

  private static boolean word(String text, String term) {
    return Pattern.compile("\\b" + Pattern.quote(term) + "\\b").matcher(text).find();
  }

  public static String fat(String s) {
    var m = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*%").matcher(s);
    return m.find()
        ? new java.math.BigDecimal(m.group(1).replace(',', '.'))
            .stripTrailingZeros()
            .toPlainString()
        : "";
  }

  public static String features(Map<String, Object> p) {
    String n = ProductNormalizer.normalize(Db.str(p, "name"));
    var features = new TreeSet<String>();
    features.add(fat(Db.str(p, "name")));
    features.add(Db.str(p, "dietaryTags"));
    for (String variant :
        List.of(
            "zero",
            "max",
            "uht",
            "esl",
            "szeletelt",
            "sliced",
            "teljes",
            "whole",
            "rozs",
            "rye",
            "fustolt",
            "smoked",
            "csirke",
            "chicken",
            "pulyka",
            "turkey",
            "sertes",
            "pork",
            "vanilia",
            "vanilla",
            "citrom",
            "lemon",
            "lime",
            "cherry",
            "cseresznye",
            "meggy",
            "alma",
            "apple",
            "narancs",
            "orange",
            "eper",
            "strawberry",
            "banan",
            "banana",
            "csokolade",
            "chocolate",
            "kakao",
            "cocoa",
            "koffeinmentes",
            "caffeine free"))
      if (n.matches(".*\\b" + variant + "\\b.*"))
        features.add(
            switch (variant) {
              case "max" -> "zero";
              case "sliced" -> "szeletelt";
              case "whole" -> "teljes";
              case "rye" -> "rozs";
              case "smoked" -> "fustolt";
              case "chicken" -> "csirke";
              case "turkey" -> "pulyka";
              case "pork" -> "sertes";
              case "vanilla" -> "vanilia";
              case "lemon" -> "citrom";
              case "cherry" -> "cseresznye";
              case "apple" -> "alma";
              case "orange" -> "narancs";
              case "strawberry" -> "eper";
              case "banana" -> "banan";
              case "chocolate" -> "csokolade";
              case "cocoa" -> "kakao";
              case "caffeine free" -> "koffeinmentes";
              default -> variant;
            });
    return features.toString();
  }
}
