package org.androlinux.app.bridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Where secrets are kept. On the phone: [KeyVault] (Android Keystore). In tests: a map. */
interface SecretStore {
    fun get(name: String): String?
    fun set(name: String, secret: String)
    fun remove(name: String): Boolean
    fun names(): List<String>
    var pinHash: String?
}

/**
 * The key vault protocol spoken with hoodfit inside Linux.
 * Must stay identical to hoodfit/hoodfit/devvault.py (see VaultProtocolTest).
 *
 * One JSON object per line. Reading a secret needs no PIN (jobs must run);
 * changing or deleting one needs the parent/teacher PIN when a PIN is set.
 */
class VaultProtocol(
    private val store: SecretStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var failures = 0
    private var lockedUntil = 0L

    fun handleLine(line: String): String {
        val reply = try {
            handle(Json.parseToJsonElement(line).jsonObject)
        } catch (e: Exception) {
            error("protocol", "invalid request")
        }
        return reply.toString()
    }

    @Synchronized
    fun handle(req: JsonObject): JsonObject {
        fun str(key: String) = (req[key] as? JsonPrimitive)?.contentOrNull ?: ""
        return when (val op = str("op")) {
            "ping" -> buildJsonObject { put("ok", true); put("version", 1); put("vault", "android") }
            "status" -> buildJsonObject { put("ok", true); put("pin_set", store.pinHash != null) }
            "list" -> buildJsonObject {
                put("ok", true)
                putJsonArray("names") { store.names().sorted().forEach { add(JsonPrimitive(it)) } }
            }
            "get" -> {
                val secret = store.get(str("name"))
                if (secret == null) error("not_found", "no secret named ${str("name")}")
                else buildJsonObject { put("ok", true); put("secret", secret) }
            }
            "set", "remove", "pin_check" -> {
                checkPin(str("pin"))?.let { return it }
                if (op == "pin_check") return ok()
                val name = str("name")
                if (name.isEmpty()) return error("bad_request", "name is required")
                if (op == "set") {
                    val secret = str("secret")
                    if (secret.isEmpty()) return error("bad_request", "secret is empty")
                    store.set(name, secret)
                    ok()
                } else {
                    if (store.remove(name)) ok() else error("not_found", "no secret named $name")
                }
            }
            else -> error("bad_request", "unknown op '$op'")
        }
    }

    /** Used by the app's own settings screen. */
    @Synchronized
    fun setPin(newPin: String?, currentPin: String?): Boolean {
        if (checkPin(currentPin ?: "") != null) return false
        store.pinHash = newPin?.takeIf { it.isNotEmpty() }?.let { Pin.hash(it) }
        return true
    }

    private fun checkPin(pin: String): JsonObject? {
        val stored = store.pinHash ?: return null
        val now = clock()
        if (now < lockedUntil) return error("locked", "too many wrong PINs, try again later")
        if (pin.isNotEmpty() && Pin.verify(pin, stored)) {
            failures = 0
            return null
        }
        if (pin.isEmpty()) return error("pin_required", "parent/teacher PIN required")
        failures++
        if (failures >= MAX_FAILURES) {
            lockedUntil = now + LOCKOUT_MS
            failures = 0
        }
        return error("bad_pin", "wrong parent/teacher PIN")
    }

    private fun ok() = buildJsonObject { put("ok", true) }
    private fun error(code: String, message: String) =
        buildJsonObject { put("ok", false); put("code", code); put("error", message) }

    companion object {
        const val MAX_FAILURES = 5
        const val LOCKOUT_MS = 30_000L
    }
}

/** PBKDF2-SHA256 PIN hashes, same format as devvault.py: "salthex:digesthex". */
object Pin {
    private const val ITERATIONS = 200_000

    fun hash(pin: String, salt: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }): String {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        val digest = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return salt.toHex() + ":" + digest.toHex()
    }

    fun verify(pin: String, stored: String): Boolean {
        val parts = stored.split(":")
        if (parts.size != 2) return false
        val candidate = hash(pin, parts[0].fromHex()).split(":")[1]
        return MessageDigest.isEqual(candidate.toByteArray(), parts[1].toByteArray())
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun String.fromHex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
