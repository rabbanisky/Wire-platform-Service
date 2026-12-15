package com.wireplatform.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** An exception nothing handles is logged once, as one JSON line that carries the caller's request id. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "logging.structured.format.console=com.wireplatform.common.logging.GcpJsonLogFormatter")
@ExtendWith(OutputCaptureExtension.class)
class UnexpectedErrorLogTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(Failing.class)
    static class App {
    }

    @RestController
    static class Failing {
        @GetMapping("/fail")
        String fail() {
            throw new IllegalStateException("deliberate failure");
        }
    }

    @LocalServerPort
    int port;

    @Test
    void loggedOnceAsAnErrorWithTheRequestId(CapturedOutput output) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/fail"))
                        .header("X-Request-ID", "req-500").build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(output.getOut().lines().filter(l -> l.contains("\"stack_trace\"")))
                .singleElement().asString()
                .contains("\"severity\":\"ERROR\"", "\"request_id\":\"req-500\"",
                        "\"error_category\":\"unexpected\"", "deliberate failure");
    }
}
