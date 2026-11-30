package sbs.moxtu.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val Context.moxtuDataStore by preferencesDataStore(name = "moxtu_preferences")

class AppStore(context: Context) {
    private val dataStore = context.applicationContext.moxtuDataStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val data = dataStore.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val preferences: StateFlow<AppPreferences> = data.map(::readPreferences)
        .stateIn(scope, SharingStarted.Eagerly, AppPreferences())

    suspend fun session(site: SiteConfig): Session? = withContext(Dispatchers.IO) {
        val key = sessionKey(site)
        val encoded = data.first()[key] ?: return@withContext null
        try {
            val clear = decrypt(encoded, site.key)
            val payload = apiJson.parseToJsonElement(clear).asObject()
            val token = payload.str("token")
            if (token.isBlank()) return@withContext null
            Session(token, credentialScope(site, token), payload.str("userId"))
        } catch (_: GeneralSecurityException) {
            dataStore.edit { it.remove(key) }
            null
        } catch (_: IllegalArgumentException) {
            dataStore.edit { it.remove(key) }
            null
        }
    }

    suspend fun saveSession(site: SiteConfig, token: String, userId: String = "") = withContext(Dispatchers.IO) {
        require(token.isNotBlank() && token.none(Char::isISOControl)) { "访问令牌格式不合法" }
        val payload = buildJsonObject { put("token", token); put("userId", userId) }.toString()
        val encrypted = encrypt(payload, site.key)
        dataStore.edit { it[sessionKey(site)] = encrypted }
        Unit
    }

    suspend fun clearSession(site: SiteConfig) {
        dataStore.edit { it.remove(sessionKey(site)) }
    }

    suspend fun setSite(site: SiteConfig) {
        dataStore.edit {
            it[ROOT_URL] = SiteConfig.normalize(site.rootUrl, site.allowHttp).rootUrl
            it[API_VERSION] = site.version.name
            it[ALLOW_HTTP] = site.allowHttp
        }
    }

    suspend fun setTheme(theme: String) {
        require(theme in setOf("system", "light", "dark")) { "主题设置不合法" }
        dataStore.edit { it[THEME] = theme }
    }

    suspend fun setLinkFormat(format: String) {
        dataStore.edit { it[LINK_FORMAT] = format.ifBlank { "direct" } }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        dataStore.edit { it[WIFI_ONLY] = enabled }
    }

    private fun readPreferences(values: Preferences): AppPreferences {
        val site = try {
            SiteConfig.normalize(values[ROOT_URL].orEmpty(), values[ALLOW_HTTP] ?: false).copy(
                version = values[API_VERSION]?.let { saved -> ApiVersion.entries.find { it.name == saved } } ?: ApiVersion.V2,
            )
        } catch (_: IllegalArgumentException) {
            SiteConfig()
        }
        return AppPreferences(site, values[THEME] ?: "system", values[LINK_FORMAT] ?: "direct", values[WIFI_ONLY] ?: false)
    }

    private fun sessionKey(site: SiteConfig) = stringPreferencesKey("session_${sha256(site.key)}")

    private fun encrypt(clear: String, siteKey: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        cipher.updateAAD(siteKey.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        return "${encoder.encodeToString(cipher.iv)}:${encoder.encodeToString(cipher.doFinal(clear.toByteArray(Charsets.UTF_8)))}"
    }

    private fun decrypt(encoded: String, siteKey: String): String {
        val parts = encoded.split(':', limit = 2)
        require(parts.size == 2)
        val decoder = Base64.getDecoder()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, decoder.decode(parts[0])))
        cipher.updateAAD(siteKey.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(decoder.decode(parts[1])), Charsets.UTF_8)
    }

    companion object {
        private const val KEY_ALIAS = "moxtu.session.aes"
        private val ROOT_URL = stringPreferencesKey("site_root")
        private val API_VERSION = stringPreferencesKey("api_version")
        private val ALLOW_HTTP = booleanPreferencesKey("allow_http")
        private val THEME = stringPreferencesKey("theme")
        private val LINK_FORMAT = stringPreferencesKey("link_format")
        private val WIFI_ONLY = booleanPreferencesKey("wifi_only")

        @Synchronized private fun encryptionKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
                generateKey()
            }
        }
    }
}

internal fun credentialScope(site: SiteConfig, token: String): String = sha256("${site.key}\u0000$token")

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
