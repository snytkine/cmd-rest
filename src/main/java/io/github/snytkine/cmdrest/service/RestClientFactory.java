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

import io.github.snytkine.cmdrest.model.AuthType;
import io.github.snytkine.cmdrest.model.RequestAuth;
import io.github.snytkine.cmdrest.model.RestClientConfig;
import io.github.snytkine.cmdrest.util.ProxyAuthenticator;
import io.github.snytkine.cmdrest.util.ProxyResolver;
import io.github.snytkine.cmdrest.util.ProxySettings;
import io.github.snytkine.cmdrest.util.SslContextFactory;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import javax.net.ssl.SSLContext;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Builds a {@link RestClient} from a suite's {@link RestClientConfig}.
 *
 * <p>Shared by the test engine and by web lifecycle hooks, so that a hook which names a {@code
 * rest-client} talks to its endpoint exactly the way the tests using that client do: same base URL,
 * default headers, Basic auth, connect timeout, {@code ssl} settings, redirect policy and proxy.
 *
 * <p>Stateless and thread-safe.
 */
public final class RestClientFactory {

    private RestClientFactory() {}

    /**
     * Resolves the proxy a rest-client should use, treating settings that name no proxy at all as
     * "no proxy".
     *
     * @param config the rest-client configuration
     * @param env the merged environment used to resolve {@code HTTP_PROXY}, {@code HTTPS_PROXY},
     *     {@code NO_PROXY} and {@code PROXY_USE_ENV}
     * @return the proxy settings, or {@code null} when the client connects directly
     * @throws io.github.snytkine.cmdrest.util.ProxyConfigurationException if a proxy URL that would
     *     actually be used is unusable
     */
    public static @Nullable ProxySettings resolveProxy(RestClientConfig config, Map<String, String> env) {
        ProxySettings proxySettings = ProxyResolver.resolve(config, env);
        return proxySettings != null && proxySettings.isEmpty() ? null : proxySettings;
    }

    /**
     * Builds a {@link RestClient} configured from the given {@link RestClientConfig}.
     *
     * <p>If {@code config} carries a non-blank {@code baseUrl} it is set as the client's default
     * base URL. When a {@code connectTimeout}, a custom {@code ssl} configuration, {@code
     * follow-redirects: false} and/or a proxy is present AND the supplied factory is a {@link
     * JdkClientHttpRequestFactory}, a new JDK-backed factory is created whose {@link HttpClient}
     * carries the connect timeout, the custom {@link SSLContext}, the redirect policy and the proxy;
     * non-JDK factories (e.g. stub factories used in tests) are never replaced. When {@code headers}
     * is non-null each entry is registered as a default header applied to every request built with
     * this client.
     *
     * <p>{@code follow-redirects: false} maps to {@link HttpClient.Redirect#NEVER}, which makes a 3xx
     * response the final response seen by assertions rather than being transparently followed. The
     * default ({@code true}) maps to {@link HttpClient.Redirect#NORMAL}.
     *
     * <p>When {@code proxySettings} is non-null the JDK client is additionally given a scheme-aware
     * {@link java.net.ProxySelector} and, if the proxy needs credentials, a {@link
     * ProxyAuthenticator} that answers only proxy challenges. A client without a proxy — including
     * one declaring {@code proxy: false} — is built exactly as it would be without proxy support, so
     * opting out never changes redirect or protocol behaviour as a side effect.
     *
     * @param requestFactory the application's HTTP transport factory
     * @param config the suite-level REST client settings
     * @param suiteDir the directory of the suite file, used to resolve relative SSL certificate/key
     *     paths; may be {@code null}
     * @param proxySettings the proxy resolved by {@link #resolveProxy}, or {@code null} for a direct
     *     connection
     * @return a fully configured {@link RestClient} ready for use
     * @throws io.github.snytkine.cmdrest.util.SslConfigurationException if the {@code ssl} block
     *     cannot be turned into an {@link SSLContext}
     */
    public static RestClient build(
            ClientHttpRequestFactory requestFactory,
            RestClientConfig config,
            @Nullable Path suiteDir,
            @Nullable ProxySettings proxySettings) {
        RestClient.Builder builder = RestClient.builder().requestFactory(requestFactory);
        if (StringUtils.hasText(config.baseUrl())) {
            builder.baseUrl(config.baseUrl());
        }
        SSLContext sslContext = SslContextFactory.create(config.ssl(), suiteDir);
        boolean followRedirects = config.followRedirectsOrDefault();
        boolean needsCustomHttpClient =
                (config.connectTimeout() != null || sslContext != null || !followRedirects || proxySettings != null)
                        && requestFactory instanceof JdkClientHttpRequestFactory;
        if (needsCustomHttpClient) {
            // Mirror the defaults of the application's default factory (HttpClientConfig) so that
            // enabling a connect timeout or custom SSL does not silently change redirect/protocol
            // behavior. NEVER makes the JDK client surface a 3xx response as the final response,
            // so assertions can inspect its status code and Location header.
            HttpClient.Builder httpClientBuilder = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_2)
                    .followRedirects(followRedirects ? HttpClient.Redirect.NORMAL : HttpClient.Redirect.NEVER);
            if (config.connectTimeout() != null) {
                httpClientBuilder.connectTimeout(Duration.ofMillis(config.connectTimeout()));
            }
            if (sslContext != null) {
                httpClientBuilder.sslContext(sslContext);
            }
            if (proxySettings != null) {
                httpClientBuilder.proxy(proxySettings.toProxySelector());
                if (proxySettings.requiresAuthentication()) {
                    httpClientBuilder.authenticator(new ProxyAuthenticator(proxySettings));
                }
            }
            builder.requestFactory(new JdkClientHttpRequestFactory(httpClientBuilder.build()));
        }
        if (config.headers() != null) {
            config.headers().forEach(builder::defaultHeader);
        }
        RequestAuth auth = config.auth();
        if (auth != null && auth.type() == AuthType.BASIC) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, basicAuthHeaderValue(auth));
        }
        return builder.build();
    }

    /**
     * Builds the {@code Basic <base64(user:pass)>} header value for Basic authentication.
     *
     * @param auth the authentication configuration with username and password
     * @return the HTTP Authorization header value for Basic auth
     */
    static String basicAuthHeaderValue(RequestAuth auth) {
        String credentials = auth.username() + ":" + auth.password();
        String encoded = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        return "Basic " + encoded;
    }
}
