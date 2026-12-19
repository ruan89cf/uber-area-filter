package com.ligeirinho.filtrocorridas.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.ligeirinho.filtrocorridas.BuildConfig
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.account.AccountGate
import com.ligeirinho.filtrocorridas.account.PlanProducts
import com.ligeirinho.filtrocorridas.account.ReferralApi
import com.ligeirinho.filtrocorridas.account.ReferralPrefs
import com.ligeirinho.filtrocorridas.util.PT_BR
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

// Sub-paginas V9 de Ajustes:
// 1) Indique e ganhe (tier unico igual para todos os motoristas; flavor play mostra APENAS dias gratis,
//    com ZERO mencao a Pix/saque; flavor sideload oferece Trocar por dias gratis + Sacar no Pix).
// 2) Comunidade Ligeirinho (grupos oficiais + suporte direto + mural de avisos do servidor).

private fun centsBr(cents: Int): String = moneyBr(cents / 100.0)

private fun fmtDateBr(tsMs: Long): String {
    if (tsMs <= 0L) return ""
    return SimpleDateFormat("dd/MM/yyyy", PT_BR).format(Date(tsMs))
}

internal fun parseMoneyInputToCents(raw: String): Int? {
    val clean = raw.trim()
        .replace("R$", "", ignoreCase = true)
        .replace(" ", "")
        .replace(".", "")
        .replace(',', '.')
    val value = clean.toDoubleOrNull() ?: return null
    if (value.isNaN() || value.isInfinite() || value <= 0.0) return null
    return (value * 100.0).roundToInt()
}

private fun planDisplayName(plan: String?): String = when (plan?.lowercase(Locale.ROOT)) {
    PlanProducts.PRODUCT_PRO, "plano_profissional" -> "Profissional"
    PlanProducts.PRODUCT_MONTHLY -> "Essencial"
    PlanProducts.PRODUCT_QUARTERLY -> "Trimestral"
    PlanProducts.PRODUCT_DAILY -> "Diário"
    else -> "Em teste"
}

// ------------------------------------------------------------------ carregamento

internal fun MainActivity.refreshV7Referral(force: Boolean = false) {
    if (v7.referralLoading) return
    if (!force && v7.referralData != null) return
    v7.referralLoading = true
    v7.referralError = null
    scheduleV7Render()
    lifecycleScope.launch {
        val res = ReferralApi.fetchReferralMe(this@refreshV7Referral)
        if (isFinishing || isDestroyed) return@launch
        v7.referralLoading = false
        if (res.ok && res.data != null) {
            v7.referralData = res.data
            v7.referralError = null
        } else {
            v7.referralError = res.message.ifBlank { "Não foi possível carregar agora." }
        }
        scheduleV7Render()
    }
}

internal fun MainActivity.refreshV7Community(force: Boolean = false) {
    if (v7.communityLoading) return
    if (!force && v7.communityData != null) return
    v7.communityLoading = true
    v7.communityError = null
    scheduleV7Render()
    lifecycleScope.launch {
        val res = ReferralApi.fetchCommunity(this@refreshV7Community)
        if (isFinishing || isDestroyed) return@launch
        v7.communityLoading = false
        if (res.ok && res.data != null) {
            v7.communityData = res.data
            v7.communityError = null
        } else {
            v7.communityError = res.message.ifBlank { "Não foi possível carregar a comunidade agora." }
        }
        scheduleV7Render()
    }
}

// --------------------------------------------------------------- Indique e ganhe

internal fun MainActivity.referralSubParts(v: V7): List<View?> {
    val d = v7.referralData
    if (d == null) {
        if (!v7.referralLoading && v7.referralError == null) {
            refreshV7Referral(force = false)
        }
        if (v7.referralLoading) {
            return listOf(
                v.card().apply {
                    setPadding(v.dp(18), v.dp(22), v.dp(18), v.dp(22))
                    addView(v.tv("Carregando seu painel de indicações…", 15f, 700, v.cText, gravity = Gravity.CENTER))
                    addView(
                        v.tv("Buscando seu código pessoal, créditos e convidados.", 12.5f, 400, v.cMuted, line = 1.4f, gravity = Gravity.CENTER),
                        v.lp(top = v.dp(4))
                    )
                }
            )
        }
        val err = v7.referralError ?: "Conecte-se à internet para ver seu código e suas indicações."
        return listOf(
            v.card().apply {
                setPadding(v.dp(18), v.dp(18), v.dp(18), v.dp(18))
                addView(v.tv("Sem conexão com o servidor", 15.5f, 800, v.cText))
                addView(v.tv(err, 13f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(4)))
                addView(
                    v.button("Tentar novamente", V7.Btn.PRIMARY, iconRes = R.drawable.v7_ic_refresh) {
                        refreshV7Referral(force = true)
                    },
                    v.lp(top = v.dp(14))
                )
            }
        )
    }

    val parts = mutableListOf<View?>()
    val w = d.wallet

    // 1) Hero de saldo (Disponivel, Em analise, Dias ganhos, Assinantes Pro)
    val heroCard = v.card().apply {
        val top = v.vbox().apply {
            setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(14))
            val headRow = v.hbox().apply {
                addView(
                    v.tv(
                        if (BuildConfig.IS_PLAY) "SALDO PARA DIAS GRÁTIS" else "SEU SALDO",
                        11.5f, 800, v.cMuted, letter = 0.06f
                    ),
                    v.lp(0, WRAP_CONTENT, 1f)
                )
                if (v7.referralLoading) {
                    addView(v.badge("Atualizando…", V7.Tone.PRI))
                } else {
                    addView(v.badge("+${d.friendBonusDays}d pro amigo", V7.Tone.OK, R.drawable.v7_ic_gift, 12f))
                }
            }
            addView(headRow)
            addView(
                v.tv(centsBr(w.availableCents), 30f, 800, v.cOk, tnum = true, letter = -0.02f),
                v.lp(top = v.dp(6))
            )
            val ruleText = if (BuildConfig.IS_PLAY) {
                "Seu amigo ganha +${d.friendBonusDays} dias extras no teste grátis. Quando ele assinar, você acumula créditos para trocar por dias grátis no app."
            } else {
                "Seu amigo ganha +${d.friendBonusDays} dias extras no teste grátis. Na 1ª assinatura paga dele, você ganha ${d.commissionPct}% — troque por dias grátis ou saque via Pix a partir de ${centsBr(d.minPayoutCents)}."
            }
            addView(v.tv(ruleText, 12.5f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(6)))
        }
        addView(top)
        addView(v.divider())

        // Grade 2x2 de resumo
        fun metricCell(label: String, value: String, color: Int): View = v.vbox().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(v.dp(8), v.dp(11), v.dp(8), v.dp(11))
            addView(v.tv(label, 11f, 800, v.cMuted, letter = 0.05f, gravity = Gravity.CENTER, maxLines = 1))
            addView(v.tv(value, 14.5f, 800, color, tnum = true, gravity = Gravity.CENTER, maxLines = 1), v.lp(WRAP_CONTENT, WRAP_CONTENT, top = v.dp(3)))
        }
        val row1 = v.hbox(center = false).apply {
            setBackgroundColor(v.cElev)
            addView(metricCell("DISPONÍVEL", centsBr(w.availableCents), v.cOk), v.lp(0, WRAP_CONTENT, 1f))
            addView(View(context).apply { setBackgroundColor(v.cBorder) }, v.lp(v.dp(1), MATCH_PARENT))
            addView(metricCell("EM ANÁLISE", centsBr(w.pendingCents), v.cWarn), v.lp(0, WRAP_CONTENT, 1f))
        }
        val row2 = v.hbox(center = false).apply {
            setBackgroundColor(v.cElev)
            addView(metricCell("DIAS GANHOS", "${w.daysClaimed} d", v.cPrimary), v.lp(0, WRAP_CONTENT, 1f))
            addView(View(context).apply { setBackgroundColor(v.cBorder) }, v.lp(v.dp(1), MATCH_PARENT))
            addView(metricCell("ASSINANTES PRO", "${d.stats.proCount}", v.cText), v.lp(0, WRAP_CONTENT, 1f))
        }
        addView(row1)
        addView(v.divider())
        addView(row2)
    }
    parts += heroCard

    // 2) Acoes principais: Trocar por dias gratis (+ Sacar no Pix SOMENTE no sideload!)
    val actionCard = v.card().apply {
        setPadding(v.dp(16), v.dp(14), v.dp(16), v.dp(16))
        addView(v.tv("Usar saldo", 14.5f, 800, v.cText))
        val holdInfo = if (BuildConfig.IS_PLAY) {
            "Os créditos entram em análise por ${d.holdDaysPlayPix} dias após a assinatura do convidado e depois ficam livres para troca."
        } else {
            "Carência anti-estorno: ${d.holdDaysPlayPix} dias (Google Play / Pix) ou ${d.holdDaysCard} dias (cartão)."
        }
        addView(v.tv(holdInfo, 12f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(3)))

        if (BuildConfig.IS_PLAY) {
            addView(
                v.button("Trocar por dias grátis", V7.Btn.PRIMARY, iconRes = R.drawable.v7_ic_gift) {
                    openClaimDaysSheet(d)
                },
                v.lp(top = v.dp(12))
            )
        } else {
            val btns = v.hbox().apply {
                addView(
                    v.button("Trocar por dias", V7.Btn.PRIMARY, iconRes = R.drawable.v7_ic_gift) {
                        openClaimDaysSheet(d)
                    },
                    v.lp(0, WRAP_CONTENT, 1f)
                )
                addView(
                    v.button("Sacar no Pix", V7.Btn.TONAL, iconRes = R.drawable.v7_ic_wallet) {
                        openPixPayoutSheet(d)
                    },
                    v.lp(0, WRAP_CONTENT, 1f, start = v.dp(8))
                )
            }
            addView(btns, v.lp(top = v.dp(12)))
            if (!w.openPayoutId.isNullOrBlank()) {
                addView(
                    v.note("Você já tem um pedido de saque em andamento. Aguarde a conclusão para pedir outro.", R.drawable.v7_ic_clock),
                    v.lp(top = v.dp(10))
                )
            }
        }
    }
    parts += actionCard

    // 3) Codigo pessoal + Copiar + Compartilhar WhatsApp
    val codeDisplay = d.code.ifBlank { ReferralPrefs.cachedMyCode(this).orEmpty() }
    val codeCard = v.card().apply {
        setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
        addView(v.tv("SEU CÓDIGO PESSOAL", 11.5f, 800, v.cMuted, letter = 0.06f))
        val codeBox = v.hbox().apply {
            setPadding(v.dp(14), v.dp(12), v.dp(14), v.dp(12))
            background = v.shape(v.cPrimarySoft, 14f, v.cPrimaryBorder)
            addView(
                v.tv(codeDisplay.ifBlank { "—" }, 21f, 800, v.cPrimary, tnum = true, letter = 0.12f, maxLines = 1),
                v.lp(0, WRAP_CONTENT, 1f)
            )
            addView(v.badge("Copiar", V7.Tone.PRI, R.drawable.v7_ic_copy, 13f))
            v.pressable(this, 14f) { copyReferralCode(codeDisplay) }
        }
        addView(codeBox, v.lp(top = v.dp(10)))

        val shareBtns = v.hbox().apply {
            addView(
                v.button("Copiar código", V7.Btn.GHOST, small = true, iconRes = R.drawable.v7_ic_copy) {
                    copyReferralCode(codeDisplay)
                },
                v.lp(0, WRAP_CONTENT, 1f)
            )
            addView(
                v.button("WhatsApp", V7.Btn.PRIMARY, small = true, iconRes = R.drawable.v7_ic_share) {
                    AccountDialogs.shareReferralText(
                        this@referralSubParts,
                        codeOverride = codeDisplay,
                        playUrlOverride = d.playShareUrl,
                        preferWhatsApp = true
                    )
                },
                v.lp(0, WRAP_CONTENT, 1f, start = v.dp(8))
            )
        }
        addView(shareBtns, v.lp(top = v.dp(10)))
        addView(
            v.button("Compartilhar link completo", V7.Btn.TONAL, small = true, iconRes = R.drawable.v7_ic_link) {
                AccountDialogs.shareReferralText(
                    this@referralSubParts,
                    codeOverride = codeDisplay,
                    playUrlOverride = d.playShareUrl,
                    preferWhatsApp = false
                )
            },
            v.lp(top = v.dp(8))
        )
    }
    parts += v.section("Convide amigos", null, codeCard)

    // 4) Caixa opcional para novos usuarios inserirem o codigo de quem convidou
    if (d.canClaimReferralCode) {
        val claimCard = v.card().apply {
            setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(16))
            addView(v.tv("Recebeu código de um amigo?", 15f, 800, v.cText))
            addView(
                v.tv("Digite o código de quem indicou você para ganhar +${d.friendBonusDays} dias extras no teste.", 12.5f, 400, v.cMuted, line = 1.4f),
                v.lp(top = v.dp(3))
            )
            val input = v.field(v7.referralClaimInput, "Ex.: RUAN42") { v7.referralClaimInput = it }.apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            addView(input, v.lp(top = v.dp(10)))
            addView(
                v.button(
                    if (v7.referralClaimBusy) "Aplicando…" else "Aplicar código",
                    V7.Btn.TONAL,
                    enabled = !v7.referralClaimBusy
                ) {
                    val typed = v7.referralClaimInput.trim()
                    if (typed.isEmpty()) {
                        v7Toast("Digite o código de indicação", warn = true)
                        return@button
                    }
                    v7.referralClaimBusy = true
                    scheduleV7Render()
                    lifecycleScope.launch {
                        val res = ReferralApi.claimReferralCode(this@referralSubParts, typed)
                        if (isFinishing || isDestroyed) return@launch
                        v7.referralClaimBusy = false
                        if (res.ok) {
                            v7.referralClaimInput = ""
                            v7Toast(res.message)
                            refreshV7Referral(force = true)
                        } else {
                            v7Toast(res.message, warn = true)
                            scheduleV7Render()
                        }
                    }
                },
                v.lp(top = v.dp(10))
            )
        }
        parts += claimCard
    } else if (!d.referredByCode.isNullOrBlank()) {
        parts += v.note("Você entrou com o código de indicação ${d.referredByCode}.", R.drawable.v7_ic_check)
    }

    // 5) Desempenho (signups, paid, conversionPct)
    val kpiCard = v.card().apply {
        val strip = v.hbox(center = false)
        listOf(
            Triple("CADASTROS", d.stats.signups.toString(), v.cText),
            Triple("ASSINANTES", d.stats.paid.toString(), v.cOk),
            Triple("CONVERSÃO", "${d.stats.conversionPct}%", v.cPrimary)
        ).forEachIndexed { idx, (label, value, color) ->
            if (idx > 0) strip.addView(View(context).apply { setBackgroundColor(v.cBorder) }, v.lp(v.dp(1), MATCH_PARENT))
            strip.addView(v.vbox().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(v.dp(8), v.dp(14), v.dp(8), v.dp(14))
                addView(v.tv(label, 11f, 800, v.cMuted, letter = 0.05f, gravity = Gravity.CENTER, maxLines = 1))
                addView(v.tv(value, 18f, 800, color, tnum = true, gravity = Gravity.CENTER, maxLines = 1), v.lp(WRAP_CONTENT, WRAP_CONTENT, top = v.dp(4)))
            }, v.lp(0, WRAP_CONTENT, 1f))
        }
        addView(strip)
    }
    parts += v.section("Desempenho", null, kpiCard)

    // 6) Lista de indicacoes
    val refListView: View = if (d.referrals.isEmpty()) {
        v.note("Nenhuma indicação registrada ainda. Compartilhe seu código com outros motoristas!", R.drawable.v7_ic_gift)
    } else {
        v.card().apply {
            with(v) {
                rows(*d.referrals.map { item ->
                    val (statusLbl, statusTone) = referralStatusBadge(item.status)
                    val planTxt = planDisplayName(item.plan)
                    val dateTxt = fmtDateBr(item.paidAt ?: item.createdAt)
                    val subTxt = listOf(planTxt, dateTxt).filter { it.isNotBlank() }.joinToString(" · ")
                    val trailing = v.vbox().apply {
                        gravity = Gravity.END
                        addView(v.badge(statusLbl, statusTone))
                        if (item.commissionCents > 0) {
                            addView(
                                v.tv("+${centsBr(item.commissionCents)}", 12.5f, 800, v.cOk, tnum = true),
                                v.lp(WRAP_CONTENT, WRAP_CONTENT, top = v.dp(4))
                            )
                        }
                    }
                    v.row(item.buyerLabel, subTxt, trailing)
                }.toTypedArray())
            }
        }
    }
    parts += v.section("Suas indicações", null, refListView)

    // 7) Historico de saques (ESTRITAMENTE BLOQUEADO NA PLAY STORE)
    if (!BuildConfig.IS_PLAY) {
        val payoutsView: View = if (d.payouts.isEmpty()) {
            v.note("Seus pedidos de saque via Pix aparecerão aqui quando você solicitar.", R.drawable.v7_ic_wallet)
        } else {
            v.card().apply {
                with(v) {
                    rows(*d.payouts.map { p ->
                        val (stLabel, stTone) = payoutStatusBadge(p.status)
                        val meta = buildList {
                            if (p.pixKeyMasked.isNotBlank()) add(p.pixKeyMasked)
                            val dt = fmtDateBr(p.resolvedAt ?: p.requestedAt)
                            if (dt.isNotBlank()) add(dt)
                            if (p.receiptRef.isNotBlank()) add("Comp.: ${p.receiptRef}")
                            else if (p.note.isNotBlank()) add(p.note)
                        }.joinToString(" · ")
                        v.row(
                            title = centsBr(p.amountCents),
                            sub = meta.ifBlank { "Saque via Pix" },
                            trailing = v.badge(stLabel, stTone)
                        )
                    }.toTypedArray())
                }
            }
        }
        parts += v.section("Histórico de saques", null, payoutsView)
    }

    return parts
}

private fun referralStatusBadge(status: String): Pair<String, V7.Tone> = when (status.lowercase(Locale.ROOT)) {
    "available", "paid", "matured" -> "Liberado" to V7.Tone.OK
    "pending_hold", "hold", "pending" -> "Em análise" to V7.Tone.WARN
    "clawed_back", "refunded", "revoked" -> "Estornado" to V7.Tone.BAD
    "signup", "trial" -> "Em teste" to V7.Tone.PRI
    else -> status.ifBlank { "Registrado" } to V7.Tone.MUT
}

private fun payoutStatusBadge(status: String): Pair<String, V7.Tone> = when (status.lowercase(Locale.ROOT)) {
    "paid", "completed", "approved" -> "Pago" to V7.Tone.OK
    "requested", "pending", "processing" -> "Em análise" to V7.Tone.WARN
    "rejected", "cancelled", "failed" -> "Recusado" to V7.Tone.BAD
    else -> status.ifBlank { "Enviado" } to V7.Tone.MUT
}

private fun MainActivity.copyReferralCode(code: String) {
    if (code.isBlank()) {
        v7Toast("Código ainda indisponível", warn = true)
        return
    }
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText("Código Ligeirinho", code))
    v7Toast("Código $code copiado!")
}

// -------------------------------------------------- sheet: trocar por dias gratis

private fun MainActivity.openClaimDaysSheet(d: ReferralApi.ReferralDashboard) {
    val options = d.daysOptions.ifEmpty {
        listOf(
            ReferralApi.ReferralDaysOption("pro_15", "+15 dias Profissional", 15, PlanProducts.PRODUCT_PRO, 897),
            ReferralApi.ReferralDaysOption("ess_15", "+15 dias Essencial", 15, PlanProducts.PRODUCT_MONTHLY, 447),
            ReferralApi.ReferralDaysOption("pro_7", "+7 dias Profissional", 7, PlanProducts.PRODUCT_PRO, 447)
        )
    }
    var busyOptionId: String? = null
    V7Sheet(this) { c ->
        title(
            c,
            "Trocar por dias grátis",
            "Saldo disponível: ${centsBr(d.wallet.availableCents)}. Os dias entram na hora na sua assinatura."
        )
        val card = v.card()
        with(v) {
            card.rows(*options.map { opt ->
                val canAfford = d.wallet.availableCents >= opt.costCents
                val isBusy = busyOptionId == opt.id
                val sub = if (canAfford) {
                    "Usa ${centsBr(opt.costCents)} do seu saldo"
                } else {
                    "Precisa de ${centsBr(opt.costCents)} (faltam ${centsBr(opt.costCents - d.wallet.availableCents)})"
                }
                val btn = v.button(
                    text = if (isBusy) "Ativando…" else "Trocar",
                    kind = if (canAfford) V7.Btn.PRIMARY else V7.Btn.GHOST,
                    small = true,
                    enabled = canAfford && busyOptionId == null
                ) {
                    busyOptionId = opt.id
                    render()
                    lifecycleScope.launch {
                        val res = ReferralApi.claimReferralDays(this@openClaimDaysSheet, opt.id)
                        if (isFinishing || isDestroyed) return@launch
                        if (res.ok) {
                            close()
                            v7Toast(res.message)
                            refreshV7Referral(force = true)
                            scheduleV7Render()
                        } else {
                            busyOptionId = null
                            render()
                            toast(res.message, warn = true)
                        }
                    }
                }
                v.row(
                    title = opt.label,
                    sub = sub,
                    trailing = btn,
                    lead = v.leadIcon(
                        if (opt.plan == PlanProducts.PRODUCT_PRO) R.drawable.v7_ic_crown else R.drawable.v7_ic_gift,
                        if (canAfford) v.cOkSoft else v.cElev,
                        if (canAfford) v.cOk else v.cMuted
                    )
                )
            }.toTypedArray())
        }
        c.addView(card, v.lp(top = v.dp(14)))
        c.addView(v.button("Fechar", V7.Btn.GHOST) { close() }, v.lp(top = v.dp(14)))
    }.show()
}

// -------------------------------------------------- sheet: sacar no Pix (somente sideload!)

private fun MainActivity.openPixPayoutSheet(d: ReferralApi.ReferralDashboard) {
    if (BuildConfig.IS_PLAY) return
    val minCents = d.minPayoutCents.coerceAtLeast(2500)
    val availCents = d.wallet.availableCents
    val st = AccountGate.state(this)
    val defaultHolder = listOf(st?.firstName.orEmpty().trim(), st?.lastName.orEmpty().trim())
        .filter { it.isNotBlank() }
        .joinToString(" ")

    val pixTypes = listOf(
        "cpf" to "CPF",
        "phone" to "Celular",
        "email" to "E-mail",
        "random" to "Aleatória"
    )
    var selectedType = "cpf"
    var pixKey = ""
    var holderName = defaultHolder
    var cpfText = ""
    var amountText = if (availCents >= minCents) br(availCents / 100.0, 2) else br(minCents / 100.0, 2)
    var submitting = false
    val idempotencyKey = UUID.randomUUID().toString()

    V7Sheet(this) { c ->
        title(
            c,
            "Pedir saque via Pix",
            "Disponível: ${centsBr(availCents)} · Mínimo: ${centsBr(minCents)}"
        )

        if (!d.wallet.openPayoutId.isNullOrBlank()) {
            c.addView(
                v.note("Você já tem um saque em análise. Aguarde a conclusão para solicitar outro.", R.drawable.v7_ic_clock),
                v.lp(top = v.dp(12))
            )
            c.addView(v.button("Fechar", V7.Btn.GHOST) { close() }, v.lp(top = v.dp(14)))
            return@V7Sheet
        }

        if (availCents < minCents) {
            c.addView(
                v.note(
                    "Faltam ${centsBr(minCents - availCents)} disponíveis para atingir o mínimo de ${centsBr(minCents)} para saque.",
                    R.drawable.v7_ic_info
                ),
                v.lp(top = v.dp(12))
            )
            c.addView(v.button("Entendi", V7.Btn.GHOST) { close() }, v.lp(top = v.dp(14)))
            return@V7Sheet
        }

        c.addView(v.label("Tipo de chave Pix"), v.lp(top = v.dp(14)))
        c.addView(
            v.chipsWrap(pixTypes.map { (key, label) ->
                v.chip(label, selectedType == key) {
                    if (selectedType != key) {
                        selectedType = key
                        render()
                    }
                }
            })
        )

        val keyHint = when (selectedType) {
            "cpf" -> "000.000.000-00"
            "phone" -> "(21) 99999-9999"
            "email" -> "seuemail@exemplo.com"
            else -> "Chave aleatória"
        }
        c.addView(v.label("Chave Pix"), v.lp(top = v.dp(12)))
        c.addView(v.field(pixKey, keyHint) { pixKey = it }.apply {
            inputType = when (selectedType) {
                "cpf", "phone" -> InputType.TYPE_CLASS_PHONE
                "email" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
        })

        c.addView(v.label("Nome completo do titular"), v.lp(top = v.dp(12)))
        c.addView(v.field(holderName, "Nome do titular da conta") { holderName = it }.apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        })

        c.addView(v.label("CPF do titular (11 dígitos)"), v.lp(top = v.dp(12)))
        c.addView(v.field(cpfText, "Somente números") { cpfText = it }.apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        })

        c.addView(v.label("Valor do saque (R$)"), v.lp(top = v.dp(12)))
        c.addView(v.field(amountText, "25,00") { amountText = it }.apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        })

        twoButtons(
            c,
            v.button("Cancelar", V7.Btn.GHOST, enabled = !submitting) { close() },
            v.button(
                if (submitting) "Enviando…" else "Solicitar saque",
                V7.Btn.PRIMARY,
                enabled = !submitting
            ) {
                val cents = parseMoneyInputToCents(amountText)
                val cleanCpf = cpfText.filter { it.isDigit() }
                val cleanKey = pixKey.trim()
                val cleanHolder = holderName.trim()
                val err = when {
                    cents == null || cents < minCents -> "O valor mínimo para saque é ${centsBr(minCents)}."
                    cents > availCents -> "Valor maior que o saldo disponível (${centsBr(availCents)})."
                    cleanKey.length < 5 -> "Digite uma chave Pix válida."
                    cleanHolder.length < 3 -> "Digite o nome completo do titular."
                    cleanCpf.length != 11 -> "Digite os 11 dígitos do CPF do titular."
                    else -> null
                }
                if (err != null) {
                    toast(err, warn = true)
                    return@button
                }
                submitting = true
                render()
                lifecycleScope.launch {
                    val res = ReferralApi.requestPixPayout(
                        context = this@openPixPayoutSheet,
                        amountCents = cents!!,
                        pixType = selectedType,
                        pixKey = cleanKey,
                        holderName = cleanHolder,
                        cpf = cleanCpf,
                        idempotencyKey = idempotencyKey
                    )
                    if (isFinishing || isDestroyed) return@launch
                    if (res.ok) {
                        close()
                        v7Toast(res.message)
                        refreshV7Referral(force = true)
                    } else {
                        submitting = false
                        render()
                        toast(res.message, warn = true)
                    }
                }
            }
        )
    }.show()
}

// --------------------------------------------------------- Comunidade Ligeirinho

internal fun MainActivity.communitySubParts(v: V7): List<View?> {
    val data = v7.communityData
    if (data == null) {
        if (!v7.communityLoading && v7.communityError == null) {
            refreshV7Community(force = false)
        }
        if (v7.communityLoading) {
            return listOf(
                v.card().apply {
                    setPadding(v.dp(18), v.dp(22), v.dp(18), v.dp(22))
                    addView(v.tv("Carregando Comunidade Ligeirinho…", 15f, 700, v.cText, gravity = Gravity.CENTER))
                    addView(
                        v.tv("Buscando grupos oficiais e avisos recentes.", 12.5f, 400, v.cMuted, line = 1.4f, gravity = Gravity.CENTER),
                        v.lp(top = v.dp(4))
                    )
                }
            )
        }
        val err = v7.communityError ?: "Conecte-se à internet para carregar os canais e avisos oficiais."
        return listOf(
            v.card().apply {
                setPadding(v.dp(18), v.dp(18), v.dp(18), v.dp(18))
                addView(v.tv("Sem conexão com o servidor", 15.5f, 800, v.cText))
                addView(v.tv(err, 13f, 400, v.cMuted, line = 1.4f), v.lp(top = v.dp(4)))
                addView(
                    v.button("Tentar novamente", V7.Btn.PRIMARY, iconRes = R.drawable.v7_ic_refresh) {
                        refreshV7Community(force = true)
                    },
                    v.lp(top = v.dp(14))
                )
            }
        )
    }

    val parts = mutableListOf<View?>()

    // 1) Canais oficiais (oculta qualquer link vazio/nao configurado)
    val channelRows = buildList<View> {
        if (data.whatsappUrl.isNotBlank()) {
            val sub = data.whatsappMembers.ifBlank { "Troque ideias e dicas com outros motoristas" }
            add(
                v.navRow(
                    title = "Grupo no WhatsApp",
                    sub = sub,
                    lead = v.leadIcon(R.drawable.v7_ic_share, v.cOkSoft, v.cOk),
                    trailingExtra = v.badge("Oficial", V7.Tone.OK)
                ) { openExternalSafe(data.whatsappUrl) }
            )
        }
        if (data.telegramUrl.isNotBlank()) {
            add(
                v.navRow(
                    title = "Canal no Telegram",
                    sub = "Novidades, dicas e comunicados oficiais",
                    lead = v.leadIcon(R.drawable.v7_ic_bell, v.cPrimarySoft, v.cPrimary)
                ) { openExternalSafe(data.telegramUrl) }
            )
        }
        if (data.supportUrl.isNotBlank()) {
            add(
                v.navRow(
                    title = "Suporte direto",
                    sub = "Tire dúvidas ou fale com a equipe do Ligeirinho",
                    lead = v.leadIcon(R.drawable.v7_ic_shield, v.cInterSoft, v.cInter)
                ) { openExternalSafe(data.supportUrl) }
            )
        }
    }

    val channelsView: View = if (channelRows.isEmpty()) {
        v.note("Os links oficiais da comunidade serão divulgados aqui em breve.", R.drawable.v7_ic_sparkles)
    } else {
        v.cardOf(*channelRows.toTypedArray())
    }
    parts += v.section("Canais oficiais", null, channelsView)

    // 2) Mural de avisos oficiais
    val noticesView: View = if (data.notices.isEmpty()) {
        v.note("Nenhum aviso publicado no mural no momento.", R.drawable.v7_ic_info)
    } else {
        v.stack(
            10f,
            *data.notices.map { n ->
                v.card().apply {
                    setPadding(v.dp(16), v.dp(14), v.dp(16), v.dp(14))
                    val metaRow = v.hbox().apply {
                        if (n.pinned) {
                            addView(v.badge("Fixado", V7.Tone.PRI, R.drawable.v7_ic_pin, 12f), v.lp(WRAP_CONTENT, WRAP_CONTENT, end = v.dp(8)))
                        }
                        if (n.date.isNotBlank()) {
                            addView(v.tv(n.date, 12f, 700, v.cMuted, tnum = true))
                        }
                    }
                    if (metaRow.childCount > 0) {
                        addView(metaRow, v.lp(bottom = v.dp(6)))
                    }
                    if (n.title.isNotBlank()) {
                        addView(v.tv(n.title, 15f, 800, v.cText, line = 1.3f))
                    }
                    if (n.body.isNotBlank()) {
                        addView(v.tv(n.body, 13.5f, 400, v.cMuted, line = 1.45f), v.lp(top = v.dp(4)))
                    }
                }
            }.toTypedArray()
        )
    }
    parts += v.section("Mural de avisos oficiais", null, noticesView)

    return parts
}

private fun MainActivity.openExternalSafe(url: String) {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return
    val normalized = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) || trimmed.contains("://")) {
        trimmed
    } else {
        "https://$trimmed"
    }
    runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, normalized.toUri()))
    }.onFailure {
        v7Toast("Não foi possível abrir este link neste celular.", warn = true)
    }
}
