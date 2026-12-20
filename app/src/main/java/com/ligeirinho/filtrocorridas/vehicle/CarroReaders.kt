package com.ligeirinho.filtrocorridas.vehicle

import com.ligeirinho.filtrocorridas.engine.ParsedRideOffer
import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.*

/**
 * Layouts independentes de Carro (UberX, Comfort, Black, 99Pop, 99Plus, 99 Negocia).
 * Delegam inicialmente ao parser validado sem heurísticas não verificadas, permitindo
 * evolução e calibração exclusiva de Carro sem tocar no módulo Moto.
 */
internal class CarroUberLayout : DriverLayout {
    override fun interpret(frame: DriverFrame, original: ParsedRideOffer?): ParsedRideOffer? = original
}

internal class CarroNineNineLayout : DriverLayout {
    override fun interpret(frame: DriverFrame, original: ParsedRideOffer?): ParsedRideOffer? = original
}

internal fun carroReaders() = VehicleReaders(
    vehicle = VehicleProfile.CARRO,
    uber = CarroUberLayout(),
    nineNine = CarroNineNineLayout(),
    extractors = mapOf(
        PlatformId.IFOOD to DeliverySingleCardExtractor(),
        PlatformId.KEETA to DeliverySingleCardExtractor(),
        PlatformId.INDRIVE to InDriveExtractor(),
        PlatformId.URBANO_NORTE to WhiteLabelRideExtractor(),
        PlatformId.LADY_DRIVER to WhiteLabelRideExtractor(),
        PlatformId.MACHINE_WL to WhiteLabelRideExtractor(),
        PlatformId.FABRICA704_WL to WhiteLabelRideExtractor(),
        PlatformId.UBER_DELIVERY to DeliverySingleCardExtractor(),
        PlatformId.NINE_NINE_FOOD to DeliverySingleCardExtractor(),
        PlatformId.NINE_NINE_OPTIONS to InDriveExtractor()
    )
)
