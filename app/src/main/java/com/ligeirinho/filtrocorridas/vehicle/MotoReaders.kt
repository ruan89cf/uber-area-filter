package com.ligeirinho.filtrocorridas.vehicle

import com.ligeirinho.filtrocorridas.model.VehicleProfile
import com.ligeirinho.filtrocorridas.platforms.*

internal fun motoReaders() = VehicleReaders(
    vehicle = VehicleProfile.MOTO,
    uber = DriverLayout.Original(),
    nineNine = DriverLayout.Original(),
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
