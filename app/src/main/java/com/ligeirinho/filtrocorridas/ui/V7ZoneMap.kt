package com.ligeirinho.filtrocorridas.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.ligeirinho.filtrocorridas.BuildConfig
import com.ligeirinho.filtrocorridas.R
import com.ligeirinho.filtrocorridas.model.MapZone
import com.ligeirinho.filtrocorridas.model.ZoneMode
import com.ligeirinho.filtrocorridas.model.ZoneShape
import com.ligeirinho.filtrocorridas.overlay.CardPalette
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Ladrilhos do mapa (OpenStreetMap, o mesmo mapa do editor de zonas), guardados na memoria e no celular.
 * Cada ladrilho baixa uma vez e vale por 14 dias; sem internet, usa o que ja tinha guardado.
 */
internal object V7MapTiles {
    private const val URL_FMT = "https://tile.openstreetmap.org/%d/%d/%d.png"
    private const val MAX_AGE_MS = 14L * 24 * 3_600_000L
    private const val RETRY_MS = 30_000L

    private val memory = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "mapa-zonas").apply { isDaemon = true } }
    @Volatile private var pruned = false

    /** Devolve o ladrilho se ja estiver na memoria; senao busca em segundo plano e chama [onReady] quando chegar. */
    fun get(ctx: Context, z: Int, x: Int, y: Int, onReady: () -> Unit): Bitmap? {
        val key = "$z/$x/$y"
        memory.get(key)?.let { return it }
        val failed = failedAt[key]
        if (failed != null && System.currentTimeMillis() - failed < RETRY_MS) return null
        if (!pending.add(key)) return null
        val appCtx = ctx.applicationContext
        pool.execute {
            try {
                val bmp = runCatching { load(appCtx, z, x, y) }.getOrNull()
                if (bmp != null) {
                    memory.put(key, bmp)
                    failedAt.remove(key)
                } else {
                    failedAt[key] = System.currentTimeMillis()
                }
            } finally {
                pending.remove(key)
            }
            onReady()
        }
        return null
    }

    private fun load(ctx: Context, z: Int, x: Int, y: Int): Bitmap? {
        val dir = File(ctx.cacheDir, "mapa_osm").apply { mkdirs() }
        if (!pruned) {
            pruned = true
            val old = System.currentTimeMillis() - 4 * MAX_AGE_MS
            dir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
        }
        val file = File(dir, "${z}_${x}_$y.png")
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS) {
            BitmapFactory.decodeFile(file.path)?.let { return it }
        }
        val bytes = download(z, x, y)
        if (bytes != null) {
            runCatching { file.writeBytes(bytes) }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return it }
        }
        // Sem internet: o ladrilho velho ainda serve
        return if (file.exists()) BitmapFactory.decodeFile(file.path) else null
    }

    private fun download(z: Int, x: Int, y: Int): ByteArray? {
        val conn = URL(String.format(Locale.US, URL_FMT, z, x, y)).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 8_000
            // O OpenStreetMap pede que o app se identifique
            conn.setRequestProperty("User-Agent", "Ligeirinho/${BuildConfig.VERSION_NAME} (Android)")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) null else conn.inputStream.use { it.readBytes() }
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}

/** Miniatura do formato de uma zona (lista de areas): o desenho dela, na cor dela, num quadradinho de 46dp. */
class V7ZoneThumb(context: Context) : View(context) {
    private var zone: MapZone? = null
    private var color = 0xFF059669.toInt()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    fun set(zone: MapZone, color: Int) {
        this.zone = zone
        this.color = color
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = (46f * resources.displayMetrics.density).toInt()
        setMeasuredDimension(s, s)
    }

    private val isNight: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    override fun onDraw(canvas: Canvas) {
        val z = zone ?: return
        val d = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 13f * d
        val rgb = color and 0x00FFFFFF
        val lightOnLight = !isNight && CardPalette.relativeLuminance(color) > 0.72
        p.pathEffect = null
        p.style = Paint.Style.FILL
        p.color = if (lightOnLight) 0xFFF1F5F9.toInt() else rgb or (0x1F shl 24)
        canvas.drawRoundRect(0f, 0f, w, h, r, r, p)
        p.style = Paint.Style.STROKE
        if (lightOnLight) {
            p.strokeWidth = 1.5f * d
            p.color = 0xFF64748B.toInt()
            canvas.drawRoundRect(0.75f * d, 0.75f * d, w - 0.75f * d, h - 0.75f * d, r, r, p)
        } else {
            p.strokeWidth = 1f * d
            p.color = rgb or (0x66 shl 24)
            canvas.drawRoundRect(0.5f * d, 0.5f * d, w - 0.5f * d, h - 0.5f * d, r, r, p)
        }
        val box = min(w, h) * 0.6f
        path.reset()
        if (z.shape == ZoneShape.CIRCLE || z.points.size < 3) {
            path.addCircle(w / 2f, h / 2f, box / 2f, Path.Direction.CW)
        } else {
            val lats = z.points.map { it.first }
            val lngs = z.points.map { it.second }
            val k = cos(Math.toRadians(lats.average())).coerceAtLeast(0.1)
            val minLat = lats.minOrNull() ?: 0.0
            val maxLat = lats.maxOrNull() ?: 0.0
            val minLng = lngs.minOrNull() ?: 0.0
            val maxLng = lngs.maxOrNull() ?: 0.0
            val spanX = (maxLng - minLng) * k
            val spanY = maxLat - minLat
            val s = box / max(max(spanX, spanY), 1e-9)
            val ox = (w - spanX * s) / 2.0
            val oy = (h - spanY * s) / 2.0
            z.points.forEachIndexed { i, (lat, lng) ->
                val x = (ox + (lng - minLng) * k * s).toFloat()
                val y = (oy + (maxLat - lat) * s).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
        }
        p.style = Paint.Style.FILL
        p.color = if (lightOnLight) 0xFFFFFFFF.toInt() else rgb or (0x4D shl 24)
        canvas.drawPath(path, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = (if (lightOnLight) 2f else 2.2f) * d
        p.strokeJoin = Paint.Join.ROUND
        p.pathEffect = if (z.mode == ZoneMode.BLOCKED) DashPathEffect(floatArrayOf(3.5f * d, 2.5f * d), 0f) else null
        p.color = if (lightOnLight) 0xFF475569.toInt() else color
        canvas.drawPath(path, p)
    }
}

/**
 * Mapa da aba Zonas (V8): o mapa de verdade com as zonas do motorista por cima, encaixadas no quadro.
 * Toque numa zona abre as opcoes dela ([onZoneTap]); toque fora abre o editor ([onMapTap]).
 * O mapa fica parado (sem arrastar), para nao brigar com a rolagem da tela.
 */
class V7ZoneMapView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    enum class Mode { ZONES, OFF, HOME }

    private var zones: List<MapZone> = emptyList()
    private var mode: Mode = Mode.ZONES
    private var homeZoneId: Long = -1L
    private var zoneColors = false
    private var focusId: Long = -1L
    private var driver: Pair<Double, Double>? = null

    var onZoneTap: ((MapZone) -> Unit)? = null
    var onMapTap: (() -> Unit)? = null

    /** Espaco das pilulas por cima do mapa (regiao em cima, botoes embaixo): as zonas encaixam entre elas. */
    var padTopDp = 62f
    var padBottomDp = 62f
    var padSideDp = 24f

    fun setData(
        zones: List<MapZone>,
        mode: Mode,
        homeZoneId: Long = -1L,
        zoneColors: Boolean = false,
        focusId: Long = -1L,
        driver: Pair<Double, Double>? = null
    ) {
        this.zones = zones
        this.mode = mode
        this.homeZoneId = homeZoneId
        this.zoneColors = zoneColors
        this.focusId = focusId
        this.driver = driver
        invalidate()
    }

    private val d get() = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val dst = RectF()

    private fun c(res: Int) = ContextCompat.getColor(context, res)
    private val night: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    // ---- Projecao de Mercator (0..1), a mesma dos ladrilhos
    private fun nx(lng: Double) = (lng + 180.0) / 360.0
    private fun ny(lat: Double): Double {
        val s = sin(Math.toRadians(lat.coerceIn(-85.0, 85.0)))
        return 0.5 - ln((1 + s) / (1 - s)) / (4 * PI)
    }

    private var world = 0.0
    private var cxN = 0.0
    private var cyN = 0.0
    private var centerX = 0f
    private var centerY = 0f
    private fun sx(n: Double) = (centerX + (n - cxN) * world).toFloat()
    private fun sy(n: Double) = (centerY + (n - cyN) * world).toFloat()

    // O que foi desenhado, para achar a zona tocada
    private class Hit(val zone: MapZone, val xs: FloatArray, val ys: FloatArray, val cx: Float, val cy: Float, val r: Float, val label: RectF?)
    private val hits = mutableListOf<Hit>()

    private fun shownZones(): List<MapZone> = when (mode) {
        Mode.OFF -> emptyList()
        Mode.HOME -> zones.filter { it.mode == ZoneMode.BLOCKED || it.id == homeZoneId }
        Mode.ZONES -> zones
    }

    private fun boundsOf(list: List<MapZone>, out: DoubleArray) {
        list.forEach { z ->
            if (z.shape == ZoneShape.CIRCLE) {
                val dLat = z.radiusMeters / 111_320.0
                val dLng = z.radiusMeters / (111_320.0 * cos(Math.toRadians(z.centerLat)).coerceAtLeast(0.1))
                take(out, z.centerLat - dLat, z.centerLng - dLng)
                take(out, z.centerLat + dLat, z.centerLng + dLng)
            } else {
                z.points.forEach { (lat, lng) -> take(out, lat, lng) }
            }
        }
    }

    private fun take(out: DoubleArray, lat: Double, lng: Double) {
        val x = nx(lng)
        val y = ny(lat)
        out[0] = min(out[0], x); out[1] = min(out[1], y)
        out[2] = max(out[2], x); out[3] = max(out[3], y)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.drawColor(c(R.color.v7_map_bg))
        hits.clear()

        val shown = shownZones()
        val focus = shown.firstOrNull { it.id == focusId }
        val b = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        when {
            focus != null -> boundsOf(listOf(focus), b)
            mode == Mode.HOME -> boundsOf(shown.filter { it.id == homeZoneId }.ifEmpty { shown }, b)
            else -> boundsOf(shown, b)
        }
        val drv = driver
        if (drv != null && focus == null) {
            val hasZones = b[0] != Double.MAX_VALUE
            // Voce so entra no quadro perto das areas (uns 18 km): longe delas (viagem, GPS velho) o mapa
            // abriria o continente inteiro para caber os dois
            val x = nx(drv.second)
            val y = ny(drv.first)
            val far = hasZones && maxOf(b[0] - x, x - b[2], b[1] - y, y - b[3]) > NEAR_N
            if (!far) take(b, drv.first, drv.second)
        }
        val hasCamera = b[0] != Double.MAX_VALUE
        if (hasCamera) {
            setCamera(b, w, h)
            drawTiles(canvas, w, h)
            drawZones(canvas, shown, w, h)
            if (drv != null) drawDriver(canvas, drv)
            drawAttribution(canvas, w)
        }
        when {
            mode == Mode.OFF -> centerChip(canvas, w, h, "Zonas desligadas")
            shown.isEmpty() -> centerChip(canvas, w, h, if (mode == Mode.HOME) "Escolha a área de Casa" else "Nenhuma área desenhada")
        }
    }

    private fun setCamera(b: DoubleArray, w: Float, h: Float) {
        val tilePx = 256.0 * d
        val padT = padTopDp * d
        val padB = padBottomDp * d
        val padS = padSideDp * d
        val availW = (w - 2 * padS).coerceAtLeast(w * 0.4f)
        val availH = (h - padT - padB).coerceAtLeast(h * 0.4f)
        val spanX = b[2] - b[0]
        val spanY = b[3] - b[1]
        val zf = if (spanX < 1e-7 && spanY < 1e-7) {
            15.0
        } else {
            val fit = min(availW / spanX.coerceAtLeast(1e-9), availH / spanY.coerceAtLeast(1e-9))
            log2(fit / tilePx).coerceIn(3.0, 17.0)
        }
        world = tilePx * 2.0.pow(zf)
        cxN = (b[0] + b[2]) / 2
        cyN = (b[1] + b[3]) / 2
        centerX = padS + availW / 2f
        centerY = padT + availH / 2f
    }

    private fun drawTiles(canvas: Canvas, w: Float, h: Float) {
        val tilePx = 256.0 * d
        val z = floor(log2(world / tilePx)).toInt().coerceIn(0, 19)
        val n = 1 shl z
        val size = (world / n).toFloat()
        val left = cxN - centerX / world
        val right = cxN + (w - centerX) / world
        val top = cyN - centerY / world
        val bottom = cyN + (h - centerY) / world
        val tx0 = floor(left * n).toInt()
        val tx1 = floor(right * n).toInt()
        val ty0 = floor(top * n).toInt().coerceAtLeast(0)
        val ty1 = floor(bottom * n).toInt().coerceAtMost(n - 1)
        tilePaint.colorFilter = tileFilter()
        tilePaint.alpha = if (mode == Mode.OFF) 150 else 255
        for (ty in ty0..ty1) for (tx in tx0..tx1) {
            val wrapped = ((tx % n) + n) % n
            val bmp = V7MapTiles.get(context, z, wrapped, ty) { postInvalidate() } ?: continue
            val l = sx(tx.toDouble() / n)
            val t = sy(ty.toDouble() / n)
            dst.set(l, t, l + size + 0.6f, t + size + 0.6f)
            canvas.drawBitmap(bmp, null, dst, tilePaint)
        }
    }

    /** Noite: o mapa claro vira escuro (inverte e devolve o tom das cores). Zonas desligadas: cinza. */
    private fun tileFilter(): ColorMatrixColorFilter? {
        val m = ColorMatrix()
        if (night) {
            m.set(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            ))
            m.postConcat(ColorMatrix(floatArrayOf(
                -0.574f, 1.430f, 0.144f, 0f, 0f,
                0.426f, 0.430f, 0.144f, 0f, 0f,
                0.426f, 1.430f, -0.856f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )))
            m.postConcat(ColorMatrix().apply { setSaturation(if (mode == Mode.OFF) 0f else 0.55f) })
            m.postConcat(ColorMatrix().apply { setScale(0.9f, 0.9f, 0.92f, 1f) })
        } else {
            if (mode != Mode.OFF) return null
            m.setSaturation(0f)
        }
        return ColorMatrixColorFilter(m)
    }

    private fun zoneColor(z: MapZone): Int {
        if (z.mode == ZoneMode.BLOCKED) return 0xFFE11D48.toInt()
        if (mode == Mode.HOME && z.id == homeZoneId) return 0xFFD97706.toInt()
        if (zoneColors && z.cardColorHex.isNotBlank()) {
            runCatching { return android.graphics.Color.parseColor(z.cardColorHex) }
        }
        return 0xFF059669.toInt()
    }

    private fun drawZones(canvas: Canvas, list: List<MapZone>, w: Float, h: Float) {
        val ordered = list.sortedBy { if (it.mode == ZoneMode.BLOCKED) 0 else 1 }
        val labels = mutableListOf<Triple<Float, Float, Pair<String, Int>>>()
        val labelOwners = mutableListOf<Int>()
        ordered.forEach { z ->
            val home = mode == Mode.HOME && z.id == homeZoneId
            val blocked = z.mode == ZoneMode.BLOCKED
            val color = zoneColor(z)
            path.reset()
            var cx: Float
            var cy: Float
            var r = 0f
            var xs = FloatArray(0)
            var ys = FloatArray(0)
            if (z.shape == ZoneShape.CIRCLE) {
                cx = sx(nx(z.centerLng))
                cy = sy(ny(z.centerLat))
                r = (z.radiusMeters / (40_075_016.686 * cos(Math.toRadians(z.centerLat)).coerceAtLeast(0.1)) * world).toFloat()
                path.addCircle(cx, cy, r, Path.Direction.CW)
            } else {
                if (z.points.size < 3) return@forEach
                xs = FloatArray(z.points.size)
                ys = FloatArray(z.points.size)
                var sumX = 0f
                var sumY = 0f
                z.points.forEachIndexed { i, (lat, lng) ->
                    val x = sx(nx(lng))
                    val y = sy(ny(lat))
                    xs[i] = x
                    ys[i] = y
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    sumX += x
                    sumY += y
                }
                path.close()
                cx = sumX / z.points.size
                cy = sumY / z.points.size
            }
            val lightZone = CardPalette.relativeLuminance(color) > 0.72
            val lightOnLightMap = !night && lightZone
            p.style = Paint.Style.FILL
            p.pathEffect = null
            p.color = if (lightOnLightMap) {
                0x8CFFFFFF.toInt()
            } else {
                (color and 0x00FFFFFF) or ((if (home) 0x47 else if (blocked) 0x33 else 0x3A) shl 24)
            }
            canvas.drawPath(path, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = (if (home) 3f else if (lightOnLightMap) 2.6f else 2.4f) * d
            p.strokeJoin = Paint.Join.ROUND
            p.pathEffect = when {
                home -> DashPathEffect(floatArrayOf(6f * d, 4f * d), 0f)
                blocked -> DashPathEffect(floatArrayOf(5f * d, 4f * d), 0f)
                else -> null
            }
            p.color = if (lightOnLightMap) 0xFF475569.toInt() else color
            canvas.drawPath(path, p)
            val label = if (home) "${z.name} · Casa" else z.name
            val pill = when {
                home -> 0xFFB45309.toInt()
                blocked -> 0xFFBE123C.toInt()
                zoneColors && z.cardColorHex.isNotBlank() -> color
                else -> 0xFF047857.toInt()
            }
            hits += Hit(z, xs, ys, cx, cy, r, null)
            if (label.isNotBlank()) {
                labels += Triple(cx, cy, label to pill)
                labelOwners += hits.size - 1
            }
        }
        // Etiquetas por cima de tudo
        tp.textSize = 11f * resources.displayMetrics.scaledDensityCompat()
        tp.typeface = UiPolish.Fonts.bold(context)
        labels.forEachIndexed { i, (x, y, lab) ->
            // Zona fora do quadro (ex.: "Ver no mapa" de outra area): sem etiqueta presa na borda
            if (x < -20f * d || x > w + 20f * d || y < -20f * d || y > h + 20f * d) return@forEachIndexed
            val (text, color) = lab
            val pillLum = CardPalette.relativeLuminance(color)
            val tw = tp.measureText(text)
            val half = max(26f * d, tw / 2f + 9f * d)
            val lx = x.coerceIn(half + 4 * d, w - half - 4 * d)
            val ly = y.coerceIn(14f * d, h - 14f * d)
            val rect = RectF(lx - half, ly - 11f * d, lx + half, ly + 11f * d)
            p.style = Paint.Style.FILL
            p.pathEffect = null
            p.color = 0x40000000
            canvas.drawRoundRect(RectF(rect.left, rect.top + 1.5f * d, rect.right, rect.bottom + 1.5f * d), 11f * d, 11f * d, p)
            p.color = color
            canvas.drawRoundRect(rect, 11f * d, 11f * d, p)
            if (pillLum > 0.72) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 1.25f * d
                p.color = 0xFF475569.toInt()
                canvas.drawRoundRect(rect, 11f * d, 11f * d, p)
            }
            tp.color = if (pillLum > 0.45) 0xFF0F172A.toInt() else 0xFFFFFFFF.toInt()
            canvas.drawText(text, lx, ly + 3.9f * d, tp)
            val owner = hits[labelOwners[i]]
            hits[labelOwners[i]] = Hit(owner.zone, owner.xs, owner.ys, owner.cx, owner.cy, owner.r, rect)
        }
    }

    private fun drawDriver(canvas: Canvas, at: Pair<Double, Double>) {
        val x = sx(nx(at.second))
        val y = sy(ny(at.first))
        p.style = Paint.Style.FILL
        p.pathEffect = null
        p.color = 0x382563EB
        canvas.drawCircle(x, y, 15f * d, p)
        p.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(x, y, 8.5f * d, p)
        p.color = 0xFF2563EB.toInt()
        canvas.drawCircle(x, y, 5.5f * d, p)
    }

    private fun drawAttribution(canvas: Canvas, w: Float) {
        val text = "© OpenStreetMap"
        tp.textSize = 9f * resources.displayMetrics.scaledDensityCompat()
        tp.typeface = UiPolish.Fonts.numberOf(context, 500)
        val tw = tp.measureText(text)
        val rect = RectF(w - tw - 12f * d, 0f, w, 16f * d)
        p.style = Paint.Style.FILL
        p.pathEffect = null
        p.color = if (night) 0xB30B0F18.toInt() else 0xBFFFFFFF.toInt()
        canvas.drawRoundRect(rect, 6f * d, 6f * d, p)
        tp.color = if (night) 0xFFB6C2D6.toInt() else 0xFF475569.toInt()
        canvas.drawText(text, rect.centerX(), rect.bottom - 4.5f * d, tp)
    }

    private fun centerChip(canvas: Canvas, w: Float, h: Float, text: String) {
        tp.textSize = 12f * resources.displayMetrics.scaledDensityCompat()
        tp.typeface = UiPolish.Fonts.bold(context)
        tp.color = 0xFFFFFFFF.toInt()
        val tw = tp.measureText(text)
        val half = max(80f * d, tw / 2f + 16f * d)
        val cx = w / 2f
        val cy = h / 2f
        p.style = Paint.Style.FILL
        p.pathEffect = null
        p.color = c(R.color.v7_map_chip)
        p.alpha = (0.92f * 255).toInt()
        canvas.drawRoundRect(RectF(cx - half, cy - 15f * d, cx + half, cy + 15f * d), 15f * d, 15f * d, p)
        p.alpha = 255
        canvas.drawText(text, cx, cy + 4.5f * d, tp)
    }

    // ---- toque: zona tocada (etiqueta primeiro, depois o desenho) ou o mapa
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val zone = zoneAt(e.x, e.y)
            UiPolish.tick(this@V7ZoneMapView)
            if (zone != null && onZoneTap != null) onZoneTap?.invoke(zone) else onMapTap?.invoke()
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (onZoneTap == null && onMapTap == null) return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return gestures.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    private fun zoneAt(x: Float, y: Float): MapZone? {
        hits.asReversed().firstOrNull { it.label?.contains(x, y) == true }?.let { return it.zone }
        // As areas verdes ficam por cima das proibidas no desenho: procura de cima para baixo
        return hits.asReversed().firstOrNull { hit ->
            if (hit.r > 0f) {
                val dx = x - hit.cx
                val dy = y - hit.cy
                dx * dx + dy * dy <= hit.r * hit.r
            } else inside(hit.xs, hit.ys, x, y)
        }?.zone
    }

    private companion object {
        /** "Perto das areas" na projecao do mapa (0..1): 0,0005 = uns 18 km no Rio. */
        const val NEAR_N = 0.0005
    }

    private fun inside(xs: FloatArray, ys: FloatArray, x: Float, y: Float): Boolean {
        var c = false
        var j = xs.size - 1
        for (i in xs.indices) {
            if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) c = !c
            j = i
        }
        return c
    }
}
