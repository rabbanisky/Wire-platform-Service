package com.wireplatform.uwt;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

/** Who may call the public API. Stateless: every request carries a Google ID token, so there is no session or cookie. */
@Configuration
class AuthConfig {

    private static final Logger log = LoggerFactory.getLogger(AuthConfig.class);

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, AuthProperties props, JwtDecoder decoder,
                                            MeterRegistry registry) throws Exception {
        Gauge.builder("wire.auth.enabled", props, p -> p.enabled() ? 1 : 0)
                .description("1 when callers must sign in with Google").register(registry);
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        if (!props.enabled()) {
            log.atWarn().addKeyValue("error_category", "security").log("authentication_disabled");
            return http.authorizeHttpRequests(a -> a.anyRequest().permitAll()).build();
        }
        return http
                .authorizeHttpRequests(a -> a
                        // the page and its scripts must load before anyone has signed in
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/app.js", "/app.css", "/favicon.ico", "/error",
                                "/api/v1/auth/config").permitAll()
                        // health and metrics: the Gateway routes only readiness; the collector scrapes inside the cluster
                        .requestMatchers("/actuator/**").permitAll()
                        .requestMatchers("/api/**").hasRole("USER")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.decoder(decoder).jwtAuthenticationConverter(converter(props)))
                        .authenticationEntryPoint(unauthorized())
                        .accessDeniedHandler(forbidden()))
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized()).accessDeniedHandler(forbidden()))
                .build();
    }

    /** Checks the signature against Google's published keys. The keys are fetched on first use, not at start. */
    @Bean
    JwtDecoder jwtDecoder(AuthProperties props) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(props.jwkSetUri()).build();
        decoder.setJwtValidator(validator(props));
        return decoder;
    }

    /** Valid time, Google as issuer, this application as audience, and an email address Google has verified. */
    static OAuth2TokenValidator<Jwt> validator(AuthProperties props) {
        OAuth2TokenValidator<Jwt> issuer = jwt -> props.issuers().contains(jwt.getClaimAsString("iss"))
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "unexpected issuer", null));
        OAuth2TokenValidator<Jwt> audience = jwt -> jwt.getAudience() != null && jwt.getAudience().contains(props.googleClientId())
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "unexpected audience", null));
        OAuth2TokenValidator<Jwt> email = jwt -> Boolean.TRUE.equals(jwt.getClaim("email_verified"))
                && jwt.getClaimAsString("email") != null && !jwt.getClaimAsString("email").isBlank()
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "email not verified", null));
        return new DelegatingOAuth2TokenValidator<>(new JwtTimestampValidator(Duration.ofSeconds(30)), issuer, audience, email);
    }

    /** The principal is the verified email address; roles come from the configured lists, never from the token. */
    static Converter<Jwt, AbstractAuthenticationToken> converter(AuthProperties props) {
        return jwt -> {
            String email = jwt.getClaimAsString("email").trim().toLowerCase(java.util.Locale.ROOT);
            Set<GrantedAuthority> authorities = props.rolesFor(email).stream()
                    .map(SimpleGrantedAuthority::new).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
            return new JwtAuthenticationToken(jwt, authorities, email);
        };
    }

    private static AuthenticationEntryPoint unauthorized() {
        return (request, response, e) -> {
            response.setHeader("WWW-Authenticate", "Bearer");
            json(response, HttpServletResponse.SC_UNAUTHORIZED, "unauthorized", "Sign in with Google to use this service");
        };
    }

    private static AccessDeniedHandler forbidden() {
        return (request, response, e) -> json(response, HttpServletResponse.SC_FORBIDDEN, "forbidden",
                "This account is not allowed to use this service");
    }

    private static void json(HttpServletResponse response, int status, String error, String message) throws java.io.IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"" + error + "\",\"message\":\"" + message + "\"}");
    }
}
