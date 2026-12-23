package org.androlinux.app.bridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryStore : SecretStore {
    val map = mutableMapOf<String, String>()
    override fun get(name: String) = map[name]
    override fun set(name: String, secret: String) { map[name] = secret }
    override fun remove(name: String) = map.remove(name) != null
    override fun names() = map.keys.toList()
    override var pinHash: String? = null
}

class VaultProtocolTest {
    private var now = 0L
    private val store = MemoryStore()
    private val vault = VaultProtocol(store) { now }

    private fun call(json: String) = Json.parseToJsonElement(vault.handleLine(json)).jsonObject
    private fun code(json: String) = call(json)["code"]?.jsonPrimitive?.content

    @Test fun setGetListRemove() {
        assertTrue(call("""{"op":"set","name":"token:kaggle","secret":"abc"}""")["ok"]!!.jsonPrimitive.boolean)
        assertEquals("abc", call("""{"op":"get","name":"token:kaggle"}""")["secret"]!!.jsonPrimitive.content)
        assertEquals("[\"token:kaggle\"]", call("""{"op":"list"}""")["names"].toString())
        assertTrue(call("""{"op":"remove","name":"token:kaggle"}""")["ok"]!!.jsonPrimitive.boolean)
        assertEquals("not_found", code("""{"op":"get","name":"token:kaggle"}"""))
    }

    @Test fun badRequests() {
        assertEquals("protocol", code("not json"))
        assertEquals("bad_request", code("""{"op":"explode"}"""))
        assertEquals("bad_request", code("""{"op":"set","name":"x","secret":""}"""))
    }

    @Test fun pinProtectsChangesNotReads() {
        store.map["token:a"] = "1"
        assertTrue(vault.setPin("4321", null))
        assertTrue(call("""{"op":"status"}""")["pin_set"]!!.jsonPrimitive.boolean)
        assertEquals("pin_required", code("""{"op":"set","name":"b","secret":"2"}"""))
        assertEquals("bad_pin", code("""{"op":"set","name":"b","secret":"2","pin":"0000"}"""))
        assertTrue(call("""{"op":"set","name":"b","secret":"2","pin":"4321"}""")["ok"]!!.jsonPrimitive.boolean)
        assertEquals("1", call("""{"op":"get","name":"token:a"}""")["secret"]!!.jsonPrimitive.content)
        assertFalse(vault.setPin("", "wrong"))
        assertTrue(vault.setPin("", "4321"))
        assertFalse(call("""{"op":"status"}""")["pin_set"]!!.jsonPrimitive.boolean)
    }

    @Test fun lockoutAfterFiveWrongPins() {
        vault.setPin("4321", null)
        repeat(VaultProtocol.MAX_FAILURES) { code("""{"op":"pin_check","pin":"0000"}""") }
        assertEquals("locked", code("""{"op":"pin_check","pin":"4321"}"""))
        now += VaultProtocol.LOCKOUT_MS + 1
        assertTrue(call("""{"op":"pin_check","pin":"4321"}""")["ok"]!!.jsonPrimitive.boolean)
    }

    /** Same PIN hash as hoodfit/devvault.py, so the formats can't drift apart. */
    @Test fun pinHashMatchesPythonVault() {
        val salt = ByteArray(16) { it.toByte() }
        assertEquals(
            "000102030405060708090a0b0c0d0e0f:5026faee3a1304fc6cd62c95902d596340177ede4d50189707d39a26720e8fba",
            Pin.hash("1234", salt),
        )
        assertTrue(Pin.verify("1234", Pin.hash("1234")))
        assertFalse(Pin.verify("1235", Pin.hash("1234")))
    }
}
