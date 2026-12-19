package com.ligeirinho.filtrocorridas.platforms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferObservationDedupTest {

    private fun makeOffer(
        cents: Int = 1250,
        meters: Int = 3200,
        durationSec: Int? = null,
        pickup: String = "Burger King",
        dropoff: String = "Rua das Flores, 240",
        orderId: String? = null,
        surface: OfferSurface = OfferSurface.SINGLE_CARD,
        cardIndex: Int = 0,
        cardBounds: OcrRect = OcrRect(40, 1200, 1040, 1900),
        completeness: ParseCompleteness = ParseCompleteness.COMPLETE
    ): PlatformCardOffer = PlatformCardOffer(
        platformId = PlatformId.IFOOD,
        exactPackage = PlatformProfileRegistry.PKG_IFOOD_DRIVER,
        profileId = PlatformProfileRegistry.IFOOD_PROFILE.profileId,
        domain = OfferDomain.FOOD_DELIVERY,
        surface = surface,
        cardBounds = cardBounds,
        explicitOrderId = orderId,
        payout = PayoutBreakdown(displayedTotalCents = cents, baseCents = cents),
        distance = DistanceSpec(totalMeters = meters, source = DistanceSource.EXPLICIT_TOTAL),
        duration = if (durationSec != null) {
            DurationSpec(totalSeconds = durationSec, source = DurationSource.EXPLICIT_TOTAL)
        } else {
            DurationSpec.MISSING
        },
        stops = listOf(
            StopPoint(StopKind.PICKUP, label = pickup, address = AddressSpec(pickup, AddressPrecision.BAIRRO_ONLY)),
            StopPoint(StopKind.DROPOFF, address = AddressSpec(dropoff, AddressPrecision.EXACT_STREET))
        ),
        completeness = completeness,
        cardIndex = cardIndex
    )

    private fun makeObs(
        frameId: Long,
        tsMs: Long,
        gen: Long = 1L,
        windowId: Int = 10,
        pkg: String = PlatformProfileRegistry.PKG_IFOOD_DRIVER,
        quality: ObservationQuality = ObservationQuality.GOOD,
        hasLines: Boolean = true
    ): PlatformScreenObservation = PlatformScreenObservation(
        sessionGen = gen,
        frameId = frameId,
        monotonicMs = tsMs,
        exactPackage = pkg,
        windowId = windowId,
        windowLayer = 5,
        rotation = 0,
        screenWidth = 1080,
        screenHeight = 2400,
        windowBounds = OcrRect(0, 0, 1080, 2400),
        cropBounds = OcrRect(0, 0, 1080, 2400),
        ocrLines = if (hasLines) listOf(OcrLine("R$ 12,50", OcrRect(60, 1300, 300, 1380))) else emptyList(),
        quality = quality
    )

    private fun makeResult(
        offers: List<PlatformCardOffer>,
        completeness: ParseCompleteness = if (offers.isEmpty()) ParseCompleteness.NON_OFFER else ParseCompleteness.COMPLETE,
        negative: Boolean = false
    ): PlatformExtractionResult = PlatformExtractionResult(
        profileId = PlatformProfileRegistry.IFOOD_PROFILE.profileId,
        platformId = PlatformId.IFOOD,
        completeness = completeness,
        offers = offers,
        isConfirmedNegativeScreen = negative
    )

    @Test
    fun centavosPriceUpdateUpdatesSameCardInPlace() {
        val dedup = OfferObservationDedup()

        val d1 = dedup.processFrame(makeObs(1, 1000), makeResult(listOf(makeOffer(cents = 1250))))
        assertEquals(1, d1.events.size)
        assertEquals(OfferCardEventType.NEW_OFFER, d1.events[0].type)
        val firstId = d1.events[0].instanceId
        assertTrue(d1.shouldShowOverlay)

        // Sub-threshold noise (3 centavos < 5) -> sem evento novo
        val dNoise = dedup.processFrame(makeObs(2, 3000), makeResult(listOf(makeOffer(cents = 1253))))
        assertTrue(dNoise.events.isEmpty())
        assertEquals(firstId, dNoise.activeCards[0].instanceId)

        // Mudanca de >= 5 centavos (12,50 -> 12,55) -> atualiza MESMO cartao in-place!
        val d2 = dedup.processFrame(makeObs(3, 5000), makeResult(listOf(makeOffer(cents = 1255))))
        assertEquals(1, d2.events.size)
        assertEquals(OfferCardEventType.UPDATED_PRICE, d2.events[0].type)
        assertEquals(firstId, d2.events[0].instanceId)
        assertEquals(2, d2.events[0].card.revision)
        assertEquals(1255, d2.activeCards[0].offer.payout.primaryCents)
    }

    @Test
    fun progressiveUpgradeFromMissingEtaToPresentEtaUpdatesSameCardInPlace() {
        val dedup = OfferObservationDedup()

        val d1 = dedup.processFrame(makeObs(1, 1000), makeResult(listOf(makeOffer(durationSec = null))))
        val id = d1.events[0].instanceId
        assertEquals(null, d1.activeCards[0].offer.hourlyRateReais)

        val d2 = dedup.processFrame(makeObs(2, 3000), makeResult(listOf(makeOffer(durationSec = 1200))))
        assertEquals(1, d2.events.size)
        assertEquals(OfferCardEventType.UPDATED_ENRICHED, d2.events[0].type)
        assertEquals(id, d2.events[0].instanceId)
        assertEquals(2, d2.events[0].card.revision)
        assertEquals(37.5, d2.activeCards[0].offer.hourlyRateReais!!, 0.01)
    }

    @Test
    fun confirmedNegativeScreenAndTwoAbsentFramesResetAndReEmitIdenticalOfferAsNew() {
        val dedup = OfferObservationDedup()
        val offer = makeOffer(cents = 1400, meters = 3500)

        // 1. Primeira aparicao
        val d1 = dedup.processFrame(makeObs(1, 1000), makeResult(listOf(offer)))
        val id1 = d1.events[0].instanceId

        // 2. Tela negativa confirmada -> reset IMEDIATO
        val dNeg = dedup.processFrame(makeObs(2, 3000), makeResult(emptyList(), negative = true))
        assertTrue(dNeg.shouldHideOverlay)
        assertFalse(dNeg.shouldShowOverlay)
        assertEquals(listOf(id1), dNeg.clearedInstanceIds)

        // 3. Oferta IDENTICA retorna apos desaparecimento -> emitida como NOVA oferta (novo instanceId!)
        val dReturn = dedup.processFrame(makeObs(3, 5000), makeResult(listOf(offer)))
        assertEquals(1, dReturn.events.size)
        assertEquals(OfferCardEventType.NEW_OFFER, dReturn.events[0].type)
        val id2 = dReturn.events[0].instanceId
        assertNotEquals("Oferta identica apos desaparecimento deve gerar nova instancia", id1, id2)

        // 4. Dois quadros validos consecutivos ausentes -> expira somente no 2o
        val dAbs1 = dedup.processFrame(makeObs(4, 7000), makeResult(emptyList(), negative = false))
        assertTrue(dAbs1.clearedInstanceIds.isEmpty())
        assertTrue(dAbs1.shouldHideOverlay)

        val dAbs2 = dedup.processFrame(makeObs(5, 9000), makeResult(emptyList(), negative = false))
        assertEquals(listOf(id2), dAbs2.clearedInstanceIds)

        // 5. Retorno apos 2 quadros ausentes -> NOVA oferta novamente!
        val dReturn2 = dedup.processFrame(makeObs(6, 11000), makeResult(listOf(offer)))
        assertEquals(1, dReturn2.events.size)
        assertEquals(OfferCardEventType.NEW_OFFER, dReturn2.events[0].type)
        assertNotEquals(id2, dReturn2.events[0].instanceId)
    }

    @Test
    fun windowChangeResetsImmediately() {
        val dedup = OfferObservationDedup()
        val offer = makeOffer(cents = 1500)

        val d1 = dedup.processFrame(makeObs(1, 1000, windowId = 10), makeResult(listOf(offer)))
        val id1 = d1.events[0].instanceId

        val d2 = dedup.processFrame(makeObs(2, 3000, windowId = 99), makeResult(listOf(offer)))
        assertEquals(listOf(id1), d2.clearedInstanceIds)
        assertEquals(OfferCardEventType.NEW_OFFER, d2.events[0].type)
        assertNotEquals(id1, d2.events[0].instanceId)
    }

    @Test
    fun isolatedBlankOrFailedOcrFrameHidesOverlayWithoutDuplicatingOnRecovery() {
        val dedup = OfferObservationDedup()
        val offer = makeOffer(cents = 1600)

        val d1 = dedup.processFrame(makeObs(1, 1000), makeResult(listOf(offer)))
        val id1 = d1.events[0].instanceId

        // Quadro vazio / falha isolada de OCR: oculta o overlay, mas NAO destroi a identidade!
        val dEmpty = dedup.processFrame(
            makeObs(2, 3000, quality = ObservationQuality.EMPTY, hasLines = false),
            makeResult(emptyList(), negative = false)
        )
        assertTrue(dEmpty.shouldHideOverlay)
        assertFalse(dEmpty.shouldShowOverlay)
        assertTrue(dEmpty.suspendedByEmptyOrFailure)
        assertTrue(dEmpty.clearedInstanceIds.isEmpty())

        // Mesma oferta volta no quadro seguinte -> reexibe o MESMO cartao com ZERO evento duplicado!
        val dRecovered = dedup.processFrame(makeObs(3, 5000), makeResult(listOf(offer)))
        assertTrue(dRecovered.shouldShowOverlay)
        assertTrue("Nao pode duplicar evento apos frame vazio isolado", dRecovered.events.isEmpty())
        assertEquals(id1, dRecovered.activeCards[0].instanceId)
    }
}
