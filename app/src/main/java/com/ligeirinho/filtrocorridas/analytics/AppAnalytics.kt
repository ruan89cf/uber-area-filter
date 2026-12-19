package com.ligeirinho.filtrocorridas.analytics

import android.content.Context
import android.os.Bundle
import com.google.firebase.analytics.FirebaseAnalytics
import com.ligeirinho.filtrocorridas.BuildConfig

/**
 * Wrapper leve, fail-safe e sem PII para eventos de conversao no Firebase Analytics / Google Ads.
 *
 * Marcos registrados:
 *  - `sign_up` (padrao Firebase, 1x por instalacao): cadastro/primeiro acesso de conta nova
 *  - `login` (padrao Firebase): login concluido (`method` = google | email | code)
 *  - `start_trial` (conversao recomendada Google Ads, 1x por instalacao): inicio/ativacao do teste gratis
 *  - `filter_activated` (custom, 1x por instalacao): motorista ligou a Acessibilidade do filtro pela 1a vez
 *
 * Nunca envia PII (e-mail, nome, telefone ou ID de usuario) em nenhum parametro.
 */
object AppAnalytics {

    const val EVENT_SIGN_UP = FirebaseAnalytics.Event.SIGN_UP          // "sign_up"
    const val EVENT_LOGIN = FirebaseAnalytics.Event.LOGIN              // "login"
    const val EVENT_START_TRIAL = "start_trial"
    const val EVENT_FILTER_ACTIVATED = "filter_activated"
    // Marcos por instalação. O clique no plano não comprova pagamento.
    enum class Milestone(val event: String) {
        FIRST_OFFER("first_offer_evaluated"),
        PLANS_VIEWED("plans_viewed"),
        SUBSCRIBE_TAPPED("subscribe_tapped")
    }

    const val METHOD_GOOGLE = "google"
    const val METHOD_EMAIL = "email"
    const val METHOD_CODE = "code"

    private const val PREFS_NAME = "ligeirinho_analytics_milestones"
    private const val KEY_SIGN_UP = "milestone_sign_up_logged"
    private const val KEY_START_TRIAL = "milestone_start_trial_logged"
    private const val KEY_FILTER_ACTIVATED = "milestone_filter_activated_logged"

    private val ALLOWED_METHODS = setOf(METHOD_GOOGLE, METHOD_EMAIL, METHOD_CODE)

    internal interface DedupStore {
        fun markOnce(key: String): Boolean
    }

    internal interface EventSink {
        fun log(eventName: String, params: Map<String, Any>)
    }

    internal class Engine(
        private val store: DedupStore,
        private val sink: EventSink,
        private val dist: String
    ) {
        fun logSignUpOnce(method: String): Boolean {
            val safeMethod = sanitizeMethod(method)
            if (!store.markOnce(KEY_SIGN_UP)) return false
            sink.log(EVENT_SIGN_UP, mapOf("method" to safeMethod, "dist" to dist))
            return true
        }

        fun logLogin(method: String) {
            val safeMethod = sanitizeMethod(method)
            sink.log(EVENT_LOGIN, mapOf("method" to safeMethod, "dist" to dist))
        }

        fun logStartTrialOnce(method: String? = null, trialDays: Int = 0): Boolean {
            if (!store.markOnce(KEY_START_TRIAL)) return false
            val params = LinkedHashMap<String, Any>()
            params["dist"] = dist
            if (!method.isNullOrBlank()) params["method"] = sanitizeMethod(method)
            if (trialDays > 0) params["trial_days"] = trialDays.coerceAtMost(365)
            sink.log(EVENT_START_TRIAL, params)
            return true
        }

        fun logFilterActivatedOnce(): Boolean {
            if (!store.markOnce(KEY_FILTER_ACTIVATED)) return false
            sink.log(EVENT_FILTER_ACTIVATED, mapOf("dist" to dist))
            return true
        }

        fun logOnce(milestone: Milestone): Boolean {
            if (!store.markOnce("milestone_${milestone.event}_logged")) return false
            sink.log(milestone.event, mapOf("dist" to dist))
            return true
        }

        /**
         * Registra os marcos de uma autenticacao bem-sucedida sem duplicar conversoes.
         */
        fun onAuthSuccess(method: String, isNewAccount: Boolean, trialActive: Boolean, trialDays: Int = 0) {
            if (isNewAccount) {
                logSignUpOnce(method)
            }
            logLogin(method)
            if (trialActive) {
                logStartTrialOnce(method = method, trialDays = trialDays)
            }
        }
    }

    private fun sanitizeMethod(raw: String): String {
        val clean = raw.trim().lowercase()
        return if (clean in ALLOWED_METHODS) clean else METHOD_EMAIL
    }

    private fun androidEngine(context: Context): Engine {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val store = object : DedupStore {
            override fun markOnce(key: String): Boolean {
                synchronized(AppAnalytics) {
                    if (prefs.getBoolean(key, false)) return false
                    prefs.edit().putBoolean(key, true).apply()
                    return true
                }
            }
        }
        val sink = object : EventSink {
            override fun log(eventName: String, params: Map<String, Any>) {
                runCatching {
                    val fa = FirebaseAnalytics.getInstance(app)
                    val bundle = Bundle()
                    for ((k, v) in params) {
                        when (v) {
                            is String -> bundle.putString(k, v)
                            is Int -> bundle.putLong(k, v.toLong())
                            is Long -> bundle.putLong(k, v)
                            is Double -> bundle.putDouble(k, v)
                        }
                    }
                    fa.logEvent(eventName, bundle)
                }
            }
        }
        val dist = if (BuildConfig.IS_PLAY) "play" else "sideload"
        return Engine(store, sink, dist)
    }

    fun onAuthSuccess(
        context: Context,
        method: String,
        isNewAccount: Boolean,
        trialActive: Boolean,
        trialDays: Int = 0
    ) {
        runCatching { androidEngine(context).onAuthSuccess(method, isNewAccount, trialActive, trialDays) }
    }

    fun logStartTrialOnce(context: Context, method: String? = null, trialDays: Int = 0) {
        runCatching { androidEngine(context).logStartTrialOnce(method, trialDays) }
    }

    fun logFilterActivatedOnce(context: Context) {
        runCatching { androidEngine(context).logFilterActivatedOnce() }
    }

    fun logOnce(context: Context, milestone: Milestone) {
        runCatching { androidEngine(context).logOnce(milestone) }
    }
}
