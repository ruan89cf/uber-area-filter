package com.ligeirinho.filtrocorridas.ui

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.model.DualConflictPolicy
import com.ligeirinho.filtrocorridas.model.FilterConfig

// "99 e Uber juntos" (V8, 30/11/2026). Pedido do dono: "ate eu que desenvolvi nao consigo entender aquele menu".
// Explica em linguagem de rua o que acontece quando toca corrida no outro app durante uma corrida.
// Sao as mesmas chaves de antes (trava, politica, encaixe e limite); o comportamento nao mudou:
// - trava + "so nao aceitar": a corrida do outro app aparece no card e voce decide (a ruim continua recusada);
// - trava + "recusar tudo": recusa tudo do outro app ate a corrida atual acabar;
// - sem trava: o outro app segue normal (pode aceitar duas corridas ao mesmo tempo);
// - encaixe (excecao da trava): com o passageiro a bordo, aceita sozinho a do outro app se ela passar nos
//   filtros e [o que falta da corrida atual] + [ida ate o proximo passageiro] <= limite (padrao 3 min).

internal fun MainActivity.dualAppsCard(v: V7, cfg: FilterConfig): View {
    val dualActive = binding.switchModule99.isChecked && binding.switchModuleUber.isChecked
    val guardOn = binding.switchDualConflictGuard.isChecked
    val choice = when {
        !guardOn -> 2
        cfg.dualConflictPolicy == DualConflictPolicy.AUTO_REJECT_OTHER_APP -> 1
        else -> 0
    }
    val card = v.card()

    // A pergunta, do jeito que acontece na rua
    card.addView(v.vbox().apply {
        setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(12))
        addView(v.tv("Você está numa corrida de um app e toca uma no outro. O que o Ligeirinho faz?", 14.5f, 800, v.cText, line = 1.35f))
        if (!dualActive) addView(v.note("Só vale com a 99 e a Uber ligadas, aqui em cima."), v.lp(top = v.dp(10)))
    })
    val options = listOf(
        Triple("Mostrar, mas não aceitar sozinho", "A corrida do outro app aparece no card e você decide. A ruim continua sendo recusada.", "Recomendado"),
        Triple("Recusar tudo até você ficar livre", "Enquanto a corrida não acabar, tudo o que tocar no outro app é recusado.", null),
        Triple("Não travar", "O outro app segue normal, como se você estivesse livre. Pode acabar com duas corridas ao mesmo tempo.", null)
    )
    val opts = v.vbox().apply { setPadding(v.dp(16), 0, v.dp(16), v.dp(16)) }
    options.forEachIndexed { i, (t, s, tag) ->
        opts.addView(dualOption(v, i == choice, t, s, tag, dualActive) { setDualChoice(i) }, v.lp(top = if (i > 0) v.dp(8) else 0))
    }
    card.addView(opts)
    card.addView(v.divider())

    // Encaixe: a excecao da trava
    val chainAllowed = dualActive && guardOn
    val limit = cfg.chainMaxWaitMin
    card.addView(
        v.switchRow(
            "Encaixar a próxima no fim da corrida",
            "Com o passageiro já no carro, o app aceita sozinho a corrida do outro app se ela passar nos seus filtros e couber no tempo.",
            binding.switchChainApps
        ).apply { alpha = if (chainAllowed) 1f else 0.5f }
    )
    if (binding.switchChainApps.isChecked) {
        card.addView(v.divider())
        card.addView(chainExample(v, limit).apply { alpha = if (chainAllowed) 1f else 0.5f })
        card.addView(v.divider())
        card.addView(
            v.valueRow(
                "Limite do encaixe",
                "O que falta da corrida + a ida até o próximo passageiro.",
                "$limit min",
                enabled = binding.edtChainMaxWait.isEnabled
            ) {
                v7Keypad(KeypadSpec("Limite do encaixe", "O que falta da corrida + a ida até o próximo passageiro.", "", "min", 0, 1.0, 15.0, listOf(2.0, 3.0, 4.0, 5.0), limit.toDouble())) {
                    v7SetNumber(binding.edtChainMaxWait, it, 0)
                }
            }
        )
    }
    card.addView(v.divider())
    card.addView(
        v.noteIn(
            "A próxima corrida do mesmo app (ex.: a Uber oferecendo outra durante a viagem) segue as regras normais. " +
                "A trava não soltou? Toque em “1 corrida” no botão flutuante."
        )
    )
    return card
}

/** Uma das tres escolhas, como um botao de opcao grande (titulo + o que acontece). */
private fun MainActivity.dualOption(v: V7, on: Boolean, title: String, sub: String, tag: String?, enabled: Boolean, onClick: () -> Unit): View =
    v.hbox(center = false).apply {
        setPadding(v.dp(12), v.dp(12), v.dp(14), v.dp(12))
        background = if (on) v.shape(v.cPrimarySoft, 14f, v.cPrimary, 1.5f) else v.shape(v.cCard, 14f, v.cBorder)
        val radio = FrameLayout(context).apply {
            background = if (on) v.oval(v.cPrimaryFill) else v.shape(Color.TRANSPARENT, 12f, v.cBorderStrong, 2f)
            if (on) addView(v.icon(R.drawable.v7_ic_check, 14f, Color.WHITE), FrameLayout.LayoutParams(v.dp(14), v.dp(14), Gravity.CENTER))
        }
        addView(radio, v.lp(v.dp(24), v.dp(24), top = v.dp(1)))
        val texts = v.vbox()
        val head = v.hbox()
        head.addView(v.tv(title, 14.5f, 800, if (on) v.cPrimary else v.cText, line = 1.3f), v.lp(0, WRAP_CONTENT, 1f))
        if (tag != null) head.addView(v.badge(tag, V7.Tone.OK), v.lp(WRAP_CONTENT, WRAP_CONTENT, start = v.dp(8)))
        texts.addView(head)
        texts.addView(v.tv(sub, 12.5f, 400, v.cMuted, line = 1.45f), v.lp(top = v.dp(3)))
        addView(texts, v.lp(0, WRAP_CONTENT, 1f, start = v.dp(12)))
        isSelected = on
        contentDescription = "$title. $sub"
        alpha = if (enabled) 1f else 0.5f
        if (enabled) v.pressable(this, 14f) { if (!on) onClick() }
    }

/** Exemplo com o limite de agora: um que encaixa e um que nao encaixa. */
private fun chainExample(v: V7, limit: Int): View = v.vbox().apply {
    setPadding(v.dp(16), v.dp(12), v.dp(16), v.dp(14))
    addView(v.tv("COMO CONTA O TEMPO", 12f, 800, v.cMuted, letter = 0.05f))
    val okLeft = (limit - 1).coerceAtLeast(0)
    val okGo = limit - okLeft
    val badLeft = limit + 1
    val badGo = 1
    fun left(n: Int) = if (n == 1) "Falta 1 min" else "Faltam $n min"
    fun line(ok: Boolean, text: String): View = v.hbox(center = false).apply {
        addView(
            v.leadIcon(
                if (ok) R.drawable.v7_ic_check else R.drawable.v7_ic_x,
                if (ok) v.cOkSoft else v.cBadSoft,
                if (ok) v.cOk else v.cBad,
                24f, 12f, 14f
            ),
            v.lp(v.dp(24), v.dp(24))
        )
        addView(v.tv(text, 13f, 500, v.cText, line = 1.45f), v.lp(0, WRAP_CONTENT, 1f, start = v.dp(10)))
    }
    addView(line(true, "${left(okLeft)} para deixar o passageiro e o próximo está a $okGo min de lá: ${okLeft + okGo} min. Encaixa."), v.lp(top = v.dp(10)))
    addView(line(false, "${left(badLeft)} e o próximo está a $badGo min: ${badLeft + badGo} min. Não encaixa, vale a escolha de cima."), v.lp(top = v.dp(8)))
}

/** 0 = mostrar e nao aceitar sozinho, 1 = recusar tudo, 2 = sem trava. Aciona as chaves antigas (que salvam). */
private fun MainActivity.setDualChoice(i: Int) {
    val guard = binding.switchDualConflictGuard
    if (!guard.isEnabled) return
    when (i) {
        0, 1 -> {
            if (!guard.isChecked) guard.performClick()
            if (guard.isChecked) {
                if (i == 1) binding.rbDualAutoRejectOther.isChecked = true else binding.rbDualBlockAutoAccept.isChecked = true
            }
        }
        else -> if (guard.isChecked) guard.performClick()
    }
    v7Toast(
        when (i) {
            0 -> "Corrida do outro app: aparece e você decide"
            1 -> "Corrida do outro app: recusada até você ficar livre"
            else -> "Sem trava: o outro app segue normal"
        }
    )
    scheduleV7Render()
}
