package com.ligeirinho.filtrocorridas

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Rect
import com.ligeirinho.filtrocorridas.driver.CaptureMode
import com.ligeirinho.filtrocorridas.model.FilterConfig
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.DeliverySingleCardExtractor
import com.ligeirinho.filtrocorridas.platforms.InMemoryPlatformPreferencesStore
import com.ligeirinho.filtrocorridas.platforms.OcrLine
import com.ligeirinho.filtrocorridas.platforms.OcrRect
import com.ligeirinho.filtrocorridas.platforms.OfferSurface
import com.ligeirinho.filtrocorridas.platforms.PlatformId
import com.ligeirinho.filtrocorridas.platforms.PlatformProfileRegistry
import com.ligeirinho.filtrocorridas.platforms.PlatformReaderSettings
import com.ligeirinho.filtrocorridas.platforms.PlatformRulesConfig
import com.ligeirinho.filtrocorridas.platforms.PlatformScreenObservation
import com.ligeirinho.filtrocorridas.platforms.PlatformTextParsing
import com.ligeirinho.filtrocorridas.platforms.WhiteLabelRideExtractor
import com.ligeirinho.filtrocorridas.service.DriverAdaptiveOcr
import com.ligeirinho.filtrocorridas.storage.ConfigRepository
import com.ligeirinho.filtrocorridas.vehicle.VehicleReaders
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptationAndFlexibilityTest {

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
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (cleared) map.clear()
                removed.forEach { map.remove(it) }
                map.putAll(pending)
            }
        }
    }

    private fun fakeContext(prefs: InMemoryPrefs, tmpDir: File): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        override fun getExternalFilesDir(type: String?): File = tmpDir
        override fun getFilesDir(): File = tmpDir
    }

    private fun obs(pkg: String, lines: List<OcrLine>, w: Int = 1080, h: Int = 2400) = PlatformScreenObservation(
        sessionGen = 1L,
        frameId = 1L,
        monotonicMs = 1_000L,
        exactPackage = pkg,
        windowId = 1,
        windowLayer = 1,
        rotation = 0,
        screenWidth = w,
        screenHeight = h,
        windowBounds = OcrRect(0, 0, w, h),
        cropBounds = OcrRect(0, 0, w, h),
        ocrLines = lines
    )

    @Test
    fun adaptiveOcrDefaultsToTrueForCarroAndFalseForMoto() {
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "lig-adapt-${System.nanoTime()}").apply { mkdirs() }
        try {
            val prefs = InMemoryPrefs()
            ConfigRepository.invalidateCache()
            val repo = ConfigRepository(fakeContext(prefs, tmpDir))

            // Moto permanece false por padrão
            assertFalse(repo.load().adaptiveDriverOcrEnabled)

            // Carro liga automaticamente por padrão sem mexer em Moto
            repo.switchVehicleProfile(VehicleProfile.CARRO)
            assertTrue(repo.load().adaptiveDriverOcrEnabled)

            // Ao desligar manualmente em Carro, escolha é respeitada
            repo.save(repo.load().copy(adaptiveDriverOcrEnabled = false))
            ConfigRepository.invalidateCache()
            assertFalse(repo.load().adaptiveDriverOcrEnabled)

            // Moto continua intacta (false)
            repo.switchVehicleProfile(VehicleProfile.MOTO)
            assertFalse(repo.load().adaptiveDriverOcrEnabled)
        } finally {
            ConfigRepository.invalidateCache()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun computeSafeCropSupportsSingle99ForMotoAndCarroAndPreservesFullscreen() {
        val splitRight = OcrRect(540, 0, 1080, 2400)
        val fullscreen = OcrRect(0, 0, 1080, 2400)
        // Flag desligada mantém tela inteira
        assertEquals(
            fullscreen,
            DriverAdaptiveOcr.computeSafeCrop(1080, 2400, CaptureMode.SINGLE_99, null, splitRight, allowSingle99Crop = false)
        )
        // Moto e Carro com allowSingle99Crop = true: recorta para a janela da 99 em split-screen
        assertEquals(
            splitRight,
            DriverAdaptiveOcr.computeSafeCrop(1080, 2400, CaptureMode.SINGLE_99, null, splitRight, allowSingle99Crop = true)
        )
        // Tela cheia com allowSingle99Crop = true preserva frame inteiro
        assertEquals(
            fullscreen,
            DriverAdaptiveOcr.computeSafeCrop(1080, 2400, CaptureMode.SINGLE_99, null, fullscreen, allowSingle99Crop = true)
        )
        // DUAL sempre mantém tela inteira para nunca esconder o outro app
        assertEquals(
            fullscreen,
            DriverAdaptiveOcr.computeSafeCrop(1080, 2400, CaptureMode.DUAL, splitRight, splitRight, allowSingle99Crop = true)
        )
    }

    @Test
    fun motoReadsUnicodeNbspInUberAndNineNineOffers() {
        val moto = VehicleReaders.create(VehicleProfile.MOTO)
        val cfg = FilterConfig(vehicleProfile = VehicleProfile.MOTO, uberModuleEnabled = true, nineNineModuleEnabled = true)
        val w = 1080
        val h = 2400
        fun line(text: String, y: Int, x: Int = 65, end: Int = 910, size: Int = 20) =
            text to Rect().apply {
                left = w * x / 1000; right = w * end / 1000
                top = h * y / 1000; bottom = h * (y + size) / 1000
            }

        val uberNbspLines = listOf(
            line("R$ 127,50", 45, 320, 690),
            line("Uber\u00A0Moto", 460, 65, 380),
            line("Exclusivo", 460, 405, 690),
            line("R$\u00A014,90", 500, 65, 570, 38),
            line("Est.\u202Fde\u2007R$\u00A02,48/km", 552),
            line("4,94 (211)", 610),
            line("4 min (1,5 km)", 660),
            line("Rua das Flores, 100 - Centro", 695),
            line("12 min (4,5 km)", 755),
            line("Rua das Palmeiras, 70 - Centro", 790),
            line("Aceitar", 895)
        )
        val uberRide = moto.parseOrderedLines(uberNbspLines, null, w, h, cfg, "UBER")
        assertNotNull(uberRide)
        assertTrue(uberRide!!.isRideOffer)
        assertEquals(14.90, uberRide.ridePrice!!, 0.001)
        assertEquals(6.0, uberRide.totalDistanceKm!!, 0.001)
    }

    @Test
    fun motoTallCardRecoversPriceOnlyWhenNullAndNeverOverridesFrozenPrice() {
        val moto = VehicleReaders.create(VehicleProfile.MOTO)
        val cfg = FilterConfig(vehicleProfile = VehicleProfile.MOTO, uberModuleEnabled = true, nineNineModuleEnabled = true)

        fun buildScene(cat: String, start: Int, w: Int, h: Int, priceText: String, rateText: String, priceX: Int = 65, priceEnd: Int = 570): List<Pair<String, Rect?>> {
            val isUber = !cat.startsWith("99")
            fun line(text: String, y: Int, x: Int = 65, end: Int = 910, size: Int = 20) =
                text to Rect().apply {
                    left = w * x / 1000; right = w * end / 1000
                    top = h * y / 1000; bottom = h * (y + size) / 1000
                }
            return buildList {
                add(line("R$ 127,50", 45, 320, 690))
                add(line(cat, start, 65, 380))
                if (isUber) add(line("Exclusivo", start, 405, 690))
                add(line(priceText, start + 40, priceX, priceEnd, 38))
                add(line(rateText, start + 92))
                if (!isUber) add(line("0% de Taxa99 semanal", start + 120))
                add(line(if (isUber) "4,94 (211)" else "4,94 • 211 corridas", start + 150))
                add(line("4 min (1,5 km)", 660))
                add(line("Rua das Flores, 100 - Centro", 695))
                add(line("12 min (6,5 km)", 755))
                add(line("Rua das Palmeiras, 70 - Centro", 790))
                add(line("Aceitar", 895))
            }
        }

        // 1) Tall card Uber Moto em retrato -> congelado devolve ridePrice == null -> Moto recupera R$ 24,00
        val frozenUber = com.ligeirinho.filtrocorridas.driver.AppCaptureRouter.parseOrderedLines(
            buildScene("Uber Moto", start = 140, w = 1080, h = 2400, priceText = "R$ 24,00", rateText = "Est. de R$ 3,00/km"),
            null, 1080, 2400, cfg, "UBER"
        )
        assertNull(frozenUber?.ridePrice)
        val recoveredUber = moto.parseOrderedLines(
            buildScene("Uber Moto", start = 140, w = 1080, h = 2400, priceText = "R$ 24,00", rateText = "Est. de R$ 3,00/km"),
            null, 1080, 2400, cfg, "UBER"
        )
        assertEquals(24.0, recoveredUber?.ridePrice)
        assertEquals(3.0, recoveredUber!!.pricePerKm!!, 0.01)

        // 2) Tall card 99 Moto em paisagem/split -> preço além de title.right (912px), mas dentro da tolerância horizontal (<= width/3)
        val recovered99 = moto.parseOrderedLines(
            buildScene("99 Moto", start = 140, w = 2400, h = 1080, priceText = "R$ 24,00", rateText = "R$ 3,00/km", priceX = 390, priceEnd = 580),
            null, 2400, 1080, cfg, "99"
        )
        assertEquals(24.0, recovered99?.ridePrice)

        // 3) Conflito matemático -> abstém
        val conflict = moto.parseOrderedLines(
            buildScene("Uber Moto", start = 140, w = 1080, h = 2400, priceText = "R$ 42,00", rateText = "Est. de R$ 3,00/km"),
            null, 1080, 2400, cfg, "UBER"
        )
        assertNull(conflict?.ridePrice)

        // 4) Cartão normal onde o leitor congelado já leu preço -> devolve original intacto (não sobrescreve)
        val normalLines = buildScene("Uber Moto", start = 460, w = 1080, h = 2400, priceText = "R$ 24,00", rateText = "Est. de R$ 3,00/km")
        val normalFrozen = com.ligeirinho.filtrocorridas.driver.AppCaptureRouter.parseOrderedLines(
            normalLines, null, 1080, 2400, cfg, "UBER"
        )
        val normalMoto = moto.parseOrderedLines(normalLines, null, 1080, 2400, cfg, "UBER")
        assertNotNull(normalFrozen?.ridePrice)
        assertEquals(normalFrozen, normalMoto)
    }

    @Test
    fun motoAndCarroShareIdenticalMultiplatformExtractorTypes() {
        val moto = VehicleReaders.create(VehicleProfile.MOTO)
        val carro = VehicleReaders.create(VehicleProfile.CARRO)
        assertEquals(PlatformId.entries.toSet(), moto.extractors.keys)
        assertEquals(moto.extractors.keys, carro.extractors.keys)
        for (id in PlatformId.entries) {
            assertEquals(
                "Extractor class mismatch for $id",
                moto.extractors.getValue(id)::class,
                carro.extractors.getValue(id)::class
            )
        }
    }

    @Test
    fun carroLandscapeTallCardRecoversPriceWithMathGuard() {
        val carro = VehicleReaders.create(VehicleProfile.CARRO)
        val cfg = FilterConfig(vehicleProfile = VehicleProfile.CARRO, uberModuleEnabled = true, nineNineModuleEnabled = true)
        val w = 2400
        val h = 1080
        fun line(text: String, y: Int, x: Int, end: Int, size: Int = 24) =
            text to Rect().apply {
                left = w * x / 1000; right = w * end / 1000
                top = h * y / 1000; bottom = h * (y + size) / 1000
            }
        val lines = listOf(
            line("UberX", 140, 500, 620),
            line("R$ 24,00", 190, 630, 820, 48), // deslocado à direita em paisagem/split
            line("Est. de R$ 3,00/km", 260, 500, 780),
            line("4,95 (180)", 320, 500, 700),
            line("4 min (1,5 km)", 660, 500, 780),
            line("Rua das Flores, 100 - Centro", 700, 500, 900),
            line("12 min (6,5 km)", 755, 500, 780),
            line("Rua das Palmeiras, 70 - Centro", 795, 500, 900),
            line("Aceitar", 895, 500, 900)
        )
        val ride = carro.parseOrderedLines(lines, null, w, h, cfg, "UBER")
        assertNotNull(ride)
        assertEquals(24.0, ride!!.ridePrice)

        // Preço fora da matemática (R$ 42 vs R$ 3,00/km * 8 km) -> abstém
        val badLines = lines.map { (t, r) -> if (t == "R$ 24,00") "R$ 42,00" to r else t to r }
        val badRide = carro.parseOrderedLines(badLines, null, w, h, cfg, "UBER")
        assertNull(badRide?.ridePrice)
    }

    @Test
    fun safeDeclarativeRemoteRegexesParseAndRejectReDoS() {
        assertTrue(PlatformRulesConfig.isSafeDeclarativeRegex("""valor:\s*(\d+,\d{2})"""))
        assertFalse(PlatformRulesConfig.isSafeDeclarativeRegex("(a+)+"))
        assertFalse(PlatformRulesConfig.isSafeDeclarativeRegex("no_capture_group"))
        assertFalse(PlatformRulesConfig.isSafeDeclarativeRegex("""(?<=x)(\d+)"""))
        assertFalse(PlatformRulesConfig.isSafeDeclarativeRegex("""(\d+)\1"""))

        val raw = """
            {
              "version": 3,
              "overrides": {
                "IFOOD": {
                  "extraPriceRegexes": ["valor:\\s*(\\d+,\\d{2})", "(a+)+"],
                  "extraDistanceRegexes": ["dist:\\s*(\\d+[.,]?\\d*)\\s*km"],
                  "extraDurationRegexes": ["tempo:\\s*(\\d+)\\s*m"]
                }
              }
            }
        """.trimIndent()
        val parsed = PlatformRulesConfig.parseSafeJson(raw)
        val reg = parsed.applyToRegistry(PlatformProfileRegistry.default())
        val ifood = reg.findByPlatform(PlatformId.IFOOD)!!

        assertEquals(listOf("""valor:\s*(\d+,\d{2})"""), ifood.extraPriceRegexes)
        assertEquals(listOf("""dist:\s*(\d+[.,]?\d*)\s*km"""), ifood.extraDistanceRegexes)
        assertEquals(listOf("""tempo:\s*(\d+)\s*m"""), ifood.extraDurationRegexes)

        assertEquals(1690, PlatformTextParsing.extractMoneyMatchesWithExtras("valor: 16,90", ifood.extraPriceRegexes).single().cents)
        assertEquals(4200, PlatformTextParsing.extractDistancesMetersWithExtras("dist: 4,2 km", ifood.extraDistanceRegexes).single())
        assertEquals(18 * 60, PlatformTextParsing.extractDurationsSecondsWithExtras("tempo: 18m", ifood.extraDurationRegexes).single())
    }

    @Test
    fun deliveryExtractorParsesMultiOfferListsForIfoodAndKeeta() {
        val extractor = DeliverySingleCardExtractor()
        val ifoodPool = extractor.extract(
            obs(
                PlatformProfileRegistry.PKG_IFOOD_DRIVER,
                listOf(
                    OcrLine("ROTAS DISPONÍVEIS", OcrRect(60, 140, 620, 200)),
                    // Card 1
                    OcrLine("R$ 13,50", OcrRect(60, 360, 320, 430)),
                    OcrLine("3,2 km em 14 min", OcrRect(360, 370, 760, 420)),
                    OcrLine("Coleta: Loja 1", OcrRect(60, 450, 560, 495)),
                    OcrLine("Pegar rota", OcrRect(120, 520, 960, 600)),
                    // Card 2
                    OcrLine("R$ 22,00", OcrRect(60, 960, 320, 1030)),
                    OcrLine("6,5 km em 25 min", OcrRect(360, 970, 760, 1020)),
                    OcrLine("Coleta: Loja 2", OcrRect(60, 1050, 560, 1095)),
                    OcrLine("Pegar rota", OcrRect(120, 1120, 960, 1200))
                )
            ),
            PlatformProfileRegistry.IFOOD_PROFILE
        )
        assertEquals(2, ifoodPool.offers.size)
        assertEquals(OfferSurface.MULTI_OFFER_LIST, ifoodPool.offers[0].surface)
        assertEquals(1350, ifoodPool.offers[0].payout.displayedTotalCents)
        assertEquals(2200, ifoodPool.offers[1].payout.displayedTotalCents)
        assertEquals(14 * 60, ifoodPool.offers[0].duration.totalSeconds)
        assertEquals(25 * 60, ifoodPool.offers[1].duration.totalSeconds)

        // Keeta Billboard com 2 CTAs "Quero esse"
        val keetaPool = extractor.extract(
            obs(
                PlatformProfileRegistry.PKG_KEETA_COURIER,
                listOf(
                    OcrLine("R$ 10,00", OcrRect(60, 400, 320, 470)),
                    OcrLine("2,0 km total", OcrRect(360, 410, 680, 460)),
                    OcrLine("Quero esse", OcrRect(120, 520, 960, 600)),
                    OcrLine("R$ 15,50", OcrRect(60, 1000, 320, 1070)),
                    OcrLine("3,8 km total", OcrRect(360, 1010, 680, 1060)),
                    OcrLine("Quero esse", OcrRect(120, 1120, 960, 1200))
                )
            ),
            PlatformProfileRegistry.KEETA_PROFILE
        )
        assertEquals(2, keetaPool.offers.size)
        assertEquals(1000, keetaPool.offers[0].payout.displayedTotalCents)
        assertEquals(1550, keetaPool.offers[1].payout.displayedTotalCents)
    }

    @Test
    fun whiteLabelExtractorTagsLadyDriverMultiRideBundle() {
        val wl = WhiteLabelRideExtractor()
        val res = wl.extract(
            obs(
                PlatformProfileRegistry.PKG_LADY_DRIVER,
                listOf(
                    OcrLine("R$ 160,00", OcrRect(60, 1180, 420, 1260)),
                    OcrLine("3 viagens", OcrRect(60, 1280, 360, 1330)),
                    OcrLine("18,0 km", OcrRect(420, 1280, 680, 1330)),
                    OcrLine("Rua das Rosas, 50 - Centro", OcrRect(60, 1360, 740, 1410)),
                    OcrLine("Aceitar", OcrRect(120, 1920, 960, 2030))
                )
            ),
            PlatformProfileRegistry.LADY_DRIVER_PROFILE
        )
        assertEquals(1, res.offers.size)
        val offer = res.offers.single()
        assertEquals(3, offer.orderCount)
        assertTrue(offer.isStackedOrder)
        assertTrue(offer.warnings.any { it.contains("3 viagens") })
    }

    @Test
    fun customRegionalPackagesStayVehicleScopedAndBlockProtectedApps() {
        val store = InMemoryPlatformPreferencesStore()
        val moto = PlatformReaderSettings(store, VehicleProfile.MOTO)
        val carro = PlatformReaderSettings(store, VehicleProfile.CARRO)

        assertFalse(carro.addCustomRegionalPackage("com.ubercab.driver", PlatformId.MACHINE_WL))
        assertFalse(carro.addCustomRegionalPackage("com.app99.driver", PlatformId.FABRICA704_WL))
        assertFalse(carro.addCustomRegionalPackage("com.google.android.apps.maps", PlatformId.MACHINE_WL))
        assertFalse(carro.addCustomRegionalPackage("invalid pkg", PlatformId.MACHINE_WL))
        assertTrue(carro.addCustomRegionalPackage("br.com.coop.taxi.driver", PlatformId.MACHINE_WL))

        // Isolado em CARRO
        assertEquals(1, carro.getCustomRegionalBindings().size)
        assertTrue(moto.getCustomRegionalBindings().isEmpty())

        val updatedRegistry = carro.applyCustomRegionalBindings(PlatformProfileRegistry.default())
        assertEquals(PlatformId.MACHINE_WL, updatedRegistry.findPrimaryByExactPackage("br.com.coop.taxi.driver")?.platformId)

        carro.removeCustomRegionalPackage("br.com.coop.taxi.driver")
        assertTrue(carro.getCustomRegionalBindings().isEmpty())
    }
}
