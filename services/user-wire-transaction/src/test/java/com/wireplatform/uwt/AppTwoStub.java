package com.wireplatform.uwt;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

/** Stand-in for customer-verification whose answer and delay the test chooses per call. */
final class AppTwoStub implements AutoCloseable {

    record Reply(int status, String body, long delayMillis) {
        static Reply settled(long delayMillis) {
            return new Reply(200, "{\"outcome\":\"SETTLED\",\"clearance\":{\"status\":\"SETTLED\",\"settlement_id\":\"STL-1\"}}",
                    delayMillis);
        }

        static Reply unavailable(long delayMillis) {
            return new Reply(503, "{\"outcome\":\"CLEARANCE_UNAVAILABLE\"}", delayMillis);
        }
    }

    final AtomicInteger calls = new AtomicInteger();
    volatile IntFunction<Reply> script = n -> Reply.settled(0);
    private final HttpServer server;

    AppTwoStub() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/internal/v1/transactions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            Reply reply = script.apply(calls.incrementAndGet());
            try {
                Thread.sleep(reply.delayMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/api/v1/customers", exchange -> {
            byte[] body = ("[{\"customer_id\":\"C1001\",\"name\":\"Aisha Rahman\",\"address\":\"412 17 Ave SW\","
                    + "\"sin_masked\":\"***-***-101\",\"home_city\":\"Calgary\",\"home_country\":\"CA\",\"wire_limit\":15000}]")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
