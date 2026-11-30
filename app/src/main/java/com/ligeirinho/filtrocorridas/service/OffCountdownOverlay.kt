package com.ligeirinho.filtrocorridas.service

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.ligeirinho.filtrocorridas.model.RunState
import com.ligeirinho.filtrocorridas.setup.SetupChecks
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import androidx.core.graphics.toColorInt
import com.ligeirinho.filtrocorridas.R

/**
 * Botao "OFF" que continua na tela depois que a leitura de tela (Acessibilidade) foi desligada.
 *
 * Como a Acessibilidade ja esta desligada (apps de banco param de reclamar), ele usa a permissao
 * "Sobrepor a outros apps" (TYPE_APPLICATION_OVERLAY). Mostra uma contagem regressiva configuravel
 * (padrao 10 min). Mesma ampulheta do botao flutuante: icone em cima = abre o app; OFF embaixo = religa (ON).
 * Segurar = esconde agora. Quando o tempo acaba ele some e o app e fechado para economizar bateria.
 *
 * Guarda as views do botao num objeto unico de proposito: sao criadas com o contexto do APP (vive o
 * processo inteiro, nao uma tela), entao nao prendem nenhuma tela na memoria; hide() zera as duas.
 */
@SuppressLint("StaticFieldLeak")
object OffCountdownOverlay {

    private const val TAP_GUARD_MS = 1200L

    private val handler = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var label: TextView? = null
    private var logoBottom = 0
    private var params: WindowManager.LayoutParams? = null
    private var endsAt = 0L
    private var shownAt = 0L

    val isShowing: Boolean get() = view != null

    private val tick = object : Runnable {
        override fun run() {
            val v = label ?: return
            val left = endsAt - System.currentTimeMillis()
            if (left <= 0L) {
                val ctx = v.context.applicationContext
                log(ctx, "[OFF] Contagem do botão OFF terminou (${(System.currentTimeMillis() - shownAt) / 60000} min sem religar): botão removido e app encerrado para economizar bateria")
                hide(ctx, "tempo esgotado")
                closeAppIfInBackground(ctx)
                return
            }
            val totalSec = (left / 1000L).toInt()
            // "OFF" em cima e a contagem menor embaixo
            val time = String.format(Locale.US, "%d:%02d", totalSec / 60, totalSec % 60)
            v.text = android.text.SpannableStringBuilder("OFF\n").apply {
                val start = length
                append(time)
                setSpan(android.text.style.RelativeSizeSpan(0.72f), start, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(android.text.style.ForegroundColorSpan("#FFDAD5".toColorInt()), start, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            handler.postDelayed(this, 1000L)
        }
    }

    fun show(context: Context, minutes: Int, startX: Int?, startY: Int?) {
        val ctx = context.applicationContext
        handler.post {
            if (minutes <= 0) {
                log(ctx, "[OFF] Botão OFF configurado para sumir na hora (0 min)")
                return@post
            }
            if (!Settings.canDrawOverlays(ctx)) {
                log(ctx, "[OFF] Sem permissão 'Sobrepor a outros apps': botão OFF não pode ficar na tela")
                return@post
            }
            removeView(ctx)
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val density = ctx.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()

            val tv = TextView(ctx).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(112), LinearLayout.LayoutParams.WRAP_CONTENT)
                minHeight = dp(46)
                maxLines = 2
                setLineSpacing(0f, 0.9f)
                includeFontPadding = false
                setTextColor("#FFFFFF".toColorInt())
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.04f
                background = GradientDrawable().apply {
                    cornerRadius = dp(24).toFloat()
                    setColor("#F2D0101F".toColorInt())
                    setStroke(dp(2), "#B8FFFFFF".toColorInt())
                }
                setPadding(dp(10), dp(6), dp(10), dp(6))
                elevation = dp(8).toFloat()
                contentDescription = "Filtro desligado. Toque para religar. Segure para esconder."
            }
            val logo = ImageView(ctx).apply {
                // Pino de GPS roxo com funil (mesmo do botao flutuante e do icone do app)
                setImageResource(com.ligeirinho.filtrocorridas.R.drawable.ic_logo_mark)
                contentDescription = "Abrir o Ligeirinho"
                layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
            }
            val neck = View(ctx).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor("#B8FFFFFF".toColorInt())
                }
                layoutParams = LinearLayout.LayoutParams(dp(12), dp(6))
            }
            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(logo)
                addView(neck)
                addView(tv)
            }
            logoBottom = dp(53)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = startX ?: dp(10)
                y = startY ?: dp(240)
            }
            attachTouch(root, lp, wm, dp(8))
            try {
                wm.addView(root, lp)
            } catch (e: Exception) {
                log(ctx, "[OFF] Falha ao mostrar botão OFF: ${e.javaClass.simpleName}: ${e.message}")
                return@post
            }
            view = root
            label = tv
            params = lp
            shownAt = System.currentTimeMillis()
            endsAt = shownAt + minutes * 60_000L
            handler.removeCallbacks(tick)
            tick.run()
            log(ctx, "[OFF] Botão OFF na tela por $minutes min (toque religa, segurar esconde)")
        }
    }

    fun hide(context: Context, reason: String) {
        val ctx = context.applicationContext
        handler.post {
            if (view != null) log(ctx, "[OFF] Botão OFF removido ($reason)")
            removeView(ctx)
        }
    }

    private fun removeView(ctx: Context) {
        handler.removeCallbacks(tick)
        view?.let { v ->
            runCatching { (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) }
        }
        view = null
        label = null
        params = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTouch(tv: View, lp: WindowManager.LayoutParams, wm: WindowManager, slop: Int) {
        var ix = 0
        var iy = 0
        var tx = 0f
        var ty = 0f
        var moved = false
        var longPressed = false
        val longPress = Runnable {
            if (!moved) {
                longPressed = true
                val ctx = tv.context.applicationContext
                runCatching { Toast.makeText(ctx, R.string.off_botao_off_escondido_religue_pelo, Toast.LENGTH_SHORT).show() }
                hide(ctx, "segurado pelo usuário")
            }
        }
        tv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    ix = lp.x; iy = lp.y; tx = e.rawX; ty = e.rawY
                    moved = false; longPressed = false
                    handler.postDelayed(longPress, 700L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - tx).toInt()
                    val dy = (e.rawY - ty).toInt()
                    if (abs(dx) > slop || abs(dy) > slop) {
                        moved = true
                        handler.removeCallbacks(longPress)
                        val dm = tv.resources.displayMetrics
                        val maxX = (dm.widthPixels - tv.width.coerceAtLeast(56)).coerceAtLeast(0)
                        val maxY = (dm.heightPixels - tv.height.coerceAtLeast(56)).coerceAtLeast(0)
                        lp.x = (ix + dx).coerceIn(0, maxX)
                        lp.y = (iy + dy).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(tv, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    if (!moved && !longPressed && e.action == MotionEvent.ACTION_UP) {
                        val ctx = tv.context.applicationContext
                        val sinceShown = System.currentTimeMillis() - shownAt
                        if (e.y < logoBottom) {
                            openApp(ctx)
                        } else if (sinceShown < TAP_GUARD_MS) {
                            // O botao OFF nasce no mesmo lugar do botao flutuante: um 2o toque rapido
                            // (de quem tocou ON -> PAUSA -> OFF depressa) religava sem querer.
                            log(ctx, "[OFF] Toque ignorado: botão OFF apareceu há ${sinceShown} ms (proteção contra toque duplo)")
                        } else {
                            turnBackOn(ctx)
                        }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun turnBackOn(ctx: Context) {
        val repo = ConfigRepository(ctx)
        repo.setRunStateQuick(RunState.ON)
        val ok = runCatching { SetupChecks.enableOwnAccessibilityService(ctx) }.getOrDefault(false)
        log(ctx, "[OFF] Religado pelo botão OFF (acessibilidade ligada sozinha=$ok)")
        if (ok) {
            runCatching { Toast.makeText(ctx, R.string.off_filtro_religado, Toast.LENGTH_SHORT).show() }
        } else {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                Toast.makeText(ctx, R.string.off_ative_ligeirinho_na_acessibilidade, Toast.LENGTH_LONG).show()
            }
        }
        FilterTileService.requestRefresh(ctx)
        removeView(ctx)
    }

    /** Toque no icone: abre o app (o botao OFF continua na tela). */
    private fun openApp(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(ctx, com.ligeirinho.filtrocorridas.ui.MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
            log(ctx, "[OFF] Abri o app pelo ícone do botão OFF")
        }.onFailure { log(ctx, "[OFF] ⚠ Falha ao abrir o app: ${it.message}") }
    }

    /** "Fecha o app": so encerra o processo se nenhuma tela do app estiver aberta. */
    private fun closeAppIfInBackground(ctx: Context) {
        handler.postDelayed({
            if (UberAccessibilityService.running) return@postDelayed
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            if (info.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) {
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }, 800L)
    }

    private fun log(ctx: Context, msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        ConfigRepository.appendLog("[$time] $msg", ctx)
    }
}
