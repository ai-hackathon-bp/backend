package com.baskettwin.config;

import com.baskettwin.common.SearchDefaults;

import com.baskettwin.common.Db;
import com.baskettwin.digitaltwin.TwinService;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DemoData implements ApplicationRunner {
  private final Db db;
  private final TwinService twin;
  private final boolean enabled;

  public DemoData(Db db, TwinService twin, @Value("${app.demo}") boolean enabled) {
    this.db = db;
    this.twin = twin;
    this.enabled = enabled;
  }

  @Override
  @Transactional
  public void run(ApplicationArguments args) {
    if (!enabled || !db.rows("SELECT id FROM products LIMIT 1").isEmpty()) return;
    for (String c :
        List.of(
            "cola",
            "milk",
            "eggs",
            "bread",
            "pasta",
            "rice",
            "yogurt",
            "cheese",
            "fruit",
            "vegetables",
            "other")) db.update("INSERT INTO product_categories(id,name) VALUES(?,?)", c, c);
    String[] brands = {
      "Coca-Cola",
      "Pepsi",
      "Mizo",
      "Farmhouse",
      "Bakery",
      "Barilla",
      "Spar",
      "Tesco",
      "Milbona",
      "Local growers",
      "Alpro",
      "Biona"
    };
    for (String b : brands) db.update("INSERT INTO brands(name) VALUES(?)", b);
    Object[][] essentials = {
      {"Coca-Cola Original 1.5 L", "cola", 1, 1500, "ML", ""},
      {"Pepsi Max 1.5 L", "cola", 2, 1500, "ML", "sugar-free,vegan"},
      {"Mizo 2.8% UHT milk 1 L", "milk", 3, 1000, "ML", ""},
      {"Medium eggs · 10 pack", "eggs", 4, 10, "PIECE", ""},
      {"Whole grain bread 500 g", "bread", 5, 500, "G", "vegan"},
      {"Barilla spaghetti 500 g", "pasta", 6, 500, "G", "vegan"},
      {"Mizo lactose-free milk 1 L", "milk", 3, 1000, "ML", "lactose-free"},
      {"Pepsi Max 6 × 330 ml", "cola", 2, 330, "ML", "sugar-free,vegan"}
    };
    for (Object[] p : essentials) addProduct(p);
    db.update("UPDATE products SET multipack=6 WHERE id=8");
    String[][] groceries = {
      {"Basmati rice", "rice", "G"},
      {"Greek yogurt", "yogurt", "G"},
      {"Trappista cheese", "cheese", "G"},
      {"Gala apples", "fruit", "G"},
      {"Bananas", "fruit", "G"},
      {"Tomatoes", "vegetables", "G"},
      {"Potatoes", "vegetables", "G"},
      {"Carrots", "vegetables", "G"},
      {"Penne pasta", "pasta", "G"},
      {"White bread", "bread", "G"},
      {"Oat drink", "milk", "ML"},
      {"Mineral water", "other", "ML"},
      {"Olive oil", "other", "ML"},
      {"Oat flakes", "other", "G"},
      {"Ground coffee", "other", "G"},
      {"Frozen peas", "vegetables", "G"},
      {"Red lentils", "other", "G"},
      {"Chickpeas", "other", "G"},
      {"Dark chocolate", "other", "G"},
      {"Butter", "other", "G"}
    };
    for (int i = 0; i < 100; i++) {
      var g = groceries[i % groceries.length];
      int size = new int[] {250, 500, 750, 1000, 1500}[i / groceries.length];
      addProduct(
          new Object[] {
            g[0] + " " + size + " " + g[2].toLowerCase(),
            g[1],
            7 + (i % 6),
            size,
            g[2],
            g[0].equals("Oat drink") ? "vegan,lactose-free" : ""
          });
    }
    String[] chains = {
      "Lidl",
      "ALDI",
      "SPAR",
      "Tesco",
      "PENNY",
      "Auchan",
      "INTERSPAR",
      "CBA",
      "Coop",
      "Reál",
      "Independent"
    };
    for (String c : chains) db.update("INSERT INTO retail_chains(name) VALUES(?)", c);
    for (int s = 1; s <= 12; s++)
      db.update(
          "INSERT INTO stores(id,chain_id,name,address,latitude,longitude,synthetic,last_synced_at)"
              + " VALUES(?,?,?,?,?,?,true,CURRENT_TIMESTAMP(6))",
          s,
          (s - 1) % 11 + 1,
          chains[(s - 1) % 11] + " · Demo " + (char) ('A' + s - 1),
          "Synthetic location " + s + ", District V",
          SearchDefaults.LATITUDE + (s % 4 - 1.5) * .004,
          SearchDefaults.LONGITUDE + (s / 4 - 1) * .006);
    int[][] prices = {
      {695, 500, 1500, 800}, {595, 400, 1300, 700}, {645, 450, 1400, 750}, {695, 500, 1500, 800}
    };
    for (int s = 1; s <= 12; s++)
      for (int p = 1; p <= 108; p++) {
        if (s == 4 && (p == 4 || p == 5)) continue;
        int price = 250 + p * 19 + s * 11;
        int index = p == 1 ? 0 : p == 3 ? 1 : p == 4 ? 2 : p == 5 ? 3 : -1;
        if (index >= 0) price = s <= 4 ? prices[s - 1][index] : prices[0][index] + s * 20;
        if (p == 2) price = 550 + s * 12;
        String available = s == 5 && p == 4 ? "CONFIRMED_MISSING" : "UNKNOWN";
        long obs =
            db.insert(
                "INSERT INTO"
                    + " price_observations(product_id,store_id,source_id,external_id,amount,observed_at,valid_from,valid_until,deposit,source_url,quality,synthetic,availability)"
                    + " VALUES(?,?,'demo',?,?,CURRENT_TIMESTAMP(6),DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL"
                    + " 1 DAY),DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 30"
                    + " DAY),?,'fixture://synthetic-prices','SYNTHETIC',true,?)",
                p,
                s,
                "seed-" + s + "-" + p,
                price,
                p <= 2 ? 50 : 0,
                available);
        db.update(
            "INSERT INTO current_offers(observation_id,product_id,store_id) VALUES(?,?,?)",
            obs,
            p,
            s);
      }
    long loyalty =
        db.insert(
            "INSERT INTO"
                + " price_observations(product_id,store_id,source_id,external_id,amount,observed_at,valid_from,valid_until,membership_required,conditions,source_url,quality,synthetic)"
                + " VALUES(1,1,'demo','loyalty-demo',100,CURRENT_TIMESTAMP(6),CURRENT_TIMESTAMP(6),DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL"
                + " 30 DAY),true,'Member card required','fixture://loyalty','SYNTHETIC',true)");
    db.update(
        "INSERT INTO current_offers(observation_id,product_id,store_id) VALUES(?,1,1)", loyalty);
    db.update(
        "INSERT INTO source_sync_state(source_id,last_success,imported_count)"
            + " VALUES('demo',CURRENT_TIMESTAMP(6),1295) ON DUPLICATE KEY UPDATE"
            + " last_success=CURRENT_TIMESTAMP(6)");
  }

  private void addProduct(Object[] p) {
    long id =
        db.insert(
            "INSERT INTO"
                + " products(name,category_id,brand_id,package_amount,package_unit,dietary_tags,synthetic)"
                + " VALUES(?,?,?,?,?,?,true)",
            p[0],
            p[1],
            p[2],
            p[3],
            p[4],
            p[5]);
    db.update(
        "INSERT INTO product_identifiers(product_id,value) VALUES(?,?)",
        id,
        String.format("599%010d", id));
    db.update("INSERT INTO product_aliases(product_id,alias) VALUES(?,?)", id, p[1]);
    String hu =
        switch (p[1].toString()) {
          case "cola" -> "kóla";
          case "milk" -> "tej";
          case "bread" -> "kenyér";
          case "eggs" -> "tojás";
          case "pasta" -> "tészta";
          default -> p[0].toString();
        };
    db.update("INSERT INTO product_aliases(product_id,alias,language) VALUES(?,?,'hu')", id, hu);
  }

  public void history(long user) {
    for (int n = 1; n <= 2; n++) {
      long r =
          db.insert(
              "INSERT INTO"
                  + " receipts(user_id,store_id,store_name,purchased_at,total,status,file_hash,provider,confidence,confirmed_at,warning)"
                  + " VALUES(?,1,'Lidl · synthetic history',DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL"
                  + " ? DAY),695,'CONFIRMED',?,'SyntheticHistory',1,CURRENT_TIMESTAMP(6),'Seeded"
                  + " synthetic purchase history')",
              user,
              n * 7,
              hash("history-" + n));
      long line =
          db.insert(
              "INSERT INTO"
                  + " receipt_items(receipt_id,raw_description,normalized_description,product_id,quantity,unit_price,line_total,confidence)"
                  + " VALUES(?,'COCA COLA 1.5L','Coca-Cola Original 1.5 L',1,1,695,695,1)",
              r);
      db.update(
          "INSERT INTO receipt_item_matches(receipt_item_id,status,confirmed)"
              + " VALUES(?,'UNPLANNED_PURCHASE',true)",
          line);
      db.update(
          "INSERT INTO"
              + " purchase_events(user_id,receipt_item_id,receipt_id,product_id,category_id,intent,quantity,amount,purchased_at)"
              + " VALUES(?,?,?,1,'cola','cola',1,695,DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL ?"
              + " DAY))",
          user,
          line,
          r,
          n * 7);
    }
    twin.rebuild(user);
  }

  private String hash(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
