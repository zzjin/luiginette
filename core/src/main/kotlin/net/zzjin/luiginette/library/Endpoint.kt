// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0

package net.zzjin.luiginette.library

import java.net.IDN

/** An address pasted into the editor. A missing port or account leaves its separate field alone. */
data class Endpoint(val host: String, val port: Int? = null, val account: String? = null) {
    companion object {
        const val DEFAULT_PORT = 5900
        const val MAX_ADDRESS_LENGTH = 512

        /** Accepts host names, IP literals, and RFB URLs without passwords, paths or queries. */
        fun parse(input: String): Endpoint? {
            if (input.length > MAX_ADDRESS_LENGTH) return null
            var address = input.trim()
            if (address.any { it.isWhitespace() || it.isISOControl() }) return null
            if ("://" in address) {
                if (address.substringBefore("://").lowercase() !in setOf("vnc", "rfb")) return null
                address = address.substringAfter("://").removeSuffix("/")
            }
            val account = if ('@' in address) {
                val user = address.substringBefore('@')
                if (user.isEmpty() || user.any { it in ":/?#%" }) return null
                address = address.substringAfter('@')
                user
            } else null

            val host: String
            val suffix: String
            when {
                address.startsWith('[') -> {
                    if (']' !in address) return null
                    host = address.substringAfter('[').substringBefore(']')
                    if (!isIpv6(host)) return null
                    suffix = address.substringAfter(']')
                }
                address.count { it == ':' } > 1 -> {
                    // A bare IPv6 address never contributes a port, even when its last group is decimal.
                    if (!isIpv6(address)) return null
                    return Endpoint(address, account = account)
                }
                else -> {
                    val raw = address.substringBefore(':')
                    host = dnsOrIpv4(raw) ?: return null
                    suffix = address.drop(raw.length)
                }
            }
            if (suffix.isEmpty()) return Endpoint(host, account = account)
            if (!suffix.startsWith(':')) return null
            return Endpoint(host, parsePort(suffix.drop(1)) ?: return null, account)
        }

        fun parsePort(text: String): Int? {
            if (text.length !in 1..5 || !text.all { it in '0'..'9' }) return null
            return text.toInt().takeIf { it in 1..65535 }
        }

        private fun dnsOrIpv4(raw: String): String? {
            val host = try {
                IDN.toASCII(raw, IDN.USE_STD3_ASCII_RULES)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val name = host.removeSuffix(".")
            if (name.length !in 1..253 || name.split('.').any { it.length !in 1..63 }) return null
            if (host.all { it in '0'..'9' || it == '.' } && !isIpv4(host)) return null
            return host
        }

        private fun isIpv4(host: String): Boolean {
            val octets = host.split('.')
            return octets.size == 4 && octets.all {
                it.length in 1..3 && it.all { c -> c in '0'..'9' } &&
                    (it.length == 1 || !it.startsWith('0')) && it.toInt() <= 255
            }
        }

        // This runs on every edit. Even a malformed literal must never fall through to DNS.
        private fun isIpv6(host: String): Boolean {
            if ('%' in host) {
                val scope = host.substringAfter('%')
                if (scope.isEmpty() || scope.any { !it.isLetterOrDigit() && it !in "-_." }) return false
            }
            var literal = host.substringBefore('%')
            if (':' !in literal) return false
            if ('.' in literal) {
                if (!isIpv4(literal.substringAfterLast(':'))) return false
                literal = literal.substringBeforeLast(':') + ":0:0"
            }
            val sides = literal.split("::")
            if (sides.size > 2) return false
            val groups = sides.filter { it.isNotEmpty() }.flatMap { it.split(':') }
            if (sides.size == 1 && groups.size != 8 || sides.size == 2 && groups.size >= 8) return false
            return groups.all { it.length in 1..4 && it.all { c -> c in "0123456789abcdefABCDEF" } }
        }
    }
}
