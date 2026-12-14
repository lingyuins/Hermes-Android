package com.xiaoxing.app.hermes

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ConnectionProtocol { API_SERVER, DASHBOARD }

data class Environment(val id: String = UUID.randomUUID().toString(), val name: String,
    val baseUrl: String, val local: Boolean = false,
    val protocol: ConnectionProtocol = ConnectionProtocol.API_SERVER, val profile: String = "default")

/** Tokens and pending prompts are encrypted, bound to the install's non-exportable key. */
class EnvironmentStore(context: Context) {
    private val prefs = context.getSharedPreferences("hermes-environments", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("xiaoxing-hermes", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("xiaoxing-hermes", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    @Synchronized
    fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }
    @Synchronized
    fun decrypt(value: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        }
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }
    fun environments(): List<Environment> {
        val json = JSONArray(prefs.getString("environments", "[]"))
        return List(json.length()) { json.getJSONObject(it).let { row ->
            Environment(row.getString("id"), row.getString("name"), row.getString("base"), row.getBoolean("local"),
                ConnectionProtocol.valueOf(row.optString("protocol", ConnectionProtocol.API_SERVER.name)),
                row.optString("profile", "default"))
        } }
    }
    fun save(environment: Environment, token: String) {
        val list = environments().filterNot { it.id == environment.id } + environment
        val json = JSONArray()
        list.forEach { json.put(encodeEnvironment(it)) }
        check(prefs.edit().putString("environments", json.toString()).putString("token:${environment.id}", encrypt(token)).commit())
    }
    fun token(id: String): String = prefs.getString("token:$id", null)?.let(::decrypt).orEmpty()
    fun active(): String? = prefs.getString("active", null)
    fun activate(id: String?) { check(prefs.edit().putString("active", id).commit()) }
    fun cookies(id: String): String = prefs.getString("cookies:$id", null)?.let(::decrypt).orEmpty()
    fun cookies(id: String, value: String) { check(prefs.edit().putString("cookies:$id", encrypt(value)).commit()) }
    private fun stateKey(id: String, profile: String): String =
        if (profile == "default") "state:$id" else "state:$id:${java.net.URLEncoder.encode(profile, "UTF-8")}"
    private fun skillTaskKey(id: String, profile: String): String =
        "skill-task:$id:${java.net.URLEncoder.encode(profile, "UTF-8")}"
    fun state(id: String, profile: String = "default"): JSONObject =
        prefs.getString(stateKey(id, profile), null)?.let { JSONObject(decrypt(it)) } ?: JSONObject()
    fun state(id: String, value: JSONObject, profile: String = "default") {
        check(prefs.edit().putString(stateKey(id, profile), encrypt(value.toString())).commit())
    }
    fun skillTask(id: String, profile: String): JSONObject =
        prefs.getString(skillTaskKey(id, profile), null)?.let { JSONObject(decrypt(it)) } ?: JSONObject()
    fun skillTask(id: String, profile: String, value: JSONObject?) {
        val edit = prefs.edit()
        if (value == null) edit.remove(skillTaskKey(id, profile))
        else edit.putString(skillTaskKey(id, profile), encrypt(value.toString()))
        check(edit.commit())
    }
    private fun encodeEnvironment(environment: Environment): JSONObject = JSONObject()
        .put("id", environment.id).put("name", environment.name).put("base", environment.baseUrl)
        .put("local", environment.local).put("protocol", environment.protocol.name).put("profile", environment.profile)
    fun remove(id: String) {
        val json = JSONArray()
        environments().filterNot { it.id == id }.forEach { json.put(encodeEnvironment(it)) }
        val edit = prefs.edit().putString("environments", json.toString()).remove("token:$id").remove("cookies:$id")
        prefs.all.keys.filter { it == "state:$id" || it.startsWith("state:$id:") || it.startsWith("skill-task:$id:") }.forEach(edit::remove)
        if (active() == id) edit.remove("active")
        check(edit.commit())
    }
}
