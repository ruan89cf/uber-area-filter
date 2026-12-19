package com.ligeirinho.filtrocorridas

import android.content.SharedPreferences
import com.ligeirinho.filtrocorridas.push.PushConfig
import com.ligeirinho.filtrocorridas.push.PushRegistrar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes unitarios de notificacoes push FCM da v3.50 (72):
 * - PushConfig.parsePushPayload (todas as acoes, fallback titulo/corpo, rejeicao de vazio, acao desconhecida, URLs)
 * - PushConfig.resolveIntentAction (primeiro plano x segundo plano do FCM)
 * - PushRegistrar estado de sincronizacao, deduplicacao e limpeza no logout
 */
class PushNotificationV350Test {

    private class InMemoryPrefs : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            map[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var cleared = false
            private val removed = LinkedHashSet<String>()

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed.add(key) }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (cleared) map.clear()
                removed.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    @Test
    fun parsePushPayloadSupportsAllAllowedActions() {
        val actions = listOf(
            PushConfig.ACTION_OPEN_APP,
            PushConfig.ACTION_COMMUNITY,
            PushConfig.ACTION_REFERRAL,
            PushConfig.ACTION_PLANS
        )
        for (act in actions) {
            val parsed = PushConfig.parsePushPayload(
                data = mapOf(
                    "pushId" to "push_$act",
                    "action" to "  ${act.uppercase()}  ",
                    "title" to "Aviso oficial",
                    "body" to "Confira a novidade no app."
                ),
                notifTitle = null,
                notifBody = null
            )
            assertNotNull("Esperava payload valido para $act", parsed)
            assertEquals("push_$act", parsed!!.pushId)
            assertEquals(act, parsed.action)
            assertEquals("Aviso oficial", parsed.title)
            assertEquals("Confira a novidade no app.", parsed.body)
        }
    }

    @Test
    fun parsePushPayloadFallsBackBetweenNotificationAndDataFields() {
        // Apenas notification (ex.: envio direto pelo Console do Firebase)
        val fromNotifOnly = PushConfig.parsePushPayload(
            data = emptyMap(),
            notifTitle = "  Novidade 3.50  ",
            notifBody = "  Chegou a nova versao do Ligeirinho!  "
        )
        assertNotNull(fromNotifOnly)
        assertEquals("Novidade 3.50", fromNotifOnly!!.title)
        assertEquals("Chegou a nova versao do Ligeirinho!", fromNotifOnly.body)
        assertEquals(PushConfig.ACTION_OPEN_APP, fromNotifOnly.action)

        // Apenas data (push silencioso/data-only)
        val fromDataOnly = PushConfig.parsePushPayload(
            data = mapOf(
                "title" to "Mural atualizado",
                "body" to "Veja os novos avisos na comunidade.",
                "action" to "community"
            ),
            notifTitle = null,
            notifBody = null
        )
        assertNotNull(fromDataOnly)
        assertEquals("Mural atualizado", fromDataOnly!!.title)
        assertEquals("Veja os novos avisos na comunidade.", fromDataOnly.body)
        assertEquals(PushConfig.ACTION_COMMUNITY, fromDataOnly.action)

        // Misto: titulo na notification e corpo no data
        val mixed = PushConfig.parsePushPayload(
            data = mapOf("body" to "Corpo vindo do data"),
            notifTitle = "Titulo da notification",
            notifBody = "   "
        )
        assertNotNull(mixed)
        assertEquals("Titulo da notification", mixed!!.title)
        assertEquals("Corpo vindo do data", mixed.body)
    }

    @Test
    fun parsePushPayloadRejectsEmptyOrIncompletePayloads() {
        assertNull(PushConfig.parsePushPayload(emptyMap(), null, null))
        assertNull(PushConfig.parsePushPayload(mapOf("title" to "   ", "body" to "   "), " ", " "))
        assertNull(PushConfig.parsePushPayload(mapOf("title" to "Sem corpo"), null, null))
        assertNull(PushConfig.parsePushPayload(mapOf("body" to "Sem titulo"), null, null))
        assertNull(PushConfig.parsePushPayload(emptyMap(), "So titulo", ""))
        assertNull(PushConfig.parsePushPayload(emptyMap(), "", "So corpo"))
    }

    @Test
    fun parsePushPayloadMapsUnknownActionToOpenApp() {
        val unknown = listOf("unknown", "checkout", "open_url", "delete_all", "", "   ")
        for (raw in unknown) {
            val parsed = PushConfig.parsePushPayload(
                data = mapOf("title" to "Teste", "body" to "Mensagem", "action" to raw),
                notifTitle = null,
                notifBody = null
            )
            assertNotNull(parsed)
            assertEquals(PushConfig.ACTION_OPEN_APP, parsed!!.action)
        }
    }

    @Test
    fun parsePushPayloadStripsDisallowedUrlsAndAllowsSafeHttps() {
        val disallowed = listOf(
            "http://ligeirinho.app/aviso",
            "javascript:alert(1)",
            "intent://scan/#Intent;end",
            "file:///etc/passwd",
            "https://ligeirinho.app/conta",
            "https://www.mercadopago.com.br/checkout/v1/redirect",
            "https://mpago.la/12345",
            "https://ligeirinho.app/pix/pagar",
            "https://ligeirinho.app@evil.example/phish",
            "https://localhost/test",
            "   "
        )
        for (bad in disallowed) {
            val parsed = PushConfig.parsePushPayload(
                data = mapOf("title" to "Aviso", "body" to "Corpo", "url" to bad),
                notifTitle = null,
                notifBody = null
            )
            assertNotNull(parsed)
            assertNull("URL proibida deveria ser removida: $bad", parsed!!.url)
        }

        val allowed = PushConfig.parsePushPayload(
            data = mapOf("title" to "Aviso", "body" to "Corpo", "url" to " https://ligeirinho.app/novidades "),
            notifTitle = null,
            notifBody = null
        )
        assertNotNull(allowed)
        assertEquals("https://ligeirinho.app/novidades", allowed!!.url)
    }

    @Test
    fun resolveIntentActionHandlesForegroundAndBackgroundExtras() {
        assertNull(PushConfig.resolveIntentAction(null, null))
        assertNull(PushConfig.resolveIntentAction("  ", ""))
        assertEquals(PushConfig.ACTION_COMMUNITY, PushConfig.resolveIntentAction("community", null))
        assertEquals(PushConfig.ACTION_REFERRAL, PushConfig.resolveIntentAction(null, "REFERRAL"))
        assertEquals(PushConfig.ACTION_PLANS, PushConfig.resolveIntentAction("plans", "community"))
        assertEquals(PushConfig.ACTION_OPEN_APP, PushConfig.resolveIntentAction("acao_invalida", null))
    }

    @Test
    fun tokenValidationAndNotificationIdsAreSafe() {
        assertFalse(PushConfig.isValidToken(null))
        assertFalse(PushConfig.isValidToken("short_token"))
        assertFalse(PushConfig.isValidToken("a".repeat(25) + " space"))
        assertTrue(PushConfig.isValidToken("fcm_token_example_1234567890_abcdef"))

        val id1 = PushConfig.notificationId("push-1")
        val id2 = PushConfig.notificationId("push-2")
        assertTrue(id1 > 0)
        assertTrue(id2 > 0)
        assertEquals(id1, PushConfig.notificationId("push-1"))
        assertNotEquals(id1, id2)
    }

    @Test
    fun pushRegistrarTracksSyncStateAndResetsOnLogout() {
        val prefs = InMemoryPrefs()
        val tokenA = "fcm_token_alpha_1234567890_abcdef"
        val tokenB = "fcm_token_bravo_1234567890_abcdef"

        assertTrue(PushRegistrar.needsSync(prefs, tokenA, "sub-1", "play", 72, force = false))

        PushRegistrar.markSynced(prefs, tokenA, "sub-1", "play", 72, nowMs = 1_000L)
        assertFalse(PushRegistrar.needsSync(prefs, tokenA, "sub-1", "play", 72, force = false))
        assertTrue(PushRegistrar.needsSync(prefs, tokenA, "sub-1", "play", 72, force = true))
        assertTrue(PushRegistrar.needsSync(prefs, tokenB, "sub-1", "play", 72, force = false))
        assertTrue(PushRegistrar.needsSync(prefs, tokenA, "sub-2", "play", 72, force = false))
        assertTrue(PushRegistrar.needsSync(prefs, tokenA, "sub-1", "sideload", 72, force = false))
        assertTrue(PushRegistrar.needsSync(prefs, tokenA, "sub-1", "play", 73, force = false))

        PushRegistrar.clearSyncState(prefs)
        assertTrue(PushRegistrar.needsSync(prefs, tokenA, "sub-1", "play", 72, force = false))
    }
}
