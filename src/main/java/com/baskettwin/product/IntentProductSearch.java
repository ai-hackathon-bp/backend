package com.baskettwin.product;

import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.stereotype.Service;

/** Rank within an intention before limiting results, independent of shop count. */
@Service
public class IntentProductSearch {
  private final Db db;

  @org.springframework.beans.factory.annotation.Value("${app.live.catalog:false}")
  private boolean live;

  public IntentProductSearch(Db db) {
    this.db = db;
  }

  public List<Map<String, Object>> search(String request, String category) {
    var tokens =
        Arrays.stream(ProductNormalizer.searchText(request).split(" "))
            .filter(t -> t.length() >= 3 && !t.matches(".*[0-9].*"))
            .distinct()
            .limit(8)
            .toList();
    var args = new ArrayList<Object>();
    args.add(category);
    String score = "0";
    for (String token : tokens) {
      score += "+CASE WHEN p.name LIKE ? THEN 30 ELSE 0 END";
      args.add("%" + token + "%");
    }
    return db
        .rows(
            "SELECT p.*,b.name brand,EXISTS(SELECT 1 FROM external_product_mappings m WHERE"
                + " m.product_id=p.id AND m.source_id='gvh') gvh_quoteable FROM products p JOIN"
                + " brands b ON b.id=p.brand_id WHERE p.catalog_active=TRUE AND"
                + " p.merged_into_product_id IS NULL AND p.category_id=?"
                + (live ? " AND p.synthetic=FALSE" : "")
                + " ORDER BY ("
                + score
                + ") DESC,p.price_eligible DESC,p.id LIMIT 160",
            args.toArray())
        .stream()
        .filter(p -> ProductIntent.compatible(request, Db.str(p, "name"), Db.str(p, "categoryId")))
        .filter(
            p ->
                !category.equals("other")
                    || ProductIntent.relevance(request, Db.str(p, "name"), category) > 0)
        .sorted(
            Comparator.<Map<String, Object>>comparingDouble(
                    p -> ProductIntent.relevance(request, Db.str(p, "name"), category))
                .reversed())
        .limit(96)
        .toList();
  }
}
