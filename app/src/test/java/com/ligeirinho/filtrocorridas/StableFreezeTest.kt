package com.ligeirinho.filtrocorridas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * Trava SHA-256 dos 24 arquivos congelados do nucleo de producao Uber Moto / 99 Moto.
 * Qualquer edicao acidental em qualquer um destes 24 arquivos falha o CI imediatamente.
 * Hashes calculados sobre UTF-8 com fim de linha LF canonico (`\r\n` -> `\n`) para estabilidade Windows/Linux.
 */
class StableFreezeTest {

    private val frozenSha256: Map<String, String> = linkedMapOf(
        // driver/ (4)
        "driver/UberCaptureModule.kt" to "300f21268d7a639788d74f0b7e37e26d0c380775ad21b4f14f010eabf5ba01a0",
        "driver/NineNineCaptureModule.kt" to "3b3e0e6185fb119a357cd9a18a08174db0efc70a6bc8b3d160e85800c86ce47f",
        "driver/AppCaptureRouter.kt" to "647950e85f899f333c7368ed7aaf35f2431a7b3ee45b8760f2fb663eb5c0030d",
        "driver/DriverCaptureModules.kt" to "d58bbfa3b05e6b2f7493276d03a6ae2940193e55c363186548f3e6af5a66fae1",
        // engine/ (13)
        "engine/RideOfferParser.kt" to "ed740b846ab00a1b390c872ce6d93f4c10a4ec7c1fca0108fdcfd20269ae1f1b",
        "engine/OfferCycleGuard.kt" to "b1b3773b7190dfae0d9c5b15a212c08ce193c921cd9bad60a86c565a6be784dc",
        "engine/DualRideCoordinator.kt" to "663c71c45e563783ffea023c12173ea05389432347d5b03a3291da7fbb12e96f",
        "engine/RideLedgerTracker.kt" to "3ce636119b931fecd7a8793547e5afd455f042fe14f8ef587f65694d938b011b",
        "engine/AreaEvaluator.kt" to "e4c77602560c82a01974f519af5c742e21baf9e70c84c23bd90c9242fa224a92",
        "engine/TrafficCheck.kt" to "70c9be72b146a1b46908d0e5794517df780a16c2c62732acfe78b560e79c505c",
        "engine/LocationRules.kt" to "c4bf245f52d5c28a75540839e611dc8f7f4e07a68a1bfae7648cbc3fe970ede6",
        "engine/ParsedRideOffer.kt" to "d3e3a8f328c441aab8bc2134d25b9fe4b22b1b3c78aea8c9f649150a6e494064",
        "engine/ChainPlanner.kt" to "6a00e21739a0cfe70aecc6b5d7a7c91c0bda9f699f32fff8d6f103719925853b",
        "engine/BlockedPlaces.kt" to "df63e95de47b6f5eccbac6e914e08d2df8504dd9cb182737fc192c2893d1226b",
        "engine/CounterOfferFlow.kt" to "2680c69e64af2d59a4d2956f6c8d6b88b6390091ff8c335fac51a5a15571d355",
        "engine/NegotiationAdvisor.kt" to "3e86cf7a5ab703cc6714fe4a0407a63670565b3a5972a3617b97e07a392b9198",
        "engine/FuelCalculator.kt" to "af40934b8677c5c307bc6e079b5c7d6b827c21d144ea17aa86cf5573ec7a87cd",
        // service/ (4)
        "service/ServiceTaps.kt" to "ab7d517e7ec6cc17bacf81a86667ceba8972a91ca33b3acf21b3c58e531e44eb",
        "service/ServiceNegocia.kt" to "6f10b6e43b84be322f292bd4142425ad83b34d5c63538ff4f4bf219e6e5963cd",
        "service/ServiceScreenCapture.kt" to "9c1d535c73c1da854757e2c77869121aa5759bad8498c1ea90c3de47e4f5a47f",
        "service/AutoActionDelay.kt" to "2ffa4d53980c64c275f23967491f2f77d12ed8cf545faa6760029cbb9b679bcc",
        // storage/ (1)
        "storage/EarningsStore.kt" to "3dd55f8005c669c9761b39ae241893b58d627a355154a77cc85cf24713520a44",
        // voice/ (2)
        "voice/OfflineVoiceListener.kt" to "653a638c1fb340eeb268ebffd4ab593a7674b4203840fa6d83aec30e7d4c6922",
        "voice/RouteAlertPlayer.kt" to "5ef035b5324aa72a1f544bb05237f8da8b954bce58834d3e1cc6f88f81bcdba0"
    )

    private fun resolveMainPkgRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".").canonicalFile
        val candidates = listOf(
            File(cwd, "src/main/java/com/ligeirinho/filtrocorridas"),
            File(cwd, "app/src/main/java/com/ligeirinho/filtrocorridas"),
            File(cwd.parentFile ?: cwd, "app/src/main/java/com/ligeirinho/filtrocorridas")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Nao foi possivel localizar app/src/main/java/com/ligeirinho/filtrocorridas a partir de $cwd")
    }

    private fun sha256CanonicalLf(file: File): String {
        val raw = file.readBytes()
        val normalized = String(raw, Charsets.UTF_8).replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized)
        return digest.joinToString("") { "%02x".format(it) }
    }

    @Test
    fun all24FrozenMotoFilesRemainByteIdentical() {
        assertEquals("A trava deve cobrir exatamente 24 arquivos congelados", 24, frozenSha256.size)
        val pkgRoot = resolveMainPkgRoot()
        val mismatches = mutableListOf<String>()
        for ((relPath, expectedHash) in frozenSha256) {
            val f = File(pkgRoot, relPath)
            assertTrue("Arquivo congelado ausente: ${f.path}", f.isFile)
            val actualHash = sha256CanonicalLf(f)
            if (actualHash != expectedHash) {
                mismatches += "$relPath (esperado=$expectedHash, atual=$actualHash)"
            }
        }
        assertTrue(
            "VIOLACAO DE FREEZE! Arquivos congelados de Uber/99 Moto alterados:\n${mismatches.joinToString("\n")}",
            mismatches.isEmpty()
        )
    }
}
