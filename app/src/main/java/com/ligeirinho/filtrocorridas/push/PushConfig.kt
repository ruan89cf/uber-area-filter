package com.ligeirinho.filtrocorridas.push

import java.util.Locale

/**
 * Configuracao, constantes e parser puro de notificacoes push (FCM).
 * Sem dependencia de Android framework para facilitar testes unitarios rapidos e deterministicos.
 */
object PushConfig {

    const val CHANNEL_ID = "ligeirinho_avisos"
    const val CHANNEL_NAME = "Avisos e novidades"
    const val CHANNEL_DESCRIPTION = "Avisos oficiais e novidades do Ligeirinho"
    const val TOPIC_ALL_USERS = "all_users"

    const val EXTRA_PUSH_ACTION = "ligeirinho_push_action"
    const val EXTRA_PUSH_ID = "ligeirinho_push_id"

    const val ACTION_OPEN_APP = "open_app"
    const val ACTION_COMMUNITY = "community"
    const val ACTION_REFERRAL = "referral"
    const val ACTION_PLANS = "plans"

    const val MIN_TOKEN_LENGTH = 20
    const val MAX_TOKEN_LENGTH = 4096

    val ALLOWED_ACTIONS: Set<String> = setOf(
        ACTION_OPEN_APP,
        ACTION_COMMUNITY,
        ACTION_REFERRAL,
        ACTION_PLANS
    )

    private const val MAX_TITLE_LENGTH = 120
    private const val MAX_BODY_LENGTH = 500

    private val DISALLOWED_URL_SEGMENTS = listOf(
        "/conta",
        "mercadopago",
        "mpago",
        "pix",
        "checkout",
        "pagseguro",
        "pagarme",
        "stripe.com"
    )

    data class PushMessage(
        val pushId: String,
        val title: String,
        val body: String,
        val action: String,
        val url: String? = null
    )

    /**
     * Valida e normaliza um payload FCM (combinando `data` + `notification`).
     * Devolve `null` quando titulo ou mensagem estiverem ausentes/em branco.
     */
    fun parsePushPayload(
        data: Map<String, String>,
        notifTitle: String?,
        notifBody: String?
    ): PushMessage? {
        val title = notifTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: data["title"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val body = notifBody?.trim()?.takeIf { it.isNotEmpty() }
            ?: data["body"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null

        val safeTitle = title.take(MAX_TITLE_LENGTH)
        val safeBody = body.take(MAX_BODY_LENGTH)
        val action = normalizeAction(data["action"])
        val pushId = data["pushId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${safeTitle.hashCode()}_${safeBody.hashCode()}"
        val url = sanitizeUrl(data["url"])

        return PushMessage(
            pushId = pushId,
            title = safeTitle,
            body = safeBody,
            action = action,
            url = url
        )
    }

    /** Mapeia qualquer acao desconhecida/vazia com seguranca para [ACTION_OPEN_APP]. */
    fun normalizeAction(raw: String?): String {
        val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (clean in ALLOWED_ACTIONS) clean else ACTION_OPEN_APP
    }

    /**
     * Resolve a acao de navegacao a partir dos extras da Intent:
     * - [extraPushAction]: preenchido pelo PendingIntent local (push recebido em primeiro plano)
     * - [rawDataAction]: preenchido diretamente pelo SDK do FCM quando o usuario toca numa
     *   notificacao exibida pelo sistema com o app em segundo plano.
     * Devolve `null` em aberturas normais do app (sem extra de push).
     */
    fun resolveIntentAction(extraPushAction: String?, rawDataAction: String?): String? {
        val raw = extraPushAction?.trim()?.takeIf { it.isNotEmpty() }
            ?: rawDataAction?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        return normalizeAction(raw)
    }

    /**
     * Aceita apenas URLs HTTPS bem formadas e remove qualquer link inseguro ou proibido na Google Play
     * (esquemas nao-HTTPS, userinfo `@`, `/conta`, Pix, Mercado Pago, checkout externo).
     */
    fun sanitizeUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("https://")) return null

        val afterScheme = trimmed.substring("https://".length)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty() || authority.contains('@')) return null
        val host = authority.substringBefore(':')
        if (host.isEmpty() || !host.contains('.') || host.startsWith('.') || host.endsWith('.')) return null

        if (DISALLOWED_URL_SEGMENTS.any { lower.contains(it) }) return null
        return trimmed
    }

    /** Valida formato basico do token FCM antes de registrar no servidor. */
    fun isValidToken(token: String?): Boolean {
        val t = token?.trim().orEmpty()
        return t.length in MIN_TOKEN_LENGTH..MAX_TOKEN_LENGTH && t.none { it.isWhitespace() }
    }

    /** ID positivo deterministico para notificacoes Android a partir do `pushId`. */
    fun notificationId(pushId: String): Int {
        val h = pushId.hashCode() and 0x7fffffff
        return if (h == 0) 1001 else 1000 + (h % 900_000)
    }
}
