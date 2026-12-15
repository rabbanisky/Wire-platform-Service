package com.wireplatform.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.event.KeyValuePair;
import org.springframework.boot.json.JsonParserFactory;
import org.springframework.mock.env.MockEnvironment;

class GcpJsonLogFormatterTest {

    private final Logger logger = new LoggerContext().getLogger("test.logger");
    private final GcpJsonLogFormatter formatter = new GcpJsonLogFormatter(new MockEnvironment()
            .withProperty("spring.application.name", "user-wire-transaction")
            .withProperty("SERVICE_VERSION", "abc123")
            .withProperty("ENVIRONMENT", "production")
            .withProperty("REGION", "us-east1")
            .withProperty("TRACK", "green"));

    private LoggingEvent event(Level level, String message, Throwable thrown) {
        LoggingEvent e = new LoggingEvent(Logger.class.getName(), logger, level, message, thrown, null);
        e.setMDCPropertyMap(Map.of("request_id", "req-1", "trace_id", "0123456789abcdef0123456789abcdef"));
        return e;
    }

    private Map<String, Object> parse(LoggingEvent e) {
        String out = formatter.format(e);
        assertThat(out).endsWith("\n");
        assertThat(out.strip()).doesNotContain("\n"); // one line per event, stack traces included
        return JsonParserFactory.getJsonParser().parseMap(out);
    }

    @Test
    void writesSeverityServiceIdsAndKeyValueFields() {
        LoggingEvent e = event(Level.WARN, "wire_pending_retry", null);
        e.addKeyValuePair(new KeyValuePair("transaction_id", "T-1"));
        e.addKeyValuePair(new KeyValuePair("attempts", 2));
        e.addKeyValuePair(new KeyValuePair("reason_codes", List.of("A", "B")));
        e.addKeyValuePair(new KeyValuePair("skipped", null));

        Map<String, Object> line = parse(e);

        assertThat(line).containsEntry("severity", "WARNING").containsEntry("message", "wire_pending_retry")
                .containsEntry("service", "user-wire-transaction").containsEntry("version", "abc123")
                .containsEntry("environment", "production").containsEntry("region", "us-east1")
                .containsEntry("track", "green").containsEntry("request_id", "req-1")
                .containsEntry("trace_id", "0123456789abcdef0123456789abcdef")
                .containsEntry("transaction_id", "T-1").containsEntry("attempts", 2)
                .containsEntry("reason_codes", List.of("A", "B")).containsKey("time")
                .doesNotContainKeys("skipped", "stack_trace");
    }

    @Test
    void aKeyValueCannotOverwriteAStandardField() {
        LoggingEvent e = event(Level.INFO, "real", null);
        e.addKeyValuePair(new KeyValuePair("message", "forged"));
        e.addKeyValuePair(new KeyValuePair("severity", "ERROR"));

        assertThat(parse(e)).containsEntry("message", "real").containsEntry("severity", "INFO");
    }

    @Test
    void errorsCarryTheExceptionAndACategory() {
        Map<String, Object> line = parse(event(Level.ERROR, "boom \"quoted\"\nsecond line",
                new IllegalStateException("broken")));

        assertThat(line).containsEntry("severity", "ERROR").containsEntry("message", "boom \"quoted\"\nsecond line")
                .containsEntry("error_type", IllegalStateException.class.getName())
                .containsEntry("error_category", "unexpected");
        assertThat((String) line.get("stack_trace")).contains("broken", "GcpJsonLogFormatterTest");
    }

    @Test
    void longValuesAreCut() {
        LoggingEvent e = event(Level.INFO, "long", null);
        e.addKeyValuePair(new KeyValuePair("error", "x".repeat(5_000)));

        assertThat((String) parse(e).get("error")).hasSize(GcpJsonLogFormatter.MAX_VALUE + 3);
    }
}
