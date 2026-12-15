package com.wireplatform.uwt;

import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What the page needs to sign someone in, and who is signed in. */
@RestController
class AuthController {

    private final AuthProperties props;
    private final Actor.Resolver actors;

    AuthController(AuthProperties props, Actor.Resolver actors) {
        this.props = props;
        this.actors = actors;
    }

    /** Public: the page reads it before sign-in. The client ID is not a secret. */
    @GetMapping("/api/v1/auth/config")
    Map<String, Object> config() {
        return Map.of("enabled", props.enabled(), "client_id", props.enabled() ? props.googleClientId() : "");
    }

    @GetMapping("/api/v1/me")
    Map<String, Object> me(Authentication authentication) {
        Actor actor = actors.of(authentication);
        List<String> roles = !props.enabled() ? List.of("local") : authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).map(r -> r.substring("ROLE_".length()).toLowerCase()).sorted().toList();
        return Map.of("email", actor.email(), "roles", roles, "analyst", actor.analyst());
    }
}
