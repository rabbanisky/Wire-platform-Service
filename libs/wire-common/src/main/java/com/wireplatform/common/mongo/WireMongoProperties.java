package com.wireplatform.common.mongo;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * MongoDB connection settings (wire.mongo.*). Either a full {@code uri}, or hosts + user + password so the
 * password can come from its own Secret and is URL-escaped correctly (port of common/mongo.py).
 */
@ConfigurationProperties("wire.mongo")
public record WireMongoProperties(
        String uri,
        String hosts,
        String replicaSet,
        String user,
        String password,
        String authSource,
        String tls,
        String database,
        Integer timeoutMs) {

    public String connectionString() {
        if (uri != null && !uri.isBlank()) {
            return uri;
        }
        String h = hosts == null || hosts.isBlank() ? "localhost:27017" : hosts;
        StringBuilder q = new StringBuilder();
        String auth = "";
        if (user != null && !user.isBlank()) {
            auth = enc(user) + ":" + enc(password == null ? "" : password) + "@";
            q.append("authSource=").append(authSource == null || authSource.isBlank() ? "admin" : authSource);
        }
        if (replicaSet != null && !replicaSet.isBlank()) {
            q.append(q.isEmpty() ? "" : "&").append("replicaSet=").append(replicaSet);
        }
        if (tls != null && !tls.isBlank()) {
            q.append(q.isEmpty() ? "" : "&").append("tls=").append(tls);
        }
        return "mongodb://" + auth + h + "/" + (q.isEmpty() ? "" : "?" + q);
    }

    public int timeout() {
        return timeoutMs == null ? 2000 : timeoutMs;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
