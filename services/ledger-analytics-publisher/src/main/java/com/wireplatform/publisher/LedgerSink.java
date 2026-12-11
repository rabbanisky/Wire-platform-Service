package com.wireplatform.publisher;

/** Where ledger events go. publish() returns only once the event is durably accepted (or throws). */
public interface LedgerSink extends AutoCloseable {

    void publish(String json, String orderingKey) throws Exception;

    /** Ready to accept events (readiness). */
    default boolean healthy() {
        return true;
    }

    @Override
    default void close() {
    }
}
