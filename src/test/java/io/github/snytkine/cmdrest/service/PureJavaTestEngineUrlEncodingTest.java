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
package io.github.snytkine.cmdrest.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.github.snytkine.cmdrest.event.NoOpProgressListener;
import io.github.snytkine.cmdrest.model.RestClientConfig;
import io.github.snytkine.cmdrest.model.SuiteRunContext;
import io.github.snytkine.cmdrest.model.TestRunResult;
import io.github.snytkine.cmdrest.model.TestSuite;
import io.github.snytkine.cmdrest.service.assertion.AssertionEvaluatorFactory;
import io.github.snytkine.cmdrest.service.assertion.ResponseResolver;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.JdkClientHttpRequestFactory;

/**
 * Tests for how a request {@code url} is encoded on the wire: a URL that already contains
 * percent-escapes must be sent as written instead of having each {@code %} encoded again.
 *
 * <p>The end-to-end test uses a real {@link HttpServer} that records the raw (still-encoded)
 * request target of every request it receives, so it asserts exactly what the engine sent rather
 * than what a stub factory was handed. The remaining tests exercise {@link
 * PureJavaTestEngine#preEncodedRequestUri} directly.
 */
class PureJavaTestEngineUrlEncodingTest {

    private HttpServer server;
    private String baseUrl;
    private final List<String> receivedTargets = new CopyOnWriteArrayList<>();

    /**
     * Starts a local HTTP server that answers every request with {@code 200} and records its raw
     * request target.
     *
     * @throws Exception if the server cannot be bound or started
     */
    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            receivedTargets.add(exchange.getRequestURI().toString());
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Stops the local HTTP server. */
    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void urlsAreSentWithoutReEncodingExistingPercentEscapes() throws Exception {
        var engine = new PureJavaTestEngine(
                new JdkClientHttpRequestFactory(HttpClient.newHttpClient()),
                new AssertionEvaluatorFactory(),
                new ResponseResolver());
        Path path =
                Path.of(getClass().getResource("/test-suite-url-encoding.yml").toURI());
        SuiteRunContext context = SuiteRunContext.of(Map.of(), Map.of("base_url", baseUrl));
        TestSuite suite = new TestSuiteLoader().load(path, context);

        TestRunResult result = engine.runConfigurationSuite(suite, context, NoOpProgressListener.INSTANCE);

        assertThat(result.passedCount()).isEqualTo(4);
        assertThat(receivedTargets)
                .containsExactly(
                        "/api/files/a%2Fb.txt?q=hello%20world",
                        "/api/search?q=hello%20world", "/abs/caf%C3%A9", "/api/discount?pct=50%25");
    }

    private static RestClientConfig clientWithBaseUrl(String baseUrl) {
        return new RestClientConfig(null, baseUrl, 1000, null, null);
    }

    @Test
    void relativeUrlWithEscapesIsJoinedToTheBaseUrlPathUnchanged() {
        assertThat(PureJavaTestEngine.preEncodedRequestUri(
                        clientWithBaseUrl("http://api.example.com/v1/"), "/files/a%2Fb?q=x%20y"))
                .isEqualTo(URI.create("http://api.example.com/v1/files/a%2Fb?q=x%20y"));
    }

    @Test
    void absoluteUrlWithEscapesIgnoresTheBaseUrl() {
        assertThat(PureJavaTestEngine.preEncodedRequestUri(
                        clientWithBaseUrl("http://api.example.com/v1"), "https://other.example.com/a%20b"))
                .isEqualTo(URI.create("https://other.example.com/a%20b"));
    }

    @Test
    void absoluteUrlWithEscapesNeedsNoRestClient() {
        assertThat(PureJavaTestEngine.preEncodedRequestUri(null, "https://other.example.com/a%20b"))
                .isEqualTo(URI.create("https://other.example.com/a%20b"));
    }

    @Test
    void nonAsciiCharactersAlongsideEscapesAreEncodedAsUtf8() {
        assertThat(PureJavaTestEngine.preEncodedRequestUri(
                        clientWithBaseUrl("http://api.example.com"), "/caf%C3%A9/\u00fcber"))
                .isEqualTo(URI.create("http://api.example.com/caf%C3%A9/%C3%BCber"));
    }

    @Test
    void urlWithoutAnyPercentSignIsLeftToRestClientEncoding() {
        assertThat(PureJavaTestEngine.preEncodedRequestUri(clientWithBaseUrl("http://api.example.com"), "/users/1"))
                .isNull();
    }

    @Test
    void urlThatIsNotAValidUriIsLeftToRestClientEncoding() {
        RestClientConfig client = clientWithBaseUrl("http://api.example.com");

        assertThat(PureJavaTestEngine.preEncodedRequestUri(client, "/discount?pct=50%"))
                .isNull();
        assertThat(PureJavaTestEngine.preEncodedRequestUri(client, "/search?q=a b&tag=c%20d"))
                .isNull();
        assertThat(PureJavaTestEngine.preEncodedRequestUri(client, "/users/{id}?q=%20"))
                .isNull();
    }

    @Test
    void urlThatCannotBeJoinedWithTheBaseUrlIsLeftToRestClientEncoding() {
        assertThat(PureJavaTestEngine.preEncodedRequestUri(
                        clientWithBaseUrl("http://api.example.com/my api"), "/a%20b"))
                .isNull();
    }

    @Test
    void nullUrlIsLeftToRestClientEncoding() {
        assertThat(PureJavaTestEngine.preEncodedRequestUri(null, null)).isNull();
    }
}
