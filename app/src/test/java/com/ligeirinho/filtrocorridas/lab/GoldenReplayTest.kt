package com.ligeirinho.filtrocorridas.lab

import com.ligeirinho.filtrocorridas.driver.AppCaptureRouter
import com.ligeirinho.filtrocorridas.model.FilterConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Baseline dourado offline em Kotlin puro (Fase 0 — Lab v2):
 * Valida o corpus minimo congelado de Uber Moto e 99 Moto (`resources/lab/moto_minimo.jsonl`),
 * garantindo 0/N regressoes (0 FP, 0 FN, centavos exatos, distancia +-100 m, duracao +-60 s)
 * e validade das caixas OCR 4-lados `[left, top, right, bottom]`.
 */
class GoldenReplayTest {

    private fun loadGoldenFixtures(): List<JSONObject> {
        val stream = javaClass.classLoader?.getResourceAsStream("lab/moto_minimo.jsonl")
        val raw = if (stream != null) {
            stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } else {
            val cwd = File(System.getProperty("user.dir") ?: ".").canonicalFile
            val fallback = listOf(
                File(cwd, "src/test/resources/lab/moto_minimo.jsonl"),
                File(cwd, "app/src/test/resources/lab/moto_minimo.jsonl")
            ).firstOrNull { it.isFile }
                ?: error("Fixture lab/moto_minimo.jsonl nao encontrado a partir de $cwd")
            fallback.readText(Charsets.UTF_8)
        }
        return raw.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { JSONObject(it) }
            .toList()
    }

    @Test
    fun goldenMotoFixturesHaveValidFourSidedOcrBoxesAndSchema() {
        val fixtures = loadGoldenFixtures()
        assertTrue("Esperado corpus minimo com >= 6 cenas (uber + 99 + negativas)", fixtures.size >= 6)
        val seenIds = HashSet<String>()
        val seenPlatforms = HashSet<String>()

        for (entry in fixtures) {
            val id = entry.getString("id")
            assertTrue("ID vazio", id.isNotBlank())
            assertTrue("ID duplicado: $id", seenIds.add(id))

            val platform = entry.getString("platform")
            assertTrue("Plataforma vazia em $id", platform.isNotBlank())
            seenPlatforms.add(platform)

            val screenClass = entry.getString("screenClass")
            assertTrue("screenClass vazio em $id", screenClass.isNotBlank())

            val sw = entry.getInt("screenWidth")
            val sh = entry.getInt("screenHeight")
            assertTrue("screenWidth invalido em $id", sw > 0)
            assertTrue("screenHeight invalido em $id", sh > 0)

            val ocrLines = entry.getJSONArray("ocrLines")
            assertTrue("ocrLines vazio em $id", ocrLines.length() > 0)
            for (i in 0 until ocrLines.length()) {
                val ln = ocrLines.getJSONObject(i)
                assertTrue("Texto vazio em $id[$i]", ln.getString("text").isNotBlank())
                val rect: JSONArray = ln.getJSONArray("rect")
                assertEquals("Rect deve ter 4 lados [l,t,r,b] em $id[$i]", 4, rect.length())
                val l = rect.getInt(0)
                val t = rect.getInt(1)
                val r = rect.getInt(2)
                val b = rect.getInt(3)
                assertTrue("left >= 0 em $id[$i]", l >= 0)
                assertTrue("top >= 0 em $id[$i]", t >= 0)
                assertTrue("left < right em $id[$i]: [$l,$t,$r,$b]", l < r)
                assertTrue("top < bottom em $id[$i]: [$l,$t,$r,$b]", t < b)
                assertTrue("right <= screenWidth em $id[$i]", r <= sw)
                assertTrue("bottom <= screenHeight em $id[$i]", b <= sh)
            }

            assertNotNull("expected obrigatorio em $id", entry.optJSONObject("expected"))
        }

        assertTrue("Corpus deve cobrir uber_moto", "uber_moto" in seenPlatforms)
        assertTrue("Corpus deve cobrir 99_moto", "99_moto" in seenPlatforms)
    }

    @Test
    fun goldenMotoReplayPassesZeroRegressionGate() {
        val fixtures = loadGoldenFixtures()
        var regressions = 0
        val failures = mutableListOf<String>()

        for (entry in fixtures) {
            val id = entry.getString("id")
            val platform = entry.getString("platform")
            val sw = entry.getInt("screenWidth")
            val sh = entry.getInt("screenHeight")
            val expected = entry.getJSONObject("expected")
            val ocrLines = entry.getJSONArray("ocrLines")

            val orderedLines = (0 until ocrLines.length()).map { i ->
                ocrLines.getJSONObject(i).getString("text") to null
            }
            val cfg = when (platform) {
                "uber_moto" -> FilterConfig(uberModuleEnabled = true, nineNineModuleEnabled = false)
                "99_moto" -> FilterConfig(uberModuleEnabled = false, nineNineModuleEnabled = true)
                else -> FilterConfig(uberModuleEnabled = true, nineNineModuleEnabled = true)
            }
            val preferredApp = if (platform.startsWith("uber")) "UBER" else "99"

            val parsed = AppCaptureRouter.parseOrderedLines(
                orderedLines = orderedLines,
                bitmap = null,
                screenWidth = sw,
                screenHeight = sh,
                config = cfg,
                preferredAppSource = preferredApp
            )

            val expOffer = expected.getBoolean("isRideOffer")
            val actOffer = parsed?.isRideOffer == true
            if (expOffer != actOffer) {
                regressions++
                failures += "$id: isRideOffer esperado=$expOffer atual=$actOffer"
                continue
            }

            if (expected.has("appSource")) {
                val expApp = expected.getString("appSource")
                val actApp = parsed?.appSource ?: ""
                if (expApp != actApp) {
                    regressions++
                    failures += "$id: appSource esperado=$expApp atual=$actApp"
                }
            }
            if (expected.has("isContinuePrompt")) {
                val expCont = expected.getBoolean("isContinuePrompt")
                val actCont = parsed?.isContinuePrompt == true
                if (expCont != actCont) {
                    regressions++
                    failures += "$id: isContinuePrompt esperado=$expCont atual=$actCont"
                }
            }
            if (expected.has("isInActiveRide")) {
                val expInRide = expected.getBoolean("isInActiveRide")
                val actInRide = parsed?.isInActiveRide == true
                if (expInRide != actInRide) {
                    regressions++
                    failures += "$id: isInActiveRide esperado=$expInRide atual=$actInRide"
                }
            }
            if (expected.has("priceCents")) {
                val expCents = expected.getInt("priceCents")
                val actCents = parsed?.ridePrice?.let { (it * 100.0).roundToInt() }
                if (expCents != actCents) {
                    regressions++
                    failures += "$id: priceCents esperado=$expCents atual=$actCents"
                }
            }
            if (expected.has("pickupMeters")) {
                val expM = expected.getInt("pickupMeters")
                val actM = parsed?.pickupDistanceKm?.let { (it * 1000.0).roundToInt() }
                if (actM == null || abs(actM - expM) > 100) {
                    regressions++
                    failures += "$id: pickupMeters esperado=$expM atual=$actM"
                }
            }
            if (expected.has("dropoffMeters")) {
                val expM = expected.getInt("dropoffMeters")
                val actM = parsed?.dropoffDistanceKm?.let { (it * 1000.0).roundToInt() }
                if (actM == null || abs(actM - expM) > 100) {
                    regressions++
                    failures += "$id: dropoffMeters esperado=$expM atual=$actM"
                }
            }
            if (expected.has("totalMeters")) {
                val expM = expected.getInt("totalMeters")
                val actM = parsed?.totalDistanceKm?.let { (it * 1000.0).roundToInt() }
                if (actM == null || abs(actM - expM) > 100) {
                    regressions++
                    failures += "$id: totalMeters esperado=$expM atual=$actM"
                }
            }
            if (expected.has("durationSeconds")) {
                val expS = expected.getInt("durationSeconds")
                val pMin = parsed?.pickupMinutes ?: 0.0
                val dMin = parsed?.dropoffMinutes ?: 0.0
                val actS = if (parsed?.pickupMinutes != null || parsed?.dropoffMinutes != null) {
                    ((pMin + dMin) * 60.0).roundToInt()
                } else null
                if (actS == null || abs(actS - expS) > 60) {
                    regressions++
                    failures += "$id: durationSeconds esperado=$expS atual=$actS"
                }
            }
            if (expected.has("hasMultipleStops")) {
                val expStops = expected.getBoolean("hasMultipleStops")
                val actStops = parsed?.hasMultipleStops == true
                if (expStops != actStops) {
                    regressions++
                    failures += "$id: hasMultipleStops esperado=$expStops atual=$actStops"
                }
            }
            if (expected.has("hasRiskAreaBadge")) {
                val expRisk = expected.getBoolean("hasRiskAreaBadge")
                val actRisk = parsed?.hasRiskAreaBadge == true
                if (expRisk != actRisk) {
                    regressions++
                    failures += "$id: hasRiskAreaBadge esperado=$expRisk atual=$actRisk"
                }
            }
            if (expected.has("cardPricePerKm")) {
                val expCardKm = expected.getDouble("cardPricePerKm")
                val actCardKm = parsed?.cardPricePerKm
                if (actCardKm == null || abs(actCardKm - expCardKm) > 0.01) {
                    regressions++
                    failures += "$id: cardPricePerKm esperado=$expCardKm atual=$actCardKm"
                }
            }
        }

        assertEquals(
            "Gate Moto 0/${fixtures.size} violado ($regressions regressoes):\n${failures.joinToString("\n")}",
            0,
            regressions
        )
    }
}
