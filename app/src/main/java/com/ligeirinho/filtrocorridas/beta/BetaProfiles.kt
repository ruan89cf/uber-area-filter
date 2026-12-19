package com.ligeirinho.filtrocorridas.beta

/**
 * Descritor tipado em Kotlin para uma plataforma experimental (sem JSON/schema runtime).
 */
data class BetaPlatformProfile(
    val profileId: String,
    val platformId: BetaPlatformId,
    val displayName: String,
    val packageBindings: List<PackageBinding>,
    val layoutFamily: LayoutFamily,
    val domain: OfferDomain,
    val surface: OfferSurface,
    val capabilities: DomainCapabilities,
    val currencyCode: String = "BRL",
    val distanceUnits: Set<String> = setOf("km", "m"),
    val readyForBetaPilot: Boolean,
    val positiveMarkers: List<String> = emptyList(),
    val negativeMarkers: List<String> = emptyList()
) {
    /** Verifica correspondencia exata e case-sensitive contra qualquer PackageBinding cadastrado. */
    fun matchesExactPackage(rawPackage: String?): Boolean {
        if (rawPackage.isNullOrEmpty()) return false
        return packageBindings.any { it.matches(rawPackage) }
    }
}

/**
 * Sink desacoplado de telemetria agregada para o integrador da Wave 3 plugar em UsageTelemetry
 * sem acoplar beta/ a account/ e sem jamais enviar texto de tela.
 */
interface BetaTelemetrySink {
    fun onBetaObservation(
        platformId: BetaPlatformId,
        parseOk: Boolean,
        incomplete: Boolean,
        hadError: Boolean,
        ocrMs: Long
    )

    companion object {
        val NOOP: BetaTelemetrySink = object : BetaTelemetrySink {
            override fun onBetaObservation(
                platformId: BetaPlatformId,
                parseOk: Boolean,
                incomplete: Boolean,
                hadError: Boolean,
                ocrMs: Long
            ) = Unit
        }
    }
}

/**
 * Registro tipado e imutavel das plataformas BETA.
 * Toda resolucao de pacote e estritamente case-sensitive e sem curingas.
 */
class BetaProfileRegistry(
    private val profiles: List<BetaPlatformProfile>
) {
    init {
        val seenIds = HashSet<String>()
        for (p in profiles) {
            require(seenIds.add(p.profileId)) { "profileId duplicado: ${p.profileId}" }
            for (binding in p.packageBindings) {
                require(!isProtectedStableDriverPackage(binding.exactPackage)) {
                    "Pacote protegido da camada estavel nao pode ser registrado na BETA: ${binding.exactPackage}"
                }
            }
        }
    }

    fun allProfiles(): List<BetaPlatformProfile> = profiles

    fun pilotReadyProfiles(): List<BetaPlatformProfile> = profiles.filter { it.readyForBetaPilot }

    fun findByPlatform(platformId: BetaPlatformId): BetaPlatformProfile? =
        profiles.firstOrNull { it.platformId == platformId }

    fun findByProfileId(profileId: String): BetaPlatformProfile? =
        profiles.firstOrNull { it.profileId == profileId }

    /**
     * Busca perfis por correspondencia EXATA e case-sensitive do pacote Android.
     * Nunca aplica lowercase(), contains() ou prefixo/curinga.
     */
    fun findByExactPackage(
        rawPackage: String?,
        onlyPilotReady: Boolean = false
    ): List<BetaPlatformProfile> {
        if (rawPackage.isNullOrEmpty()) return emptyList()
        if (isProtectedStableDriverPackage(rawPackage)) return emptyList()
        return profiles.filter { profile ->
            (!onlyPilotReady || profile.readyForBetaPilot) && profile.matchesExactPackage(rawPackage)
        }
    }

    fun findPrimaryByExactPackage(
        rawPackage: String?,
        onlyPilotReady: Boolean = false
    ): BetaPlatformProfile? = findByExactPackage(rawPackage, onlyPilotReady).firstOrNull()

    fun isKnownBetaPackage(rawPackage: String?, onlyPilotReady: Boolean = false): Boolean =
        findByExactPackage(rawPackage, onlyPilotReady).isNotEmpty()

    /**
     * Retorna uma nova instancia do registro acrescentando bindings explicitos verificados
     * (util para familias white-label Machine / Fabrica 704 sem curingas nem prefixos).
     */
    fun withAdditionalBindings(
        platformId: BetaPlatformId,
        additionalBindings: List<PackageBinding>
    ): BetaProfileRegistry {
        val target = findByPlatform(platformId)
            ?: throw IllegalArgumentException("Plataforma desconhecida: $platformId")
        for (binding in additionalBindings) {
            require(!isProtectedStableDriverPackage(binding.exactPackage)) {
                "Pacote protegido nao permitido na BETA: ${binding.exactPackage}"
            }
            require(binding.familyId == target.layoutFamily.familyId) {
                "familyId '${binding.familyId}' incompativel com '${target.layoutFamily.familyId}'"
            }
        }
        val existingExact = profiles
            .filter { it.platformId != platformId }
            .flatMap { it.packageBindings }
            .map { it.exactPackage }
            .toSet()
        for (binding in additionalBindings) {
            require(binding.exactPackage !in existingExact) {
                "Pacote '${binding.exactPackage}' ja vinculado a outra plataforma BETA"
            }
        }
        val updated = profiles.map { p ->
            if (p.platformId != platformId) {
                p
            } else {
                val merged = (p.packageBindings + additionalBindings).distinctBy { it.exactPackage }
                p.copy(packageBindings = merged)
            }
        }
        return BetaProfileRegistry(updated)
    }

    companion object {
        const val PKG_IFOOD_DRIVER = "br.com.ifood.driver.app"
        const val PKG_INDRIVE = "sinet.startup.inDriver"
        const val PKG_KEETA_COURIER = "com.sankuai.sailor.courier"
        const val PKG_URBANO_NORTE = "br.com.urbanonorte.taxi.drivermachine"
        const val PKG_LADY_DRIVER = "br.com.ladydriver.driver"

        /**
         * Pacotes da camada estavel (Uber/99) protegidos por denylist case-insensitive
         * para impedir qualquer sequestro ou sobreposicao com a BETA.
         */
        val STABLE_PROTECTED_PACKAGES: Set<String> = setOf(
            "com.ubercab.driver",
            "com.ubercab.driver.beta",
            "com.app99.driver",
            "com.taxis99.driver",
            "com.didiglobal.driver",
            "com.xiaojukeji.didi.brazil.driver"
        )

        fun isProtectedStableDriverPackage(rawPackage: String?): Boolean {
            if (rawPackage.isNullOrBlank()) return false
            val lower = rawPackage.lowercase()
            return lower in STABLE_PROTECTED_PACKAGES
        }

        val IFOOD_PROFILE = BetaPlatformProfile(
            profileId = "ifood_delivery_v1",
            platformId = BetaPlatformId.IFOOD,
            displayName = "iFood Entregador",
            packageBindings = listOf(
                PackageBinding(PKG_IFOOD_DRIVER, LayoutFamily.DELIVERY_SINGLE_CARD.familyId)
            ),
            layoutFamily = LayoutFamily.DELIVERY_SINGLE_CARD,
            domain = OfferDomain.FOOD_DELIVERY,
            surface = OfferSurface.SINGLE_CARD,
            capabilities = DomainCapabilities(
                hasPassengerRating = false,
                supportsStackedOrders = true,
                requiresDurationForHourlyRate = true,
                allowAutoActions = false
            ),
            currencyCode = "BRL",
            distanceUnits = setOf("km", "m"),
            readyForBetaPilot = true,
            positiveMarkers = listOf(
                "aceitar", "aceitar rota", "aceitar entrega", "nova entrega", "nova rota",
                "coleta", "retirada", "recusar", "rejeitar", "rota agrupada"
            ),
            negativeMarkers = listOf(
                "saldo", "carteira", "ganhos", "extrato", "historico", "repasse",
                "procurando pedidos", "aguardando pedidos", "ficar offline",
                "cheguei na coleta", "confirmar coleta", "confirmar entrega",
                "entrega cancelada", "pedido cancelado", "finalizar entrega"
            )
        )

        val INDRIVE_PROFILE = BetaPlatformProfile(
            profileId = "indrive_passenger_v1",
            platformId = BetaPlatformId.INDRIVE,
            displayName = "inDrive",
            packageBindings = listOf(
                PackageBinding(PKG_INDRIVE, LayoutFamily.MULTI_CARD_OFFER_LIST.familyId)
            ),
            layoutFamily = LayoutFamily.MULTI_CARD_OFFER_LIST,
            domain = OfferDomain.PASSENGER_RIDE,
            surface = OfferSurface.MULTI_OFFER_LIST,
            capabilities = DomainCapabilities(
                hasPassengerRating = true,
                supportsStackedOrders = false,
                requiresDurationForHourlyRate = true,
                allowAutoActions = false
            ),
            currencyCode = "BRL",
            distanceUnits = setOf("km", "m"),
            readyForBetaPilot = true,
            positiveMarkers = listOf(
                "aceitar", "aceitar por", "oferecer", "oferecer sua tarifa",
                "solicitacoes", "pedidos", "contraproposta"
            ),
            negativeMarkers = listOf(
                "meus ganhos", "saldo", "carteira", "historico", "minhas viagens",
                "nenhuma solicitacao", "sem corridas", "procurando corridas",
                "a caminho", "cheguei", "iniciar corrida", "finalizar corrida",
                "corrida cancelada", "configuracoes", "modo passageiro"
            )
        )

        val KEETA_PROFILE = BetaPlatformProfile(
            profileId = "keeta_delivery_v1",
            platformId = BetaPlatformId.KEETA,
            displayName = "Keeta Entregador",
            packageBindings = listOf(
                PackageBinding(PKG_KEETA_COURIER, LayoutFamily.DELIVERY_SINGLE_CARD.familyId)
            ),
            layoutFamily = LayoutFamily.DELIVERY_SINGLE_CARD,
            domain = OfferDomain.FOOD_DELIVERY,
            surface = OfferSurface.SINGLE_CARD,
            capabilities = DomainCapabilities(
                hasPassengerRating = false,
                supportsStackedOrders = true,
                requiresDurationForHourlyRate = true,
                allowAutoActions = false
            ),
            currencyCode = "BRL",
            distanceUnits = setOf("km", "m"),
            readyForBetaPilot = false,
            positiveMarkers = listOf("aceitar", "nova entrega", "coleta", "retirada", "recusar"),
            negativeMarkers = listOf("saldo", "carteira", "ganhos", "historico", "procurando pedidos")
        )

        val URBANO_NORTE_PROFILE = BetaPlatformProfile(
            profileId = "urbano_norte_wl_v1",
            platformId = BetaPlatformId.URBANO_NORTE,
            displayName = "Urbano Norte",
            packageBindings = listOf(
                PackageBinding(PKG_URBANO_NORTE, LayoutFamily.WHITE_LABEL_RIDE_CARD.familyId)
            ),
            layoutFamily = LayoutFamily.WHITE_LABEL_RIDE_CARD,
            domain = OfferDomain.PASSENGER_RIDE,
            surface = OfferSurface.SINGLE_CARD,
            capabilities = DomainCapabilities(
                hasPassengerRating = true,
                supportsStackedOrders = false,
                requiresDurationForHourlyRate = true,
                allowAutoActions = false
            ),
            currencyCode = "BRL",
            distanceUnits = setOf("km", "m"),
            readyForBetaPilot = false
        )

        val LADY_DRIVER_PROFILE = BetaPlatformProfile(
            profileId = "lady_driver_v1",
            platformId = BetaPlatformId.LADY_DRIVER,
            displayName = "Lady Driver",
            packageBindings = listOf(
                PackageBinding(PKG_LADY_DRIVER, LayoutFamily.WHITE_LABEL_RIDE_CARD.familyId)
            ),
            layoutFamily = LayoutFamily.WHITE_LABEL_RIDE_CARD,
            domain = OfferDomain.PASSENGER_RIDE,
            surface = OfferSurface.SINGLE_CARD,
            capabilities = DomainCapabilities(
                hasPassengerRating = true,
                supportsStackedOrders = false,
                requiresDurationForHourlyRate = true,
                allowAutoActions = false
            ),
            currencyCode = "BRL",
            distanceUnits = setOf("km", "m"),
            readyForBetaPilot = false
        )

        val MACHINE_WL_PROFILE = BetaPlatformProfile(
            profileId = "machine_wl_v1",
            platformId = BetaPlatformId.MACHINE_WL,
            displayName = "Machine (White-Label)",
            packageBindings = emptyList(),
            layoutFamily = LayoutFamily.WHITE_LABEL_RIDE_CARD,
            domain = OfferDomain.PASSENGER_RIDE,
            surface = OfferSurface.SINGLE_CARD,
            capabilities = DomainCapabilities(
                hasPassengerRating = true,
                supportsStackedOrders = false,
                requiresDurationForHourlyRate = true,
                allowAutoActions = false
            ),
            currencyCode = "BRL",
            distanceUnits = setOf("km", "m"),
            readyForBetaPilot = false
        )

        val FABRICA704_WL_PROFILE = BetaPlatformProfile(
            profileId = "fabrica704_wl_v1",
            platformId = BetaPlatformId.FABRICA704_WL,
            displayName = "Fábrica 704 (White-Label)",
            packageBindings = emptyList(),
            layoutFamily = LayoutFamily.WHITE_LABEL_RIDE_CARD,
            domain = OfferDomain.PASSENGER_RIDE,
            surface = OfferSurface.SINGLE_CARD,
            capabilities = DomainCapabilities(
                hasPassengerRating = true,
                supportsStackedOrders = false,
                requiresDurationForHourlyRate = true,
                allowAutoActions = false
            ),
            currencyCode = "BRL",
            distanceUnits = setOf("km", "m"),
            readyForBetaPilot = false
        )

        fun default(): BetaProfileRegistry = BetaProfileRegistry(
            listOf(
                IFOOD_PROFILE,
                INDRIVE_PROFILE,
                KEETA_PROFILE,
                URBANO_NORTE_PROFILE,
                LADY_DRIVER_PROFILE,
                MACHINE_WL_PROFILE,
                FABRICA704_WL_PROFILE
            )
        )
    }
}
