package com.wireplatform.publisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.bson.types.Decimal128;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ledger document -> Pub/Sub JSON message. Field names equal the BigQuery column names of
 * wire_analytics.clearance_ledger (the subscription writes with use_table_schema). checks is sent as a JSON
 * string for the JSON column; processed_at as an ISO-8601 timestamp.
 */
final class LedgerEvents {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private LedgerEvents() {
    }

    static String toMessage(Document ledger, Instant publishedAt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("transaction_id", ledger.getString("transaction_id"));
        m.put("customer_id", ledger.getString("customer_id"));
        m.put("amount", amount(ledger.get("amount")));
        m.put("currency", ledger.getString("currency"));
        m.put("status", ledger.getString("status"));
        m.put("rejection_code", ledger.getString("rejection_code"));
        m.put("settlement_id", ledger.getString("settlement_id"));
        List<Map<String, Object>> checks = new ArrayList<>();
        for (Document c : ledger.getList("checks", Document.class, List.of())) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("check", c.getString("check"));
            cm.put("passed", c.getBoolean("passed"));
            cm.put("detail", c.getString("detail"));
            checks.add(cm);
        }
        m.put("checks", JSON.writeValueAsString(checks));
        Date processed = ledger.getDate("processed_at");
        m.put("processed_at", processed == null ? null : processed.toInstant().toString());
        m.put("region", ledger.getString("region"));
        m.put("published_at", publishedAt.toString());
        return JSON.writeValueAsString(m);
    }

    static BigDecimal amount(Object a) {
        if (a instanceof Decimal128 d) {
            return d.bigDecimalValue();
        }
        return a == null ? null : new BigDecimal(String.valueOf(a));
    }
}
