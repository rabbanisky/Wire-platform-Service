package com.wireplatform.uwt;

import com.wireplatform.uwt.WireModels.Wire;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/** The signed-in caller: verified email address, and whether they may see other people's wires. */
record Actor(String email, boolean analyst) {

    boolean canSee(Wire wire) {
        return analyst || email.equalsIgnoreCase(wire.submittedBy());
    }

    /** Builds the caller from the request. With sign-in off (local runs only) everyone is "local-user" with analyst rights. */
    @Component
    static class Resolver {
        private final AuthProperties props;

        Resolver(AuthProperties props) {
            this.props = props;
        }

        Actor of(Authentication authentication) {
            if (authentication instanceof JwtAuthenticationToken token) {
                return new Actor(token.getName(), token.getAuthorities().stream()
                        .anyMatch(a -> AuthProperties.ANALYST.equals(a.getAuthority())));
            }
            if (props.enabled()) {
                throw new AccessDeniedException("no signed-in user");
            }
            return new Actor("local-user", true);
        }
    }
}
