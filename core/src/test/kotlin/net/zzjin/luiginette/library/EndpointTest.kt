// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EndpointTest {
    @Test fun anInlinePortAndUserAreSeparatedFromTheHost() {
        assertEquals(Endpoint("example.local"), Endpoint.parse(" example.local "))
        assertEquals(Endpoint("192.0.2.1", 5901), Endpoint.parse("192.0.2.1:5901"))
        assertEquals(Endpoint("example.com", 65535, "dev"), Endpoint.parse("vnc://dev@example.com:65535/"))
        assertEquals(Endpoint("example.com.", 1), Endpoint.parse("rfb://example.com.:1"))
    }

    @Test fun onlyBracketsDisambiguateAnIpv6Port() {
        assertEquals(Endpoint("2001:db8::1:5900"), Endpoint.parse("2001:db8::1:5900"))
        assertEquals(Endpoint("2001:db8::1", 5900), Endpoint.parse("[2001:db8::1]:5900"))
        assertEquals(Endpoint("fe80::1%3"), Endpoint.parse("[fe80::1%3]"))
        assertEquals(Endpoint("fe80::1%wlan0"), Endpoint.parse("fe80::1%wlan0"))
        assertEquals(Endpoint("::"), Endpoint.parse("::"))
        assertEquals(Endpoint("2001:db8:0:0:0:0:0:1"), Endpoint.parse("2001:db8:0:0:0:0:0:1"))
        assertEquals(Endpoint("::ffff:192.0.2.1"), Endpoint.parse("::ffff:192.0.2.1"))
    }

    @Test fun credentialsAndMalformedHostsCannotBecomeSavedAddresses() {
        listOf(
            "", "  ", "dev@", "dev:password@example.com", "vnc://dev%3Asecret@example.com",
            "https://example.com", "example.com/path", "example.com?x", "two words", "-example",
            "example..com", ".", "x".repeat(64), "a.".repeat(128), "x".repeat(513),
            "192.0.2.256", "192.0.2", "192.0.2.01", "[192.0.2.1]", "[::1", "[::1]a",
            "[::1]:", "::1%", "2001::db8::1", "abc:def:ghi", "::1%a%b", "::1/128",
            ":::1", "::1:", "::ffff:192.0.2.300", "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8::", "::fffff",
        ).forEach { assertNull(it, Endpoint.parse(it)) }
    }

    @Test fun portsAreUnsignedDecimalTcpPortNumbers() {
        listOf("", "0", "65536", "+1", "1.2", "12345678901234567890", "-1", " 1").forEach {
            assertNull(it, Endpoint.parsePort(it))
            assertNull(it, Endpoint.parse("example.com:$it"))
        }
        assertEquals(1, Endpoint.parsePort("1"))
        assertEquals(65535, Endpoint.parsePort("65535"))
    }
}
