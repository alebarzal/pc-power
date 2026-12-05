package com.pcpower.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.configStore by preferencesDataStore("config")

/**
 * Guarda la configuración en DataStore cifrada con AES-GCM. La clave vive en el
 * Android Keystore y nunca sale del dispositivo (el token del agente va aquí).
 */
object ConfigRepository {
    private val KEY = stringPreferencesKey("blob")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun flow(context: Context): Flow<PcConfig> =
        context.applicationContext.configStore.data.map { prefs ->
            prefs[KEY]?.let { decode(it) } ?: PcConfig()
        }

    suspend fun get(context: Context): PcConfig = flow(context).first()

    suspend fun save(context: Context, config: PcConfig) {
        val blob = Crypto.encrypt(json.encodeToString(PcConfig.serializer(), config))
        context.applicationContext.configStore.edit { it[KEY] = blob }
    }

    private fun decode(blob: String): PcConfig? = runCatching {
        json.decodeFromString(PcConfig.serializer(), Crypto.decrypt(blob))
    }.getOrNull()
}

/** Cifrado AES-256-GCM con clave del Android Keystore. */
private object Crypto {
    private const val ALIAS = "pcpower_config"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(data, Base64.NO_WRAP)
    }

    fun decrypt(blob: String): String {
        val data = Base64.decode(blob, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        return String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
    }
}
