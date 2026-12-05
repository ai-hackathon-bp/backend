package com.baskettwin.ai.ollama;

import com.baskettwin.common.Db;
import com.baskettwin.product.ProductNormalizer;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable, versioned semantic work; model I/O never runs in the receipt transaction. */
@Service
@ConditionalOnExpression("'${app.ai-provider}' == 'ollama' or '${app.ai-provider}' == 'openrouter'")
public class SemanticTwinLearning {
  private final Db db;
  private final ModelClient client;
  private final ObjectMapper json;
  private final TransactionTemplate tx;

  public SemanticTwinLearning(
      Db db, ModelClient client, ObjectMapper json, TransactionTemplate tx) {
    this.db = db;
    this.client = client;
    this.json = json;
    this.tx = tx;
  }

  @Scheduled(fixedDelayString = "${app.twin.learning-poll-ms:5000}", initialDelay = 10000)
  public void work() {
    db.update(
        "UPDATE twin_learning_jobs SET status=IF(attempts>=3,'FAILED','PENDING'),"
            + " error_reason='Interrupted learning attempt; confirmed evidence remains saved.',"
            + " updated_at=CURRENT_TIMESTAMP(6) WHERE status='RUNNING' AND"
            + " updated_at<CURRENT_TIMESTAMP(6)-INTERVAL 5 MINUTE");
    var jobs =
        db.rows(
            "SELECT * FROM twin_learning_jobs WHERE status='PENDING' AND"
                + " available_at<=CURRENT_TIMESTAMP(6) AND attempts<3 ORDER BY updated_at LIMIT 1");
    if (jobs.isEmpty()) return;
    long user = Db.id(jobs.getFirst(), "userId"), version = Db.id(jobs.getFirst(), "targetVersion");
    if (db.update(
            "UPDATE twin_learning_jobs SET"
                + " status='RUNNING',attempts=attempts+1,updated_at=CURRENT_TIMESTAMP(6) WHERE"
                + " user_id=? AND target_version=? AND status='PENDING'",
            user,
            version)
        != 1) return;
    try {
      learn(user, version);
    } catch (Exception ex) {
      db.update(
          "UPDATE twin_learning_jobs SET"
              + " status=IF(attempts>=3,'FAILED','PENDING'),available_at=CURRENT_TIMESTAMP(6)+INTERVAL"
              + " 30 SECOND,error_reason='Semantic learning unavailable; confirmed evidence remains"
              + " saved.',updated_at=CURRENT_TIMESTAMP(6) WHERE user_id=? AND target_version=?",
          user,
          version);
    }
  }

  public void learn(long user, long version) throws Exception {
    var evidence =
        db.rows(
            "SELECT"
                + " e.product_id,e.receipt_id,e.intent,e.category_id,e.contextual_substitution,e.preferred_product_id,e.recommended_product_id,e.substitution_reason,e.substitute_accepted,p.name,p.dietary_tags,p.package_amount,p.package_unit,b.name"
                + " brand,m.status FROM purchase_events e JOIN products p ON p.id=e.product_id JOIN"
                + " brands b ON b.id=p.brand_id JOIN receipts r ON r.id=e.receipt_id JOIN"
                + " receipt_item_matches m ON m.receipt_item_id=e.receipt_item_id JOIN"
                + " digital_twins t ON t.user_id=e.user_id WHERE e.user_id=? AND (t.reset_at IS"
                + " NULL OR r.confirmed_at>t.reset_at) ORDER BY e.purchased_at DESC,e.id DESC LIMIT"
                + " 100",
            user);
    var patterns = new ArrayList<Map<String, Object>>();
    if (!evidence.isEmpty()) {
      var schema =
          AiJson.object(
              "patterns",
              AiJson.array(
                  AiJson.object(
                      "productId",
                      AiJson.string(),
                      "intent",
                      AiJson.string(),
                      "kind",
                      AiJson.enumeration(
                          "USUAL_PRODUCT",
                          "BRAND_VARIANT",
                          "PACKAGE",
                          "INTENT_ASSOCIATION",
                          "ACCEPTED_ALTERNATIVE"),
                      "receiptIds",
                      AiJson.array(AiJson.string()))));
      var response =
          client.chat(
              "Analyze ONLY this owner's confirmed purchases. Infer up to 8 useful shopping-intent"
                  + " associations and product/brand/variant/package patterns. Recognize"
                  + " Hungarian/English synonyms, normalize intent labels, and distinguish"
                  + " occasional purchases from repeated choices. Every pattern must cite supplied"
                  + " receipts that actually contain its product. A SUBSTITUTION is not evidence of"
                  + " preference. A contextual_substitution or SUBSTITUTION can only support"
                  + " ACCEPTED_ALTERNATIVE, never usual product, brand or intent preference. Use"
                  + " the original intent, preferred and recommended IDs and reason as context."
                  + " Never infer health, religion, income, personality or dietary restrictions. Do"
                  + " not invent facts; empty patterns are valid. Return only the schema.",
              Map.of("confirmedPurchases", evidence),
              null,
              schema);
      var proposed = response.path("patterns");
      if (!proposed.isArray() || proposed.size() > 8) throw OllamaClient.invalid();
      var seen = new HashSet<String>();
      for (var p : proposed) {
        long product = Long.parseLong(AiJson.text(p, "productId", 20, false));
        String intent = ProductNormalizer.normalize(AiJson.text(p, "intent", 100, false));
        var productEvidence =
            evidence.stream()
                .filter(
                    e ->
                        Db.id(e, "productId") == product
                            && ("ACCEPTED_ALTERNATIVE".equals(p.path("kind").asText())
                                ? (Db.bool(e, "contextualSubstitution")
                                    || "SUBSTITUTION".equals(e.get("status")))
                                : (!Db.bool(e, "contextualSubstitution")
                                    && !"SUBSTITUTION".equals(e.get("status")))))
                .toList();
        if (productEvidence.isEmpty() || !seen.add(intent + ":" + product)) continue;
        var validIds = productEvidence.stream().map(e -> Db.id(e, "receiptId")).distinct().toList();
        var receipts = new ArrayList<Long>();
        if (!p.path("receiptIds").isArray()) throw OllamaClient.invalid();
        for (var id : p.path("receiptIds")) {
          long n = Long.parseLong(id.asText());
          if (!validIds.contains(n)) throw OllamaClient.invalid();
          if (!receipts.contains(n)) receipts.add(n);
        }
        if (receipts.isEmpty()) continue;
        // A semantic alias must still belong to the observed product category.
        String category = Db.str(productEvidence.getFirst(), "categoryId"),
            inferred = ProductNormalizer.category(intent);
        if (!inferred.equals("other") && !category.equals(inferred)) continue;
        patterns.add(
            Map.of(
                "productId",
                product,
                "intent",
                intent,
                "kind",
                AiJson.text(p, "kind", 30, false),
                "receiptIds",
                receipts,
                "observationCount",
                validIds.size(),
                "strength",
                validIds.size() >= 3
                    ? "REPEATED"
                    : validIds.size() == 2 ? "EMERGING" : "OCCASIONAL",
                "productName",
                Db.str(productEvidence.getFirst(), "name")));
      }
    }
    var receiptIds = evidence.stream().map(e -> Db.id(e, "receiptId")).distinct().toList();
    String summary =
        receiptIds.isEmpty()
            ? "Your Twin is ready to learn from receipts you review and confirm."
            : "Based on "
                + receiptIds.size()
                + " confirmed receipts, your Twin recognized "
                + patterns.size()
                + " shopping patterns. You can change every association.";
    String encoded = json.writeValueAsString(patterns), ids = json.writeValueAsString(receiptIds);
    tx.executeWithoutResult(
        status -> {
          db.one("SELECT id FROM users WHERE id=? FOR UPDATE", user);
          if (Db.id(db.one("SELECT version FROM digital_twins WHERE user_id=?", user), "version")
              != version) {
            db.update(
                "UPDATE twin_learning_jobs SET status='SUPERSEDED' WHERE user_id=? AND"
                    + " target_version=?",
                user,
                version);
            return;
          }
          db.update(
              "INSERT INTO"
                  + " twin_semantic_profiles(user_id,twin_version,provider,summary,patterns,evidence_receipt_ids)"
                  + " VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE"
                  + " twin_version=VALUES(twin_version),provider=VALUES(provider),summary=VALUES(summary),patterns=VALUES(patterns),evidence_receipt_ids=VALUES(evidence_receipt_ids),updated_at=CURRENT_TIMESTAMP(6)",
              user,
              version,
              client.provider(),
              summary,
              encoded,
              ids);
          db.update(
              "UPDATE twin_learning_jobs SET"
                  + " status='COMPLETE',error_reason=NULL,updated_at=CURRENT_TIMESTAMP(6) WHERE"
                  + " user_id=? AND target_version=?",
              user,
              version);
        });
  }
}
