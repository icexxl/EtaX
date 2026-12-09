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

import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal enum class NetProxyType(val scheme: String, val label: String) {
    HTTP("http", "HTTP"),
    SOCKS5("socks5", "SOCKS5"),
}

internal data class ProxyAddress(
    val type: NetProxyType,
    val host: String,
    val port: Int,
) {
    fun toJavaProxy(): Proxy = when (type) {
        NetProxyType.HTTP -> Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
        NetProxyType.SOCKS5 -> Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(host, port))
    }

    fun toSafeUriString(): String {
        val formattedHost = if (':' in host && !host.startsWith("[")) "[$host]" else host
        return "${type.scheme}://$formattedHost:$port"
    }

    fun toEnvUrl(username: String, password: String): String {
        val formattedHost = if (':' in host && !host.startsWith("[")) "[$host]" else host
        val cleanUser = username.trim()
        val auth = if (cleanUser.isNotEmpty()) {
            val encodedUser = urlEncode(cleanUser)
            val encodedPass = urlEncode(password)
            "$encodedUser:$encodedPass@"
        } else {
            ""
        }
        return "${type.scheme}://$auth$formattedHost:$port"
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    companion object {
        fun normalizeHost(raw: String): String =
            raw.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .removePrefix("socks5://")
                .removePrefix("socks://")
                .trimEnd('/')
                .trim()

        fun parse(
            type: NetProxyType,
            rawHost: String,
            port: Int,
        ): ProxyAddress? {
            val host = normalizeHost(rawHost)
            if (host.isBlank() || port !in 1..65535) return null
            if (host.any { it.isWhitespace() || it == '@' || it == '/' || it == '\\' }) return null
            return ProxyAddress(type = type, host = host, port = port)
        }
    }
}
