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

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Serializable
internal data class NetProxyConfig(
    val enabled: Boolean = false,
    val type: NetProxyType = NetProxyType.HTTP,
    val host: String = "",
    val port: Int = 7890,
    val username: String = "",
    val password: String = "",
    val bypassHosts: String = "",
) {
    fun validatedAddress(): ProxyAddress? =
        if (!enabled) null else ProxyAddress.parse(type, host, port)

    fun redactedSummary(): String {
        val addr = ProxyAddress.parse(type, host, port)?.toSafeUriString() ?: "${type.scheme}://<invalid>"
        val authTag = if (username.isNotBlank()) " (auth)" else ""
        return if (enabled) "$addr$authTag" else "Disabled"
    }
}

/**
 * AES-GCM encrypted storage (`filesDir/etax_net_proxy.bin`) using Android Keystore,
 * with local random key fallback for non-Keystore JVM unit tests. Never logs credentials.
 */
internal class NetProxyStore(
    private val fileProvider: () -> File?,
) {
    private val lock = Any()

    fun load(): NetProxyConfig = synchronized(lock) {
        val file = runCatching { fileProvider() }.getOrNull() ?: return NetProxyConfig()
        if (!file.isFile) return NetProxyConfig()
        return runCatching {
            val bytes = file.readBytes()
            val plain = decrypt(bytes)
            json.decodeFromString<NetProxyConfig>(String(plain, Charsets.UTF_8))
        }.onFailure { err ->
            runCatching {
                AndroidAgentLogger.warnThrottled("net_proxy_load_failed") {
                    "Failed to load encrypted net proxy config: type=${err.safeLogType()}"
                }
            }
        }.getOrDefault(NetProxyConfig())
    }

    fun save(config: NetProxyConfig): Boolean = synchronized(lock) {
        val file = runCatching { fileProvider() }.getOrNull() ?: return false
        return runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val plain = json.encodeToString(config).toByteArray(Charsets.UTF_8)
            val encrypted = encrypt(plain)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(encrypted)
            if (!tmp.renameTo(file)) {
                file.writeBytes(encrypted)
                tmp.delete()
            }
            true
        }.onFailure { err ->
            runCatching {
                AndroidAgentLogger.warnThrottled("net_proxy_save_failed") {
                    "Failed to save encrypted net proxy config: type=${err.safeLogType()}"
                }
            }
        }.getOrDefault(false)
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val keyResult = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyResult.key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plain)
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeByte(MAGIC_VERSION)
            out.writeByte(keyResult.mode)
            out.writeInt(iv.size)
            out.write(iv)
            if (keyResult.mode == MODE_LOCAL_KEY) {
                val rawKey = keyResult.key.encoded
                out.writeInt(rawKey.size)
                out.write(rawKey)
            }
            out.writeInt(ciphertext.size)
            out.write(ciphertext)
        }
        return baos.toByteArray()
    }

    private fun decrypt(payload: ByteArray): ByteArray {
        DataInputStream(ByteArrayInputStream(payload)).use { input ->
            val version = input.readByte().toInt()
            require(version == MAGIC_VERSION) { "Unsupported proxy binary version: $version" }
            val mode = input.readByte().toInt()
            val ivLen = input.readInt().coerceIn(8, 32)
            val iv = ByteArray(ivLen).also { input.readFully(it) }
            val key: SecretKey = when (mode) {
                MODE_KEYSTORE -> loadAndroidKeystoreKey()
                    ?: throw IllegalStateException("Keystore key unavailable")
                MODE_LOCAL_KEY -> {
                    val keyLen = input.readInt().coerceIn(16, 64)
                    val keyBytes = ByteArray(keyLen).also { input.readFully(it) }
                    SecretKeySpec(keyBytes, "AES")
                }
                else -> throw IllegalStateException("Unsupported cipher mode: $mode")
            }
            val ctLen = input.readInt().coerceIn(1, 1024 * 1024)
            val ciphertext = ByteArray(ctLen).also { input.readFully(it) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ciphertext)
        }
    }

    private data class KeyInfo(val key: SecretKey, val mode: Int)

    private fun getOrCreateKey(): KeyInfo {
        val keystoreKey = runCatching { loadOrCreateAndroidKeystoreKey() }.getOrNull()
        if (keystoreKey != null) return KeyInfo(keystoreKey, MODE_KEYSTORE)
        val randomKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return KeyInfo(SecretKeySpec(randomKey, "AES"), MODE_LOCAL_KEY)
    }

    private fun loadOrCreateAndroidKeystoreKey(): SecretKey {
        loadAndroidKeystoreKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private fun loadAndroidKeystoreKey(): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return ks.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "etax_net_proxy_aes_gcm"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val MAGIC_VERSION = 1
        const val MODE_KEYSTORE = 1
        const val MODE_LOCAL_KEY = 2
        const val GCM_TAG_BITS = 128

        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
