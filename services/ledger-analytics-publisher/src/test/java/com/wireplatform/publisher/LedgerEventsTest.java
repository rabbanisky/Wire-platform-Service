package com.wireplatform.publisher;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class LedgerEventsTest {

    @Test
    void mapsLedgerDocumentToBigQueryRow() {
        Document ledger = new Document("_id", "T-1").append("transaction_id", "T-1").append("customer_id", "C-1")
                .append("amount", new Decimal128(new BigDecimal("1250.50"))).append("currency", "CAD")
                .append("status", "REJECTED").append("rejection_code", "DAILY_CAP").append("settlement_id", null)
                .append("checks", List.of(new Document("check", "DAILY_CAP").append("passed", false).append("detail", "over")))
                .append("processed_at", Date.from(Instant.parse("2026-01-02T03:04:05Z"))).append("region", "us-central1");

        JsonNode row = JsonMapper.builder().build().readTree(LedgerEvents.toMessage(ledger, Instant.parse("2026-01-02T03:04:06Z")));

        assertThat(row.get("transaction_id").asString()).isEqualTo("T-1");
        assertThat(row.get("amount").decimalValue()).isEqualByComparingTo("1250.50");
        assertThat(row.get("rejection_code").asString()).isEqualTo("DAILY_CAP");
        assertThat(row.get("settlement_id").isNull()).isTrue();
        assertThat(row.get("checks").isString()).isTrue();
        assertThat(row.get("checks").asString()).contains("\"check\":\"DAILY_CAP\"");
        assertThat(row.get("processed_at").asString()).isEqualTo("2026-01-02T03:04:05Z");
        assertThat(row.get("region").asString()).isEqualTo("us-central1");
    }
}
