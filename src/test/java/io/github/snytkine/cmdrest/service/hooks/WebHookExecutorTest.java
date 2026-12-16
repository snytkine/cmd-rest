/*
 * Copyright 2026 - 2026 Dmitri Snytkine. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.snytkine.cmdrest.service.hooks;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import io.github.snytkine.cmdrest.model.AuthType;
import io.github.snytkine.cmdrest.model.HttpMethod;
import io.github.snytkine.cmdrest.model.KeystoreConfig;
import io.github.snytkine.cmdrest.model.ProxyConfig;
import io.github.snytkine.cmdrest.model.RequestAuth;
import io.github.snytkine.cmdrest.model.RestClientConfig;
import io.github.snytkine.cmdrest.model.SslConfig;
import io.github.snytkine.cmdrest.service.StubClientHttpRequestFactory;
import io.github.snytkine.cmdrest.util.SslContextFactory;
import io.github.snytkine.cmdrest.util.StubProxyServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.client.JdkClientHttpRequestFactory;

/** Unit tests for {@link WebHookExecutor} using the shared stub HTTP factory. */
class WebHookExecutorTest {

    private static final RestClientConfig CONFIG = RestClientConfig.withDefaults(null);

    @Test
    void status200IsSuccess() {
        StubClientHttpRequestFactory factory =
                new StubClientHttpRequestFactory().stub("hook", 200, "{}", "application/json");
        WebHookExecutor executor = new WebHookExecutor(factory);

        HookExecutionResult result = executor.execute(
                CONFIG, null, Map.of(), HttpMethod.POST, "http://example.test/hook", Map.of("k", "v"), null, false, 10);

        assertThat(result.success()).isTrue();
        assertThat(result.exitCodeOrStatus()).isEqualTo(200);
    }

    @Test
    void status201IsSuccess() {
        StubClientHttpRequestFactory factory =
                new StubClientHttpRequestFactory().stub("hook", 201, "{}", "application/json");
        WebHookExecutor executor = new WebHookExecutor(factory);

        HookExecutionResult result = executor.execute(
                CONFIG, null, Map.of(), HttpMethod.PUT, "http://example.test/hook", Map.of(), null, false, 10);

        assertThat(result.success()).isTrue();
        assertThat(result.exitCodeOrStatus()).isEqualTo(201);
    }

    @Test
    void non2xxStatusIsFailure() {
        StubClientHttpRequestFactory factory =
                new StubClientHttpRequestFactory().stub("hook", 500, "err", "text/plain");
        WebHookExecutor executor = new WebHookExecutor(factory);

        HookExecutionResult result = executor.execute(
                CONFIG, null, Map.of(), HttpMethod.POST, "http://example.test/hook", Map.of(), null, false, 10);

        assertThat(result.success()).isFalse();
        assertThat(result.exitCodeOrStatus()).isEqualTo(500);
        assertThat(result.errorMessage()).contains("500");
    }

    @Test
    void attachReportSendsMultipartAndSucceedsOn200(@TempDir Path dir) throws IOException {
        Path report = dir.resolve("report.html");
        Files.writeString(report, "<html>ok</html>");
        StubClientHttpRequestFactory factory =
                new StubClientHttpRequestFactory().stub("report", 200, "{}", "application/json");
        WebHookExecutor executor = new WebHookExecutor(factory);

        HookExecutionResult result = executor.execute(
                CONFIG,
                null,
                Map.of(),
                HttpMethod.POST,
                "http://example.test/report",
                Map.of("x", "y"),
                report,
                true,
                10);

        assertThat(result.success()).isTrue();
        assertThat(result.exitCodeOrStatus()).isEqualTo(200);
    }

    @Test
    void slowEndpointExceedingTimeoutIsReportedAsTimedOut() {
        StubClientHttpRequestFactory factory = new StubClientHttpRequestFactory()
                .stubWithDelay(org.springframework.http.HttpMethod.POST, "slow", 200, "{}", "application/json", 3000);
        WebHookExecutor executor = new WebHookExecutor(factory);

        long start = System.currentTimeMillis();
        HookExecutionResult result = executor.execute(
                CONFIG, null, Map.of(), HttpMethod.POST, "http://example.test/slow", Map.of(), null, false, 1);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(result.timedOut()).isTrue();
        assertThat(result.success()).isFalse();
        assertThat(elapsed).isLessThan(2500L);
    }

    @Test
    void baseUrlHeadersAndBasicAuthAreApplied() {
        RestClientConfig config = new RestClientConfig(
                null,
                "http://example.test",
                30000,
                Map.of("X-Extra", "1"),
                new RequestAuth(AuthType.BASIC, "user", "pass"));
        StubClientHttpRequestFactory factory =
                new StubClientHttpRequestFactory().stub("hook", 200, "{}", "application/json");
        WebHookExecutor executor = new WebHookExecutor(factory);

        // Relative URL resolved against the config base-url; headers + Basic auth applied by builder.
        HookExecutionResult result =
                executor.execute(config, null, Map.of(), HttpMethod.POST, "/hook", Map.of(), null, false, 10);

        assertThat(result.success()).isTrue();
        assertThat(result.exitCodeOrStatus()).isEqualTo(200);
    }

    @Test
    void transportErrorWithJdkFactoryIsReportedAsFailure() {
        // connect-timeout present + a real JDK factory exercises the timeout-configured builder branch;
        // the unreachable port fails fast and surfaces as a (non-timeout) failure.
        RestClientConfig config = new RestClientConfig(null, "", 200, null, null);
        WebHookExecutor executor = new WebHookExecutor(new JdkClientHttpRequestFactory());

        HookExecutionResult result = executor.execute(
                config, null, Map.of(), HttpMethod.POST, "http://localhost:1/hook", Map.of(), null, false, 5);

        assertThat(result.success()).isFalse();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.errorMessage()).contains("failed");
    }

    @Test
    void unserializablePayloadIsReportedAsFailure() {
        WebHookExecutor executor =
                new WebHookExecutor(new StubClientHttpRequestFactory().stub("hook", 200, "{}", "application/json"));
        java.util.Map<String, Object> selfReferential = new java.util.HashMap<>();
        selfReferential.put("self", selfReferential); // Jackson cannot serialise a cycle.

        HookExecutionResult result = executor.execute(
                CONFIG, null, Map.of(), HttpMethod.POST, "http://example.test/hook", selfReferential, null, false, 10);

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).contains("serialise");
    }

    @Test
    void interruptedWhileWaitingIsReportedAsFailure() {
        WebHookExecutor executor = new WebHookExecutor(new StubClientHttpRequestFactory()
                .stubWithDelay(org.springframework.http.HttpMethod.POST, "hook", 200, "{}", "application/json", 2000));
        Thread.currentThread().interrupt();
        try {
            HookExecutionResult result = executor.execute(
                    CONFIG, null, Map.of(), HttpMethod.POST, "http://example.test/hook", Map.of(), null, false, 10);
            assertThat(result.success()).isFalse();
            assertThat(result.errorMessage()).contains("Interrupted");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void restClientSslSettingsApplyToTheHookRequest() throws Exception {
        // The origin presents the self-signed test fixture certificate, which only a client that
        // honours the rest-client's skip-certificate-validation setting accepts.
        HttpsServer origin = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin.setHttpsConfigurator(new HttpsConfigurator(SslContextFactory.create(
                new SslConfig(null, null, new KeystoreConfig("client.pem", "client.key", null)),
                Path.of("src/test/resources/ssl"))));
        origin.createContext("/hook", WebHookExecutorTest::respondOk);
        origin.start();
        try {
            RestClientConfig config = new RestClientConfig(
                    null,
                    "https://127.0.0.1:" + origin.getAddress().getPort(),
                    null,
                    null,
                    null,
                    new SslConfig(true, null, null),
                    null,
                    null);
            WebHookExecutor executor = new WebHookExecutor(new JdkClientHttpRequestFactory());

            HookExecutionResult result =
                    executor.execute(config, null, Map.of(), HttpMethod.POST, "/hook", Map.of(), null, false, 10);

            assertThat(result.success())
                    .as(String.valueOf(result.errorMessage()))
                    .isTrue();
            assertThat(result.exitCodeOrStatus()).isEqualTo(200);
        } finally {
            origin.stop(0);
        }
    }

    @Test
    void restClientProxyIsUsedForTheHookRequest() throws Exception {
        HttpServer origin = startHttpOrigin();
        try (StubProxyServer proxy = StubProxyServer.open()) {
            String baseUrl = "http://127.0.0.1:" + origin.getAddress().getPort();
            RestClientConfig config = new RestClientConfig(
                    null, baseUrl, null, null, null, null, null, new ProxyConfig(proxy.url(), null, null));
            WebHookExecutor executor = new WebHookExecutor(new JdkClientHttpRequestFactory());

            HookExecutionResult result =
                    executor.execute(config, null, Map.of(), HttpMethod.POST, "/hook", Map.of(), null, false, 10);

            assertThat(result.success())
                    .as(String.valueOf(result.errorMessage()))
                    .isTrue();
            assertThat(proxy.requestTargets()).containsExactly(baseUrl + "/hook");
        } finally {
            origin.stop(0);
        }
    }

    @Test
    void environmentProxyIsUsedForTheHookRequest() throws Exception {
        HttpServer origin = startHttpOrigin();
        try (StubProxyServer proxy = StubProxyServer.open()) {
            String baseUrl = "http://127.0.0.1:" + origin.getAddress().getPort();
            RestClientConfig config = new RestClientConfig(null, baseUrl, null, null, null);
            WebHookExecutor executor = new WebHookExecutor(new JdkClientHttpRequestFactory());

            HookExecutionResult result = executor.execute(
                    config,
                    null,
                    Map.of("HTTP_PROXY", proxy.url()),
                    HttpMethod.POST,
                    "/hook",
                    Map.of(),
                    null,
                    false,
                    10);

            assertThat(result.success())
                    .as(String.valueOf(result.errorMessage()))
                    .isTrue();
            assertThat(proxy.requestTargets()).containsExactly(baseUrl + "/hook");
        } finally {
            origin.stop(0);
        }
    }

    @Test
    void unusableSslSettingsAreReportedAsFailure() {
        RestClientConfig config = new RestClientConfig(
                null,
                "https://example.test",
                null,
                null,
                null,
                new SslConfig(null, null, new KeystoreConfig("missing.pem", "missing.key", null)),
                null,
                null);
        WebHookExecutor executor =
                new WebHookExecutor(new StubClientHttpRequestFactory().stub("hook", 200, "{}", "application/json"));

        HookExecutionResult result =
                executor.execute(config, null, Map.of(), HttpMethod.POST, "/hook", Map.of(), null, false, 10);

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).startsWith("Failed to configure web hook client");
    }

    /**
     * Starts a plaintext origin server on a free loopback port answering {@code /hook} with 200.
     *
     * @return the started server; the caller stops it
     * @throws IOException if the server cannot be bound
     */
    private static HttpServer startHttpOrigin() throws IOException {
        HttpServer origin = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        origin.createContext("/hook", WebHookExecutorTest::respondOk);
        origin.start();
        return origin;
    }

    /**
     * Drains the request and answers with an empty {@code 200}.
     *
     * @param exchange the incoming exchange
     * @throws IOException if the response cannot be written
     */
    private static void respondOk(HttpExchange exchange) throws IOException {
        exchange.getRequestBody().readAllBytes();
        exchange.sendResponseHeaders(200, -1);
        exchange.close();
    }
}
