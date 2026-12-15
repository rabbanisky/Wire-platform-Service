package com.wireplatform.common.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import com.wireplatform.common.web.Correlation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.event.KeyValuePair;
import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.StructuredLogFormatter;
import org.springframework.core.env.Environment;

/**
 * One JSON object per log line, using the field names Cloud Logging reads: {@code severity}, {@code time} and
 * {@code message}. Key-value pairs added with SLF4J's {@code addKeyValue} become top-level fields. The schema is
 * described in docs/OBSERVABILITY-ARCHITECTURE.md.
 */
public class GcpJsonLogFormatter implements StructuredLogFormatter<ILoggingEvent> {

    static final int MAX_VALUE = 1_000;
    static final int MAX_STACK = 16_000;

    private final JsonWriter<Map<String, Object>> writer = JsonWriter.<Map<String, Object>>standard().withNewLineAtEnd();
    private final Map<String, String> service = new LinkedHashMap<>();

    public GcpJsonLogFormatter(Environment env) {
        service.put("service", env.getProperty("spring.application.name", "wire"));
        service.put("version", env.getProperty("SERVICE_VERSION", "dev"));
        service.put("environment", env.getProperty("ENVIRONMENT", "local"));
        service.put("region", env.getProperty("REGION", "local"));
        service.put("track", env.getProperty("TRACK", "blue"));
    }

    @Override
    public String format(ILoggingEvent event) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("time", event.getInstant().toString());
        line.put("severity", severity(event.getLevel()));
        line.put("message", event.getFormattedMessage());
        line.put("logger", event.getLoggerName());
        line.put("thread", event.getThreadName());
        line.putAll(service);
        Map<String, String> mdc = event.getMDCPropertyMap();
        for (String key : List.of(Correlation.MDC_REQUEST_ID, Correlation.MDC_TRACE_ID)) {
            if (mdc.get(key) != null) {
                line.put(key, mdc.get(key));
            }
        }
        if (event.getKeyValuePairs() != null) {
            for (KeyValuePair pair : event.getKeyValuePairs()) {
                if (pair.value != null) {
                    line.putIfAbsent(pair.key, value(pair.value));
                }
            }
        }
        IThrowableProxy thrown = event.getThrowableProxy();
        if (thrown != null) {
            line.putIfAbsent("error_type", thrown.getClassName());
            if (event.getLevel() == Level.ERROR) {
                line.putIfAbsent("error_category", "unexpected"); // e.g. the container's own report of a 500
            }
            line.put("stack_trace", truncate(ThrowableProxyUtil.asString(thrown), MAX_STACK));
        }
        return writer.writeToString(line);
    }

    /** Numbers, booleans and lists keep their JSON type; anything else is text, cut at {@link #MAX_VALUE}. */
    private static Object value(Object v) {
        if (v instanceof Number || v instanceof Boolean || v instanceof List<?>) {
            return v;
        }
        return truncate(v.toString(), MAX_VALUE);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    private static String severity(Level level) {
        return switch (level.toInt()) {
            case Level.ERROR_INT -> "ERROR";
            case Level.WARN_INT -> "WARNING";
            case Level.INFO_INT -> "INFO";
            default -> "DEBUG";
        };
    }
}
