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
package io.github.snytkine.cmdrest.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * The parsed value of the {@code NO_PROXY} environment variable: the target hosts that must be
 * reached directly even though {@code HTTP_PROXY} / {@code HTTPS_PROXY} is set.
 *
 * <h2>Accepted entries</h2>
 *
 * Entries are separated by commas and/or whitespace. Each entry is one of:
 *
 * <ul>
 *   <li>{@code *} — bypass the proxy for every host.
 *   <li>A host or domain name, such as {@code localhost} or {@code example.com}. It matches that
 *       host and every subdomain of it ({@code api.example.com}). A leading {@code .} or {@code *.}
 *       is accepted and means the same thing, so {@code .example.com} also matches both.
 *   <li>A literal IP address, such as {@code 127.0.0.1}, {@code ::1} or {@code [::1]}. It matches
 *       only a request URL that uses that same literal address; no DNS lookup is ever made.
 * </ul>
 *
 * <p>Any entry may end in {@code :port} (for an IPv6 address, after the closing bracket: {@code
 * [::1]:8080}) to bypass the proxy only for that port. Matching is case-insensitive. Entries this
 * class cannot interpret — CIDR ranges, for instance — simply never match, so an unusual value
 * can never fail a run; at worst the request goes through the proxy as it would without {@code
 * NO_PROXY}.
 *
 * <p>This record is immutable and therefore thread-safe.
 *
 * @param entries the parsed entries, in declaration order
 */
public record NoProxyList(List<Entry> entries) {

    /** An empty list, which never bypasses the proxy. */
    public static final NoProxyList NONE = new NoProxyList(List.of());

    private static final Pattern SEPARATORS = Pattern.compile("[,\\s]+");

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    /**
     * Creates a list over the given entries.
     *
     * @param entries the parsed entries; copied defensively
     */
    public NoProxyList {
        entries = List.copyOf(entries);
    }

    /**
     * One {@code NO_PROXY} entry.
     *
     * @param host the lower-case host, domain or IP literal (without brackets or a leading dot), or
     *     {@code *} for the wildcard
     * @param port the port the entry is limited to, or {@code -1} for any port
     */
    public record Entry(String host, int port) {

        /**
         * Returns whether this entry matches a normalized target host and port.
         *
         * @param target the lower-case target host without brackets
         * @param targetIsIp whether {@code target} is a literal IP address
         * @param targetPort the target port
         * @return {@code true} when requests to the target must bypass the proxy
         */
        private boolean matches(String target, boolean targetIsIp, int targetPort) {
            if (port != -1 && port != targetPort) {
                return false;
            }
            if ("*".equals(host)) {
                return true;
            }
            if (targetIsIp || isIpLiteral(host)) {
                return target.equals(host);
            }
            return target.equals(host) || target.endsWith("." + host);
        }

        /**
         * Returns the entry as it would be written in {@code NO_PROXY}.
         *
         * @return the entry, including its port when it has one
         */
        @Override
        public String toString() {
            String printed = host.indexOf(':') >= 0 && port != -1 ? "[" + host + "]" : host;
            return port == -1 ? printed : printed + ":" + port;
        }
    }

    /**
     * Parses a {@code NO_PROXY} value.
     *
     * @param value the raw value; may be {@code null} or blank, which yields {@link #NONE}
     * @return the parsed list; never {@code null}
     */
    public static NoProxyList parse(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return NONE;
        }
        List<Entry> entries = new ArrayList<>();
        for (String token : SEPARATORS.split(value.trim())) {
            Entry entry = parseEntry(token);
            if (entry != null) {
                entries.add(entry);
            }
        }
        return entries.isEmpty() ? NONE : new NoProxyList(entries);
    }

    /**
     * Parses one entry, splitting off an optional port and normalizing the host part.
     *
     * @param token a single non-blank entry
     * @return the entry, or {@code null} when nothing usable remains after normalization
     */
    private static @Nullable Entry parseEntry(String token) {
        String host = token.toLowerCase(Locale.ROOT);
        int port = -1;
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            if (close < 0) {
                return null;
            }
            String rest = host.substring(close + 1);
            host = host.substring(1, close);
            if (rest.startsWith(":")) {
                port = parsePort(rest.substring(1));
            }
        } else if (host.indexOf(':') == host.lastIndexOf(':') && host.indexOf(':') >= 0) {
            // Exactly one colon: host:port. Several colons without brackets: a bare IPv6 address.
            int colon = host.indexOf(':');
            port = parsePort(host.substring(colon + 1));
            host = host.substring(0, colon);
        }
        if (host.startsWith("*.")) {
            host = host.substring(2);
        } else if (host.startsWith(".")) {
            host = host.substring(1);
        }
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host.isEmpty() || port == -2 ? null : new Entry(host, port);
    }

    /**
     * Parses the port part of an entry.
     *
     * @param value the text after the colon
     * @return the port, or {@code -2} when the value is not a valid port
     */
    private static int parsePort(String value) {
        try {
            int port = Integer.parseInt(value);
            return port > 0 && port <= 65535 ? port : -2;
        } catch (NumberFormatException e) {
            return -2;
        }
    }

    /**
     * Returns whether a host is a literal IPv4 or IPv6 address.
     *
     * @param host the host, without brackets
     * @return {@code true} for an IP literal
     */
    private static boolean isIpLiteral(String host) {
        return host.indexOf(':') >= 0 || IPV4.matcher(host).matches();
    }

    /**
     * Returns whether this list has no entries.
     *
     * @return {@code true} when nothing bypasses the proxy
     */
    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * Returns whether a request to the given target must bypass the proxy.
     *
     * @param host the target host, as returned by {@link java.net.URI#getHost()} (an IPv6 address
     *     may be bracketed); {@code null} never matches
     * @param port the target port, already defaulted from the scheme when the URL omits it
     * @return {@code true} when the request must connect directly
     */
    public boolean matches(@Nullable String host, int port) {
        if (host == null || host.isBlank() || entries.isEmpty()) {
            return false;
        }
        String target = host.toLowerCase(Locale.ROOT);
        if (target.startsWith("[") && target.endsWith("]")) {
            target = target.substring(1, target.length() - 1);
        }
        if (target.endsWith(".")) {
            target = target.substring(0, target.length() - 1);
        }
        boolean targetIsIp = isIpLiteral(target);
        for (Entry entry : entries) {
            if (entry.matches(target, targetIsIp, port)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the entries as a comma-separated list, suitable for a log line.
     *
     * @return the normalized entries joined by commas
     */
    @Override
    public String toString() {
        return entries.stream().map(Entry::toString).collect(Collectors.joining(","));
    }
}
