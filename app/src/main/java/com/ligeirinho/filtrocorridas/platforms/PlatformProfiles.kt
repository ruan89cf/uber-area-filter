package com.ligeirinho.filtrocorridas.platforms

/**
 * Descritor tipado em Kotlin para uma plataforma externa suportada em modo somente leitura.
 */
data class PlatformProfile(
    val profileId: String,
    val platformId: PlatformId,
    val displayName: String,
    val packageBindings: List<PackageBinding>,
    val layoutFamily: LayoutFamily,
    val domain: OfferDomain,
    val surface: OfferSurface,
    val capabilities: DomainCapabilities,
    val currencyCode: String = "BRL",
    val distanceUnits: Set<String> = setOf("km", "m"),
    val enabledByDefault: Boolean = true,
    val readyForPilot: Boolean = true,
    val triggerViewIds: List<String> = emptyList(),
    val positiveMarkers: List<String> = emptyList(),
    val negativeMarkers: List<String> = emptyList(),
    val extraPriceRegexes: List<String> = emptyList(),
    val extraDistanceRegexes: List<String> = emptyList(),
    val extraDurationRegexes: List<String> = emptyList(),
    val sadThreshold: Double? = null,
    val forceRefreshMs: Long? = null
) {
    /** Verifica correspondencia exata e case-sensitive contra qualquer PackageBinding cadastrado. */
    fun matchesExactPackage(rawPackage: String?): Boolean {
        if (rawPackage.isNullOrEmpty()) return false
        return packageBindings.any { it.matches(rawPackage) }
    }
}

/**
 * Sink desacoplado de telemetria agregada para o servico plugar em UsageTelemetry
 * sem acoplar platforms/ a account/ e sem jamais enviar texto de tela.
 */
interface PlatformTelemetrySink {
    fun onPlatformObservation(
        platformId: PlatformId,
        parseOk: Boolean,
        incomplete: Boolean,
        hadError: Boolean,
        ocrMs: Long
    )

    companion object {
        val NOOP: PlatformTelemetrySink = object : PlatformTelemetrySink {
            override fun onPlatformObservation(
                platformId: PlatformId,
                parseOk: Boolean,
                incomplete: Boolean,
                hadError: Boolean,
                ocrMs: Long
            ) = Unit
        }
    }
}

/**
 * Registro tipado e imutavel das plataformas externas suportadas em modo somente leitura.
 * Toda resolucao de pacote e estritamente case-sensitive e sem curingas.
 */
class PlatformProfileRegistry(
    private val profiles: List<PlatformProfile>
) {
    init {
        val seenIds = HashSet<String>()
        for (p in profiles) {
            require(seenIds.add(p.profileId)) { "profileId duplicado: ${p.profileId}" }
            for (binding in p.packageBindings) {
                require(!isProtectedStableDriverPackage(binding.exactPackage)) {
                    "Pacote protegido da camada estavel nao pode ser registrado aqui: ${binding.exactPackage}"
                }
            }
        }
    }

    fun allProfiles(): List<PlatformProfile> = profiles

    fun defaultEnabledProfiles(): List<PlatformProfile> = profiles.filter { it.enabledByDefault }

    fun pilotReadyProfiles(): List<PlatformProfile> = profiles.filter { it.readyForPilot }

    fun findByPlatform(platformId: PlatformId): PlatformProfile? =
        profiles.firstOrNull { it.platformId == platformId }

    fun findByProfileId(profileId: String): PlatformProfile? =
        profiles.firstOrNull { it.profileId == profileId }

    /**
     * Busca perfis por correspondencia EXATA e case-sensitive do pacote Android.
     * Nunca aplica lowercase(), contains() ou prefixo/curinga.
     */
    fun findByExactPackage(
        rawPackage: String?,
        onlyPilotReady: Boolean = false
    ): List<PlatformProfile> {
        if (rawPackage.isNullOrEmpty()) return emptyList()
        if (isProtectedStableDriverPackage(rawPackage)) return emptyList()
        return profiles.filter { profile ->
            (!onlyPilotReady || profile.readyForPilot) && profile.matchesExactPackage(rawPackage)
        }
    }

    fun findPrimaryByExactPackage(
        rawPackage: String?,
        onlyPilotReady: Boolean = false
    ): PlatformProfile? = findByExactPackage(rawPackage, onlyPilotReady).firstOrNull()

    fun isKnownPlatformPackage(rawPackage: String?, onlyPilotReady: Boolean = false): Boolean =
        findByExactPackage(rawPackage, onlyPilotReady).isNotEmpty()

    /**
     * Retorna uma nova instancia do registro acrescentando bindings explicitos verificados
     * (util para familias regionais/white-label sem curingas nem prefixos).
     */
    fun withAdditionalBindings(
        platformId: PlatformId,
        additionalBindings: List<PackageBinding>
    ): PlatformProfileRegistry {
        val target = findByPlatform(platformId)
            ?: throw IllegalArgumentException("Plataforma desconhecida: $platformId")
        for (binding in additionalBindings) {
            require(!isProtectedStableDriverPackage(binding.exactPackage)) {
                "Pacote protegido nao permitido: ${binding.exactPackage}"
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
                "Pacote '${binding.exactPackage}' ja vinculado a outra plataforma"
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
        return PlatformProfileRegistry(updated)
    }

    companion object {
        const val PKG_IFOOD_DRIVER = "br.com.ifood.driver.app"
        const val PKG_INDRIVE = "sinet.startup.inDriver"
        const val PKG_KEETA_COURIER = "com.sankuai.sailor.courier"
        const val PKG_URBANO_NORTE = "br.com.urbanonorte.taxi.drivermachine"
        const val PKG_LADY_DRIVER = "br.com.ladydriver.driver"
        const val PKG_MACHINE = "machine.global.drivers"
        const val PKG_FABRICA_704 = "br.com.fabrica704.fabrica704.driver"

        /**
         * Pacotes da camada estavel (Uber/99) protegidos por denylist case-insensitive
         * para impedir qualquer sequestro ou sobreposicao.
         */
        val STABLE_PROTECTED_PACKAGES: Set<String> = setOf(
            "com.ubercab.driver",
            "com.ubercab.driver.beta",
            "com.app99.driver",
            "com.taxis99.driver",
            "com.didiglobal.driver",
            "com.didi.driver",
            "com.xiaojukeji.didi.brazil.driver"
        )

        fun driverSource(pkg: String): String? = when (pkg) {
            "com.ubercab.driver", "com.ubercab.driver.beta" -> "UBER"
            in STABLE_PROTECTED_PACKAGES -> "99"
            else -> null
        }

        fun isProtectedStableDriverPackage(rawPackage: String?): Boolean {
            if (rawPackage.isNullOrBlank()) return false
            val lower = rawPackage.lowercase()
            return lower in STABLE_PROTECTED_PACKAGES
        }

        val IFOOD_PROFILE = PlatformProfile(
            profileId = "ifood_delivery_v1",
            platformId = PlatformId.IFOOD,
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
            enabledByDefault = true,
            readyForPilot = true,
            positiveMarkers = listOf(
                "aceitar", "aceito", "aceitar rota", "aceitar entrega", "nova entrega", "nova rota",
                "confira nova rota", "valor da rota", "rotas disponiveis", "pegar rota", "gerar rota",
                "coleta", "retirada", "recusar", "rejeitar", "rota agrupada"
            ),
            negativeMarkers = listOf(
                "saldo", "carteira", "ganhos", "extrato", "historico", "repasse", "repasse semanal",
                "procurando pedidos", "aguardando pedidos", "ficar offline", "jornada de entrega",
                "suas rotas", "rota finalizada", "conta desativada",
                "cheguei na coleta", "cheguei no local", "sair do local", "coletar pedido",
                "entregar pedido", "devolver pedido", "confirmar coleta", "confirmar entrega",
                "entrega cancelada", "pedido cancelado", "finalizar entrega"
            )
        )

        val INDRIVE_PROFILE = PlatformProfile(
            profileId = "indrive_passenger_v1",
            platformId = PlatformId.INDRIVE,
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
            enabledByDefault = true,
            readyForPilot = true,
            positiveMarkers = listOf(
                "aceitar", "aceitar por", "oferecer", "oferecer sua tarifa",
                "ofereca sua tarifa", "sugira sua tarifa",
                "solicitacoes", "pedidos", "contraproposta"
            ),
            negativeMarkers = listOf(
                "meus ganhos", "saldo", "carteira", "historico", "minhas viagens",
                "nenhuma solicitacao", "sem corridas", "procurando corridas", "procurando pedidos",
                "voce ofereceu", "oferta enviada", "estou aqui", "comecar a viagem", "viagem concluida",
                "a caminho", "cheguei", "iniciar corrida", "finalizar corrida",
                "corrida cancelada", "configuracoes", "modo passageiro"
            )
        )

        val KEETA_PROFILE = PlatformProfile(
            profileId = "keeta_delivery_v1",
            platformId = PlatformId.KEETA,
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
            enabledByDefault = true,
            readyForPilot = true,
            positiveMarkers = listOf(
                "aceitar", "pegar", "quero esse", "grab", "nova entrega",
                "valor (est.)", "ganhos (est.)", "entrega combinada", "pedido adicional",
                "coleta", "retirada", "recusar"
            ),
            negativeMarkers = listOf(
                "saldo", "extrato do saldo", "carteira", "ganhos", "historico",
                "procurando pedidos", "cheguei na loja", "cheguei na entrega",
                "keetabox", "ficar online", "ficar offline"
            )
        )

        val URBANO_NORTE_PROFILE = PlatformProfile(
            profileId = "urbano_norte_wl_v1",
            platformId = PlatformId.URBANO_NORTE,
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
            enabledByDefault = true,
            readyForPilot = true,
            positiveMarkers = listOf("aceitar", "arraste para aceitar", "ganho por km", "por km"),
            negativeMarkers = listOf("nenhuma corrida no momento", "saldo", "carteira", "ganhos", "historico")
        )

        val LADY_DRIVER_PROFILE = PlatformProfile(
            profileId = "lady_driver_v1",
            platformId = PlatformId.LADY_DRIVER,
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
            enabledByDefault = true,
            readyForPilot = true,
            positiveMarkers = listOf("aceitar", "nova corrida", "viagens"),
            negativeMarkers = listOf("saldo", "carteira", "ganhos", "historico")
        )

        val MACHINE_WL_PROFILE = PlatformProfile(
            profileId = "machine_wl_v1",
            platformId = PlatformId.MACHINE_WL,
            displayName = "Machine",
            packageBindings = listOf(
                PackageBinding(PKG_MACHINE, LayoutFamily.WHITE_LABEL_RIDE_CARD.familyId)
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
            enabledByDefault = true,
            readyForPilot = true,
            positiveMarkers = listOf("aceitar", "arraste para aceitar", "ganho por km", "por km"),
            negativeMarkers = listOf("nenhuma corrida no momento", "saldo", "carteira", "ganhos", "historico")
        )

        val FABRICA704_WL_PROFILE = PlatformProfile(
            profileId = "fabrica704_wl_v1",
            platformId = PlatformId.FABRICA704_WL,
            displayName = "Fábrica 704",
            packageBindings = listOf(
                PackageBinding(PKG_FABRICA_704, LayoutFamily.WHITE_LABEL_RIDE_CARD.familyId)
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
            enabledByDefault = true,
            readyForPilot = true,
            positiveMarkers = listOf("aceitar", "valor de referencia", "valor do lance", "estimativa (cliente)", "estimativa (viagem)"),
            negativeMarkers = listOf("saldo", "carteira", "ganhos", "historico")
        )

        fun default(): PlatformProfileRegistry = PlatformProfileRegistry(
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
