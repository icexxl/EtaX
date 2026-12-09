/*
 * Copyright 2026 wangzan101
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.icexxl.etax.enhance.net

import java.net.InetAddress
import java.util.Locale

/**
 * Local/loopback/LAN and custom bypass host matching shared between OkHttp, WebView, and Linux shells.
 * Ported & adapted from wangzan101/mika LocalHosts.kt (Apache-2.0).
 */
internal object LocalHosts {
    val DEFAULT_BYPASS_TOKENS = listOf(
        "localhost",
        "127.0.0.1",
        "::1",
        "10.0.0.0/8",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "169.254.0.0/16",
        "*.local",
    )

    fun isBypassed(rawHost: String?, customBypassList: String = ""): Boolean {
        val host = rawHost?.trim()?.removeSurrounding("[", "]")?.lowercase(Locale.ROOT) ?: return true
        if (host.isEmpty()) return true
        if (host == "localhost" || host == "localhost." || host.endsWith(".local")) return true
        if (isPrivateOrLoopbackLiteral(host)) return true

        val rules = parseBypassRules(customBypassList)
        return rules.any { rule -> matchesRule(host, rule) }
    }

    fun buildNoProxyEnv(customBypassList: String = ""): String =
        (DEFAULT_BYPASS_TOKENS + parseBypassRules(customBypassList))
            .distinct()
            .joinToString(",")

    fun buildWebViewBypassRules(customBypassList: String = ""): List<String> =
        (DEFAULT_BYPASS_TOKENS + parseBypassRules(customBypassList))
            .map { token ->
                if (':' in token && !token.startsWith("[") && '/' !in token) "[$token]" else token
            }
            .distinct()

    fun parseBypassRules(raw: String): List<String> =
        raw.split(',', ';', '\n')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }

    private fun matchesRule(host: String, rule: String): Boolean {
        if (rule == "<local>") return '.' !in host
        if (rule.startsWith("*.")) {
            val suffix = rule.removePrefix("*.")
            return host == suffix || host.endsWith(".$suffix")
        }
        if (rule.startsWith(".")) {
            val suffix = rule.removePrefix(".")
            return host == suffix || host.endsWith(".$suffix")
        }
        if ('/' in rule && IPV4_REGEX.matches(host)) {
            return matchesIpv4Cidr(host, rule)
        }
        return host == rule
    }

    private fun isPrivateOrLoopbackLiteral(host: String): Boolean {
        if (IPV4_REGEX.matches(host)) {
            val octets = host.split('.').mapNotNull { it.toIntOrNull() }
            if (octets.size != 4) return false
            val (a, b, _, _) = octets
            return a == 127 ||
                a == 10 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 169 && b == 254) ||
                a == 0
        }
        if (':' in host) {
            return runCatching {
                val addr = InetAddress.getByName(host)
                addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isAnyLocalAddress
            }.getOrDefault(host == "::1" || host == "::")
        }
        return false
    }

    private fun matchesIpv4Cidr(host: String, cidr: String): Boolean {
        val parts = cidr.split('/')
        if (parts.size != 2) return false
        val prefix = parts[1].toIntOrNull()?.takeIf { it in 0..32 } ?: return false
        val base = ipv4ToInt(parts[0]) ?: return false
        val target = ipv4ToInt(host) ?: return false
        val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
        return (base and mask) == (target and mask)
    }

    private fun ipv4ToInt(ip: String): Int? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        var acc = 0
        for (p in parts) {
            val v = p.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
            acc = (acc shl 8) or v
        }
        return acc
    }

    private val IPV4_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")
}
