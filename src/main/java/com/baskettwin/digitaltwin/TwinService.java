package com.baskettwin.digitaltwin;

import com.baskettwin.ai.contract.PreferenceInferenceProvider;
import com.baskettwin.ai.dto.AiModels.*;
import com.baskettwin.common.Db;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TwinService {
  private final Db db;
  @org.springframework.beans.factory.annotation.Autowired private ProfileService profiles;
  private final PreferenceInferenceProvider inference;

  public TwinService(Db db, PreferenceInferenceProvider inference) {
    this.db = db;
    this.inference = inference;
  }

  @Transactional
  public void rebuild(long user) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
    db.update("DELETE FROM twin_preferences WHERE user_id=? AND source='INFERRED'", user);
    db.update("DELETE FROM user_intent_aliases WHERE user_id=?", user);
    db.update("DELETE FROM twin_semantic_profiles WHERE user_id=?", user);
    db.update("DELETE FROM substitution_semantic_cache WHERE user_id=?", user);
    var events =
        db.rows(
            "SELECT e.*,r.confirmed_at,m.status FROM purchase_events e JOIN receipt_item_matches m"
                + " ON m.receipt_item_id=e.receipt_item_id JOIN receipts r ON r.id=e.receipt_id"
                + " JOIN digital_twins t ON t.user_id=e.user_id WHERE e.user_id=? AND (t.reset_at"
                + " IS NULL OR r.confirmed_at>t.reset_at) ORDER BY e.purchased_at DESC",
            user);
    var grouped = new LinkedHashMap<Long, List<Map<String, Object>>>();
    for (var e : events)
      if (!"SUBSTITUTION".equals(e.get("status")) && !Db.bool(e, "contextualSubstitution"))
        grouped.computeIfAbsent(Db.id(e, "productId"), x -> new ArrayList<>()).add(e);
    for (var group : grouped.values()) {
      var first = group.getFirst();
      var receipts = group.stream().map(e -> Db.id(e, "receiptId")).distinct().toList();
      double recency =
          group.stream()
              .mapToDouble(
                  e -> {
                    var date = ((java.sql.Timestamp) e.get("purchasedAt")).toInstant();
                    double days =
                        Math.max(
                            0, java.time.Duration.between(date, java.time.Instant.now()).toDays());
                    return Math.exp(-days / 90);
                  })
              .average()
              .orElse(0);
      var p =
          inference
              .infer(
                  List.of(
                      new Observation(
                          Db.id(first, "productId"),
                          Db.str(first, "categoryId"),
                          receipts.size(),
                          recency,
                          receipts)))
              .getFirst();
      long id =
          db.insert(
              "INSERT INTO"
                  + " twin_preferences(user_id,category_id,product_id,source,score,confidence,observation_count,last_observed_at)"
                  + " VALUES(?,?,?,'INFERRED',?,?,?,?)",
              user,
              p.category(),
              p.productId(),
              p.score()
                  * (group.stream().allMatch(e -> "SUBSTITUTION".equals(e.get("status")))
                      ? .15
                      : 1),
              p.metadata().confidence(),
              p.count(),
              first.get("purchasedAt"));
      for (var e : group) {
        db.update(
            "INSERT INTO preference_evidence(preference_id,purchase_event_id) VALUES(?,?)",
            id,
            Db.id(e, "id"));
        String intent = Db.str(e, "intent");
        if (!intent.isBlank()
            && !"SUBSTITUTION".equals(e.get("status"))
            && !Db.bool(e, "contextualSubstitution"))
          db.update(
              "INSERT INTO user_intent_aliases(user_id,intent,product_id) VALUES(?,?,?) ON"
                  + " DUPLICATE KEY UPDATE observations=observations+1",
              user,
              intent,
              p.productId());
      }
    }
    db.update(
        "UPDATE digital_twins SET version=version+1,updated_at=CURRENT_TIMESTAMP(6) WHERE"
            + " user_id=?",
        user);
    enqueue(user);
  }

  public void enqueue(long user) {
    db.update(
        "INSERT INTO twin_learning_jobs(user_id,target_version) SELECT user_id,version FROM"
            + " digital_twins WHERE user_id=? ON DUPLICATE KEY UPDATE"
            + " target_version=VALUES(target_version),status='PENDING',attempts=0,error_reason=NULL,available_at=CURRENT_TIMESTAMP(6),updated_at=CURRENT_TIMESTAMP(6)",
        user);
  }

  public List<Map<String, Object>> preferences(long user) {
    var result =
        db.rows(
            "SELECT t.*,p.name product_name,p.package_amount,p.package_unit,b.name brand FROM"
                + " twin_preferences t JOIN products p ON p.id=t.product_id JOIN brands b ON"
                + " b.id=p.brand_id WHERE t.user_id=? ORDER BY t.category_id,(t.source='EXPLICIT')"
                + " DESC,t.score DESC",
            user);
    var evidence =
        db.rows(
            "SELECT pe.preference_id,e.receipt_id FROM preference_evidence pe JOIN purchase_events"
                + " e ON e.id=pe.purchase_event_id WHERE e.user_id=?",
            user);
    for (var p : result)
      p.put(
          "evidenceReceiptIds",
          evidence.stream()
              .filter(e -> Db.id(e, "preferenceId") == Db.id(p, "id"))
              .map(e -> Db.id(e, "receiptId"))
              .distinct()
              .toList());
    return result;
  }

  public Map<String, Object> profile(long user) {
    var p = new LinkedHashMap<String, Object>();
    p.put("preferences", preferences(user));
    p.put(
        "summary",
        db.one(
            "SELECT COUNT(*) receipt_count,COALESCE(AVG(total),0)"
                + " average_spending,COALESCE(SUM(total),0) total_spending,MIN(purchased_at)"
                + " first_purchase,MAX(purchased_at) latest_purchase FROM receipts WHERE user_id=?"
                + " AND status='CONFIRMED'",
            user));
    p.put("twin", db.one("SELECT * FROM digital_twins WHERE user_id=?", user));
    p.put(
        "rejections",
        db.rows(
            "SELECT f.*,p.name product_name FROM user_product_feedback f JOIN products p ON"
                + " p.id=f.product_id WHERE f.user_id=?",
            user));
    p.put(
        "confidenceNote", "Confidence is an uncalibrated heuristic based on confirmed purchases.");
    profiles.enrich(user, p);
    return p;
  }

  @Transactional
  public void reset(long user) {
    db.one("SELECT version FROM catalog_revision WHERE id=1 FOR UPDATE");

    db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
    db.update("DELETE FROM twin_semantic_profiles WHERE user_id=?", user);
    db.update("DELETE FROM substitution_semantic_cache WHERE user_id=?", user);
    db.update("DELETE FROM twin_learning_jobs WHERE user_id=?", user);
    db.update("DELETE FROM twin_association_overrides WHERE user_id=?", user);
    db.update("DELETE FROM twin_brand_preferences WHERE user_id=?", user);
    db.update("DELETE FROM twin_store_favorites WHERE user_id=?", user);
    db.update("DELETE FROM twin_preferences WHERE user_id=?", user);
    db.update("DELETE FROM user_product_feedback WHERE user_id=?", user);
    db.update("DELETE FROM user_intent_aliases WHERE user_id=?", user);
    db.update(
        "UPDATE digital_twins SET"
            + " reset_at=CURRENT_TIMESTAMP(6),version=version+1,updated_at=CURRENT_TIMESTAMP(6)"
            + " WHERE user_id=?",
        user);
    db.update(
        "INSERT INTO preference_events(user_id,description) VALUES(?,'Preferences reset. Older"
            + " receipts are excluded from future inference.')",
        user);
  }
}
