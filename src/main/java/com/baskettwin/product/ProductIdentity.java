package com.baskettwin.product;

import com.baskettwin.common.Db;
import com.baskettwin.ingestion.live.LiveCatalog;
import com.baskettwin.pricing.BasketCalculator;
import java.math.BigDecimal;
import java.util.*;

/**
 * Identity is deliberately stricter than shopping equivalence. Missing attributes never prove
 * identity.
 */
public final class ProductIdentity {
  private ProductIdentity() {}

  public static String verifiedGtin(String input) {
    if (input == null || !input.matches("(?:[0-9]{8}|[0-9]{12,14})")) return null;
    if (input.chars().allMatch(c -> c == '0')) return null;
    int sum = 0;
    for (int i = input.length() - 2, weight = 3; i >= 0; i--, weight = 4 - weight)
      sum += (input.charAt(i) - '0') * weight;
    if ((10 - sum % 10) % 10 != input.charAt(input.length() - 1) - '0') return null;
    String normalized = "0".repeat(14 - input.length()) + input;
    // GS1 restricted-circulation prefixes are retailer/local codes, not global identity proof.
    String prefix =
        normalized.startsWith("000000") ? normalized.substring(6, 9) : normalized.substring(1, 4);
    if (prefix.compareTo("020") >= 0 && prefix.compareTo("029") <= 0
        || prefix.compareTo("040") >= 0 && prefix.compareTo("049") <= 0
        || prefix.compareTo("200") >= 0 && prefix.compareTo("299") <= 0) return null;
    return normalized;
  }

  public static boolean knownBrand(String brand) {
    String b = ProductNormalizer.normalize(brand);
    return !b.isBlank()
        && !Set.of("not specified by source", "unknown", "generic", "no name").contains(b);
  }

  public static String variant(String name) {
    return ProductNormalizer.normalize(
        name.replaceAll(
            "(?i)(?:\\d+\\s*[x×]\\s*)?\\d+(?:[.,]\\d+)?\\s*(kg|ml|g|l|db|pcs)\\b", " "));
  }

  public static String key(Map<String, Object> p) {
    if (!knownBrand(Db.str(p, "brand"))
        || !Db.bool(p, "packageKnown")
        || Db.bool(p, "variableWeight")
        || ambiguousName(Db.str(p, "name"))) return null;
    String name = variant(Db.str(p, "name"));
    String brand = ProductNormalizer.normalize(Db.str(p, "brand"));
    name = name.replace(brand, " ").trim().replaceAll("\\s+", " ");
    if (name.isBlank()) return null;
    var synonyms =
        Map.of(
            "tej",
            "milk",
            "szeletelt",
            "sliced",
            "szensavas",
            "sparkling",
            "cukormentes",
            "sugarfree",
            "laktozmentes",
            "lactosefree");
    name =
        Arrays.stream(name.split(" "))
            .map(token -> synonyms.getOrDefault(token, token))
            .sorted()
            .collect(java.util.stream.Collectors.joining(" "));
    String dimension;
    BigDecimal size;
    try {
      dimension = BasketCalculator.dimension(Db.str(p, "packageUnit"));
      size = BasketCalculator.base(Db.money(p, "packageAmount"), Db.str(p, "packageUnit"));
    } catch (IllegalArgumentException ex) {
      return null;
    }
    var tags = new TreeSet<>(Arrays.asList(Db.str(p, "dietaryTags").split(",")));
    return LiveCatalog.hash(
        brand
            + "|"
            + Db.str(p, "categoryId")
            + "|"
            + name
            + "|"
            + size.stripTrailingZeros().toPlainString()
            + "|"
            + dimension
            + "|"
            + p.get("multipack")
            + "|"
            + tags
            + "|"
            + Db.bool(p, "synthetic"));
  }

  private static boolean ambiguousName(String name) {
    return ProductNormalizer.normalize(name).matches(".*\\b(vagy|or)\\b.*");
  }

  public static boolean gtinCompatible(Map<String, Object> a, Map<String, Object> b) {
    if (!knownBrand(Db.str(a, "brand"))
        || !knownBrand(Db.str(b, "brand"))
        || !Db.bool(a, "packageKnown")
        || !Db.bool(b, "packageKnown")
        || ambiguousName(Db.str(a, "name"))
        || ambiguousName(Db.str(b, "name"))) return false;
    return ProductNormalizer.normalize(Db.str(a, "brand"))
            .equals(ProductNormalizer.normalize(Db.str(b, "brand")))
        && Objects.equals(a.get("categoryId"), b.get("categoryId"))
        && !Db.str(a, "categoryId").equals("other")
        && BasketCalculator.dimension(Db.str(a, "packageUnit"))
            .equals(BasketCalculator.dimension(Db.str(b, "packageUnit")))
        && BasketCalculator.base(Db.money(a, "packageAmount"), Db.str(a, "packageUnit"))
                .compareTo(
                    BasketCalculator.base(Db.money(b, "packageAmount"), Db.str(b, "packageUnit")))
            == 0
        && Db.id(a, "multipack") == Db.id(b, "multipack")
        && Db.bool(a, "variableWeight") == Db.bool(b, "variableWeight")
        && com.baskettwin.shopping.SubstitutionRules.features(a)
            .equals(com.baskettwin.shopping.SubstitutionRules.features(b));
  }

  public static String privateChain(String brand) {
    return switch (ProductNormalizer.normalize(brand)) {
      case "pilos", "milbona", "pikok", "freeway" -> "Lidl";
      case "milfina", "cucina nobile", "rio d oro" -> "Aldi";
      case "sissy" -> "Penny";
      case "tesco" -> "Tesco";
      case "spar", "s budget" -> "SPAR";
      default -> null;
    };
  }
}
