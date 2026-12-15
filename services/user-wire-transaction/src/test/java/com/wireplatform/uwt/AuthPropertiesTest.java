package com.wireplatform.uwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class AuthPropertiesTest {

    private static AuthProperties props() {
        return new AuthProperties(true, "client-1", List.of(" Alice@Example.com "), List.of("ann@example.com"),
                List.of("root@example.com"), null, null);
    }

    @Test
    void rolesComeFromTheListsAndNestUpwards() {
        AuthProperties p = props();
        assertThat(p.rolesFor("alice@example.com")).containsExactly("ROLE_USER");
        assertThat(p.rolesFor("ann@example.com")).containsExactly("ROLE_ANALYST", "ROLE_USER");
        assertThat(p.rolesFor("root@example.com")).containsExactly("ROLE_ADMIN", "ROLE_ANALYST", "ROLE_USER");
    }

    @Test
    void addressesAreMatchedWithoutRegardToCaseOrSpaces() {
        assertThat(props().rolesFor("  ALICE@example.COM")).containsExactly("ROLE_USER");
    }

    @Test
    void anAddressOnNoListHasNoRoleAndNeitherDoesNothing() {
        assertThat(props().rolesFor("stranger@example.com")).isEmpty();
        assertThat(props().rolesFor(null)).isEmpty();
        assertThat(props().rolesFor("")).isEmpty();
    }

    @Test
    void signInIsOnByDefaultAndNeedsAClientId() {
        assertThatThrownBy(() -> new AuthProperties(null, "", null, null, null, null, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AUTH_GOOGLE_CLIENT_ID");
        assertThatThrownBy(() -> new AuthProperties(true, "  ", null, null, null, null, null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(new AuthProperties(false, null, null, null, null, null, null).enabled()).isFalse();
    }

    @Test
    void googleIsTheDefaultIssuerAndKeySource() {
        AuthProperties p = new AuthProperties(null, "client-1", null, null, null, null, null);
        assertThat(p.enabled()).isTrue();
        assertThat(p.jwkSetUri()).isEqualTo("https://www.googleapis.com/oauth2/v3/certs");
        assertThat(p.issuers()).containsExactly("https://accounts.google.com", "accounts.google.com");
    }
}
