package com.wireplatform.uwt;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Sign-in settings (wire.auth.*). Users sign in with Google; the service checks the Google ID token and takes the
 * role from the verified email address: a user may send wires and see their own, an analyst sees every wire, an
 * administrator can do both. An address that is on no list has no access.
 *
 * <p>With sign-in enabled the Google client ID is required, so a missing setting stops the service instead of opening it.
 */
@ConfigurationProperties("wire.auth")
public record AuthProperties(Boolean enabled, String googleClientId, List<String> users, List<String> analysts,
                             List<String> admins, String jwkSetUri, List<String> issuers) {

    public static final String USER = "ROLE_USER";
    public static final String ANALYST = "ROLE_ANALYST";
    public static final String ADMIN = "ROLE_ADMIN";

    public AuthProperties {
        enabled = enabled == null || enabled;
        googleClientId = googleClientId == null ? "" : googleClientId.trim();
        users = normalise(users);
        analysts = normalise(analysts);
        admins = normalise(admins);
        jwkSetUri = jwkSetUri == null || jwkSetUri.isBlank() ? "https://www.googleapis.com/oauth2/v3/certs" : jwkSetUri.trim();
        issuers = issuers == null || issuers.isEmpty() ? List.of("https://accounts.google.com", "accounts.google.com") : List.copyOf(issuers);
        if (enabled && googleClientId.isBlank()) {
            throw new IllegalStateException("wire.auth.google-client-id (AUTH_GOOGLE_CLIENT_ID) must be set when sign-in is enabled");
        }
    }

    private static List<String> normalise(List<String> emails) {
        if (emails == null) {
            return List.of();
        }
        return emails.stream().map(e -> e == null ? "" : e.trim().toLowerCase(Locale.ROOT)).filter(e -> !e.isEmpty()).distinct().toList();
    }

    /** Roles for a verified email address. An administrator is also an analyst and a user; an analyst is also a user. */
    public Set<String> rolesFor(String email) {
        String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        Set<String> roles = new LinkedHashSet<>();
        if (admins.contains(e)) {
            roles.add(ADMIN);
        }
        if (admins.contains(e) || analysts.contains(e)) {
            roles.add(ANALYST);
        }
        if (admins.contains(e) || analysts.contains(e) || users.contains(e)) {
            roles.add(USER);
        }
        return roles;
    }
}
