package com.ligeirinho.filtrocorridas

import android.content.SharedPreferences
import com.ligeirinho.filtrocorridas.account.PlanProducts
import com.ligeirinho.filtrocorridas.account.PlayOfferSelector
import com.ligeirinho.filtrocorridas.account.ReferralApi
import com.ligeirinho.filtrocorridas.account.ReferralPrefs
import com.ligeirinho.filtrocorridas.ui.AccountDialogs
import com.ligeirinho.filtrocorridas.ui.parseMoneyInputToCents
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes unitarios da v3.50 (72):
 * - ReferralPrefs + parser de Play Install Referrer
 * - Selecao estrita de oferta na Google Play Billing (PlayOfferSelector)
 * - Parsing JSON de /v1/referral/me, /v1/billing/mp/preview e /v1/community
 * - Mensagem de compartilhamento e conversao monetaria para centavos
 */
class ReferralAndCouponV350Test {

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

    // --------------------------------------------------------- ReferralPrefs & InstallReferrer

    @Test
    fun referralPrefsPersistsPendingCodeAndClearsProperly() {
        val prefs = InMemoryPrefs()
        assertNull(ReferralPrefs.pendingCode(prefs))
        assertFalse(ReferralPrefs.isReferrerChecked(prefs))

        ReferralPrefs.savePending(prefs, "  ruan42! ", "play_referrer")
        assertEquals("RUAN42", ReferralPrefs.pendingCode(prefs))
        assertEquals("play_referrer", ReferralPrefs.pendingSource(prefs))

        ReferralPrefs.markReferrerChecked(prefs)
        assertTrue(ReferralPrefs.isReferrerChecked(prefs))

        ReferralPrefs.clearPending(prefs)
        assertNull(ReferralPrefs.pendingCode(prefs))
        assertNull(ReferralPrefs.pendingSource(prefs))
        // Checked flag permanece true apos atribuicao
        assertTrue(ReferralPrefs.isReferrerChecked(prefs))
    }

    @Test
    fun referralPrefsCachesAndClearsOwnReferralCode() {
        val prefs = InMemoryPrefs()
        val url = ReferralPrefs.buildPlayShareUrl("com.ligeirinho.filtrocorridas", "motoka_99")
        assertEquals(
            "https://play.google.com/store/apps/details?id=com.ligeirinho.filtrocorridas&referrer=utm_source%3Dref%26utm_content%3DMOTOKA_99",
            url
        )
        assertFalse(url.contains("/conta"))

        ReferralPrefs.saveMyReferral(prefs, "motoka_99", url)
        assertEquals("MOTOKA_99", ReferralPrefs.cachedMyCode(prefs))
        assertEquals(url, ReferralPrefs.cachedPlayShareUrl(prefs))

        ReferralPrefs.clearUserCache(prefs)
        assertNull(ReferralPrefs.cachedMyCode(prefs))
        assertNull(ReferralPrefs.cachedPlayShareUrl(prefs))
    }

    @Test
    fun installReferrerParserExtractsUtmContentAndRefAndIgnoresMalformed() {
        assertEquals("RUAN42", ReferralPrefs.parseInstallReferrer("utm_source=ref&utm_content=RUAN42"))
        assertEquals("RUAN42", ReferralPrefs.parseInstallReferrer("utm_source%3Dref%26utm_content%3DRUAN42"))
        assertEquals("MOTOKA10", ReferralPrefs.parseInstallReferrer("ref=MOTOKA10"))
        assertEquals("ABC_123", ReferralPrefs.parseInstallReferrer("?utm_medium=share&refCode=abc_123"))
        assertEquals("VIP-2026", ReferralPrefs.parseInstallReferrer("utm_source=yt&utm_content=vip-2026&extra=1"))

        assertNull(ReferralPrefs.parseInstallReferrer(null))
        assertNull(ReferralPrefs.parseInstallReferrer(""))
        assertNull(ReferralPrefs.parseInstallReferrer("   "))
        assertNull(ReferralPrefs.parseInstallReferrer("utm_source=google-play&utm_medium=organic"))
        assertNull(ReferralPrefs.parseInstallReferrer("utm_content=(not set)"))
        assertNull(ReferralPrefs.parseInstallReferrer("utm_content=organic"))
        assertNull(ReferralPrefs.parseInstallReferrer("ref=ab")) // curto demais (< 3)
        assertNull(ReferralPrefs.parseInstallReferrer("===&&&malformed"))
    }

    // --------------------------------------------------------- PlayOfferSelector (BillingManager Phase 0)

    @Test
    fun playOfferSelectorStrictlyPicksBasePlanWhenNoAuthorizedOffer() {
        val offers = listOf(
            PlayOfferSelector.OfferCandidate(offerId = "offer_20off_m1", offerToken = "tok_promo_20", hasPaidPhase = true),
            PlayOfferSelector.OfferCandidate(offerId = "offer_trial_14d", offerToken = "tok_trial", hasPaidPhase = false),
            PlayOfferSelector.OfferCandidate(offerId = null, offerToken = "tok_base", hasPaidPhase = true)
        )
        val picked = PlayOfferSelector.selectOffer(offers, authorizedOfferId = null)
        assertNotNull(picked)
        assertEquals("tok_base", picked!!.offerToken)
        assertNull(picked.offerId)
    }

    @Test
    fun playOfferSelectorPicksAuthorizedOfferWhenExplicitlyAllowed() {
        val offers = listOf(
            PlayOfferSelector.OfferCandidate(offerId = "offer_15off_m1", offerToken = "tok_promo_15", hasPaidPhase = true),
            PlayOfferSelector.OfferCandidate(offerId = "offer_20off_m1", offerToken = "tok_promo_20", hasPaidPhase = true),
            PlayOfferSelector.OfferCandidate(offerId = null, offerToken = "tok_base", hasPaidPhase = true)
        )
        val picked = PlayOfferSelector.selectOffer(offers, authorizedOfferId = "offer_20off_m1")
        assertEquals("tok_promo_20", picked?.offerToken)

        // Se a oferta autorizada nao vier da Play, cai para o plano base (nunca outra promo aleatoria)
        val fallback = PlayOfferSelector.selectOffer(offers, authorizedOfferId = "offer_inexistente")
        assertEquals("tok_base", fallback?.offerToken)
    }

    @Test
    fun playOfferSelectorFallbackWhenNoNullOfferIdExists() {
        val promoOnly = listOf(
            PlayOfferSelector.OfferCandidate(offerId = "free_only", offerToken = "tok_free", hasPaidPhase = false),
            PlayOfferSelector.OfferCandidate(offerId = "paid_only", offerToken = "tok_paid", hasPaidPhase = true)
        )
        assertEquals("tok_paid", PlayOfferSelector.selectOffer(promoOnly, null)?.offerToken)
        assertNull(PlayOfferSelector.selectOffer(emptyList(), null))
    }

    // --------------------------------------------------------- ReferralApi JSON Parsing

    @Test
    fun parseReferralDashboardHandlesFullPayloadAndNullFields() {
        val json = JSONObject(
            """
            {
              "ok": true,
              "code": "RUAN42",
              "playShareUrl": "https://play.google.com/store/apps/details?id=com.ligeirinho.filtrocorridas&referrer=utm_source%3Dref%26utm_content%3DRUAN42",
              "commissionPct": 30,
              "friendBonusDays": 3,
              "minPayoutCents": 2500,
              "holdDaysPlayPix": 15,
              "holdDaysCard": 30,
              "canClaimReferralCode": true,
              "referredByCode": null,
              "wallet": {
                "availableCents": 1794,
                "pendingCents": 897,
                "paidCents": 2500,
                "daysClaimed": 15,
                "openPayoutId": null
              },
              "daysOptions": [
                {"id":"pro_15","label":"+15 dias Profissional","days":15,"plan":"plano_pro","costCents":897},
                {"id":"ess_15","label":"+15 dias Essencial","days":15,"plan":"plano_mensal","costCents":447}
              ],
              "stats": {"signups": 12, "paid": 4, "proCount": 3, "conversionPct": 33},
              "referrals": [
                {"id":"r1","buyerLabel":"Carlos M.","status":"available","plan":"plano_pro","commissionCents":897,"createdAt":1765000000000,"paidAt":1765100000000}
              ],
              "payouts": [
                {"id":"p1","amountCents":2500,"pixType":"cpf","pixKeyMasked":"***.456.***-**","status":"paid","requestedAt":1765200000000,"resolvedAt":1765300000000,"receiptRef":"E2E123"}
              ]
            }
            """.trimIndent()
        )
        val d = ReferralApi.parseReferralDashboard(json)
        assertEquals("RUAN42", d.code)
        assertEquals(30, d.commissionPct)
        assertEquals(3, d.friendBonusDays)
        assertEquals(2500, d.minPayoutCents)
        assertTrue(d.canClaimReferralCode)
        assertNull("referredByCode null nao pode virar texto 'null'", d.referredByCode)
        assertNull("openPayoutId null nao pode virar texto 'null'", d.wallet.openPayoutId)
        assertEquals(1794, d.wallet.availableCents)
        assertEquals(897, d.wallet.pendingCents)
        assertEquals(15, d.wallet.daysClaimed)
        assertEquals(2, d.daysOptions.size)
        assertEquals(PlanProducts.PRODUCT_PRO, d.daysOptions[0].plan)
        assertEquals(12, d.stats.signups)
        assertEquals(4, d.stats.paid)
        assertEquals(3, d.stats.proCount)
        assertEquals(33, d.stats.conversionPct)
        assertEquals(1, d.referrals.size)
        assertEquals("Carlos M.", d.referrals[0].buyerLabel)
        assertEquals(897, d.referrals[0].commissionCents)
        assertEquals(1, d.payouts.size)
        assertEquals("paid", d.payouts[0].status)
        assertEquals("E2E123", d.payouts[0].receiptRef)
    }

    @Test
    fun parseMpCouponPreviewAndCommunityJson() {
        val previewJson = JSONObject(
            """
            {
              "ok": true,
              "code": "YOUTUBE20",
              "discountPct": 20,
              "originalAmount": 29.90,
              "discountAmount": 5.98,
              "finalAmount": 23.92,
              "label": "20% OFF no 1º mês",
              "allowReferralStack": false,
              "productId": "plano_pro"
            }
            """.trimIndent()
        )
        val p = ReferralApi.parseMpCouponPreview(previewJson)
        assertEquals("YOUTUBE20", p.code)
        assertEquals(20, p.discountPct)
        assertEquals(29.90, p.originalAmount, 0.001)
        assertEquals(23.92, p.finalAmount, 0.001)
        assertFalse(p.allowReferralStack)

        val communityJson = JSONObject(
            """
            {
              "ok": true,
              "whatsappUrl": "https://chat.whatsapp.com/abc123",
              "whatsappMembers": "210 motoristas",
              "telegramUrl": "",
              "supportUrl": "https://wa.me/5521999999999",
              "notices": [
                {"id":"n1","title":"Aviso normal","body":"Texto 1","date":"08/12/2026","pinned":false,"createdAt":1000},
                {"id":"n2","title":"Aviso fixado","body":"Texto 2","date":"10/12/2026","pinned":true,"createdAt":500}
              ]
            }
            """.trimIndent()
        )
        val c = ReferralApi.parseCommunityData(communityJson)
        assertEquals("https://chat.whatsapp.com/abc123", c.whatsappUrl)
        assertEquals("210 motoristas", c.whatsappMembers)
        assertEquals("", c.telegramUrl)
        assertEquals(2, c.notices.size)
        assertTrue("Aviso fixado vem primeiro", c.notices[0].pinned)
        assertEquals("Aviso fixado", c.notices[0].title)
    }

    @Test
    fun shareMessageAndMoneyParsing() {
        val msg = AccountDialogs.buildReferralShareMessage("com.ligeirinho.filtrocorridas", "ruan42")
        assertTrue(msg.contains("referrer=utm_source%3Dref%26utm_content%3DRUAN42"))
        assertTrue(msg.contains("Código: RUAN42 — ganhe +3 dias extras no teste!"))

        assertEquals(2500, parseMoneyInputToCents("25,00"))
        assertEquals(2990, parseMoneyInputToCents("R$ 29,90"))
        assertEquals(10000, parseMoneyInputToCents("100"))
        assertEquals(125050, parseMoneyInputToCents("1.250,50"))
        assertNull(parseMoneyInputToCents("0"))
        assertNull(parseMoneyInputToCents("-10"))
        assertNull(parseMoneyInputToCents("abc"))
    }
}
