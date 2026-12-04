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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link NoProxyList}: parsing of the {@code NO_PROXY} forms in common use, and matching
 * of a target host and port against them.
 *
 * <p>Parsing must never fail a run, so malformed entries are expected to be dropped or to simply
 * never match rather than throw.
 */
class NoProxyListTest {

    @Test
    void blankOrMissingValueIsEmpty() {
        assertThat(NoProxyList.parse(null)).isSameAs(NoProxyList.NONE);
        assertThat(NoProxyList.parse("  ")).isSameAs(NoProxyList.NONE);
        assertThat(NoProxyList.parse(" , ,")).isSameAs(NoProxyList.NONE);
        assertThat(NoProxyList.NONE.isEmpty()).isTrue();
        assertThat(NoProxyList.NONE.matches("localhost", 80)).isFalse();
    }

    @Test
    void entriesAreSeparatedByCommasAndWhitespace() {
        NoProxyList list = NoProxyList.parse(" localhost, example.com\t.corp  internal ");

        assertThat(list.entries())
                .extracting(NoProxyList.Entry::host)
                .containsExactly("localhost", "example.com", "corp", "internal");
        assertThat(list).hasToString("localhost,example.com,corp,internal");
    }

    @Test
    void wildcardMatchesEveryHost() {
        NoProxyList list = NoProxyList.parse("*");

        assertThat(list.matches("anything.example.com", 443)).isTrue();
        assertThat(list.matches("10.1.2.3", 80)).isTrue();
    }

    @Test
    void domainMatchesItselfAndSubdomainsOnly() {
        NoProxyList list = NoProxyList.parse("example.com");

        assertThat(list.matches("example.com", 80)).isTrue();
        assertThat(list.matches("api.example.com", 80)).isTrue();
        assertThat(list.matches("API.Example.COM.", 80)).isTrue();
        assertThat(list.matches("notexample.com", 80)).isFalse();
        assertThat(list.matches("example.com.evil.net", 80)).isFalse();
    }

    @Test
    void leadingDotAndStarDotMeanTheSameAsABareDomain() {
        for (String value : List.of(".example.com", "*.example.com", "EXAMPLE.COM.")) {
            NoProxyList list = NoProxyList.parse(value);

            assertThat(list.matches("example.com", 80)).as(value).isTrue();
            assertThat(list.matches("a.b.example.com", 80)).as(value).isTrue();
        }
    }

    @Test
    void ipEntriesMatchOnlyTheSameLiteral() {
        NoProxyList list = NoProxyList.parse("127.0.0.1,::1,1.1");

        assertThat(list.matches("127.0.0.1", 80)).isTrue();
        assertThat(list.matches("[::1]", 80)).isTrue();
        assertThat(list.matches("127.0.0.2", 80)).isFalse();
        // "1.1" is not an IP, and a domain entry never suffix-matches an IP target.
        assertThat(list.matches("1.1.1.1", 80)).isFalse();
        // An IP entry never matches a hostname, even one ending in it.
        assertThat(list.matches("host.127.0.0.1", 80)).isFalse();
    }

    @Test
    void portRestrictsAnEntryToThatPort() {
        NoProxyList list = NoProxyList.parse("example.com:8080,[::1]:9090,[fe80::1]");

        assertThat(list.matches("api.example.com", 8080)).isTrue();
        assertThat(list.matches("api.example.com", 80)).isFalse();
        assertThat(list.matches("[::1]", 9090)).isTrue();
        assertThat(list.matches("[::1]", 80)).isFalse();
        assertThat(list.matches("[fe80::1]", 1234)).isTrue();
        assertThat(list).hasToString("example.com:8080,[::1]:9090,fe80::1");
    }

    @Test
    void malformedEntriesAreDropped() {
        NoProxyList list = NoProxyList.parse("[::1,host:notaport,host:0,host:70000,.,*.,:80,good");

        assertThat(list.entries()).extracting(NoProxyList.Entry::host).containsExactly("good");
    }

    @Test
    void unsupportedCidrEntryNeverMatches() {
        NoProxyList list = NoProxyList.parse("10.0.0.0/8");

        assertThat(list.isEmpty()).isFalse();
        assertThat(list.matches("10.1.2.3", 80)).isFalse();
    }

    @Test
    void missingOrBlankTargetHostNeverMatches() {
        NoProxyList list = NoProxyList.parse("*");

        assertThat(list.matches(null, 80)).isFalse();
        assertThat(list.matches(" ", 80)).isFalse();
    }
}
