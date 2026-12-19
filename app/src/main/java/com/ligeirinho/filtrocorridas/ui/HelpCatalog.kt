package com.ligeirinho.filtrocorridas.ui

import com.ligeirinho.filtrocorridas.R

/**
 * Textos dos botões "?" do painel.
 * Regra: dizer o que a opção resolve e como ajustar, em 1 ou 2 frases. Nada de explicar o funcionamento por dentro.
 * O campo "example" aparece no quadro "Dica": um exemplo com números ou o passo que resolve o problema mais comum.
 * Chave = nome do id da view (chave, campo) ou nome da string do título da seção.
 */
object HelpCatalog {

    data class Help(
        val title: String,
        val body: String,
        val example: String? = null,
        val icon: Int = R.drawable.ic_info,
        val accent: Accent = Accent.TEAL
    )

    enum class Accent(val container: Int, val on: Int) {
        TEAL(R.color.acc_teal_container, R.color.acc_teal_on),
        BLUE(R.color.acc_blue_container, R.color.acc_blue_on),
        AMBER(R.color.acc_amber_container, R.color.acc_amber_on),
        ORANGE(R.color.acc_orange_container, R.color.acc_orange_on),
        VIOLET(R.color.acc_violet_container, R.color.acc_violet_on),
        ROSE(R.color.acc_rose_container, R.color.acc_rose_on),
        RED(R.color.acc_red_container, R.color.acc_red_on),
        CYAN(R.color.acc_cyan_container, R.color.acc_cyan_on),
        SLATE(R.color.acc_slate_container, R.color.acc_slate_on)
    }

    /**
     * Titulos de secao que tem "?" (achados pelo texto do titulo): nome -> texto. Mapa direto em vez de
     * procurar o texto pelo nome em tempo de execucao (mais rapido e o encolhedor de recursos enxerga).
     */
    val headingTitles: Map<String, Int> = mapOf(
        "health_title" to R.string.health_title,
        "main_auto_title" to R.string.main_auto_title,
        "main_modules_title" to R.string.main_modules_title,
        "main_dual_title" to R.string.main_dual_title,
        "main_fav_title" to R.string.main_fav_title,
        "main_hourly_title" to R.string.main_hourly_title,
        "main_dist_title" to R.string.main_dist_title,
        "main_pax_title" to R.string.main_pax_title,
        "main_fuel_title" to R.string.main_fuel_title,
        "main_map_title" to R.string.main_map_title,
        "main_rules_title" to R.string.main_rules_title,
        "main_risk_title" to R.string.main_risk_title,
        "main_streets_title" to R.string.main_streets_title,
        "main_shots_title" to R.string.main_shots_title,
        "main_history_title" to R.string.main_history_title,
        "main_visual_title" to R.string.main_visual_title,
        "main_logs_title" to R.string.main_logs_title
    )

    val items: Map<String, Help> = mapOf(
        // ---------- Seções (título) ----------
        "health_title" to Help(
            "Termine de configurar",
            "Cada linha mostra o que ainda falta no celular. Toque em “Resolver” e o app abre a tela certa.",
            "Aviso de bateria? Toque em Resolver e escolha “Sem restrição”.",
            R.drawable.ic_check_circle, Accent.TEAL
        ),
        "main_auto_title" to Help(
            "Ações automáticas",
            "Escolha o que o app pode tocar sozinho. Com tudo desligado, ele só mostra o card e você decide.\n\nNa Negocia (99), se só o preço não bater, ele também manda a contraproposta.",
            "Começando agora? Ligue só “Recusar sozinho” por alguns dias e confira as decisões no Histórico.",
            R.drawable.ic_bolt, Accent.CYAN
        ),
        "main_modules_title" to Help(
            "Apps de corrida",
            "Ligue só os apps em que você está rodando. O resto do celular (WhatsApp, banco, mapa) nunca é lido.",
            "Hoje é só 99? Desligue a Uber e economize bateria.",
            R.drawable.ic_phone, Accent.BLUE
        ),
        "main_dual_title" to Help(
            "99 e Uber juntos",
            "Evita aceitar duas corridas ao mesmo tempo, uma em cada app.",
            "A trava ficou presa depois de uma corrida cancelada? Toque em “1 corrida” no botão flutuante.",
            R.drawable.ic_swap, Accent.VIOLET
        ),
        "main_fav_title" to Help(
            "Passageiros fixos",
            "Salve quem você leva sempre, com endereço e horário. O app avisa antes para você chegar a tempo.",
            "Cliente das 8h: os avisos chegam às 7h30, 7h40 e 7h50.",
            R.drawable.ic_favorite, Accent.ROSE
        ),
        "main_hourly_title" to Help(
            "Ganhos e trânsito",
            "Recusa as corridas que pagam pouco pela hora ou pelo km.",
            "R$ 10 em 30 minutos dá R$ 20/h. Com mínimo de R$ 30/h, essa corrida é recusada.",
            R.drawable.ic_money, Accent.AMBER
        ),
        "main_dist_title" to Help(
            "Distância",
            "Limita até onde você vai buscar o passageiro e o tamanho da corrida.",
            "Com embarque máximo de 2 km, uma busca a 3,1 km é recusada.",
            R.drawable.ic_route, Accent.BLUE
        ),
        "main_pax_title" to Help(
            "Passageiro e paradas",
            "Recusa passageiro com nota baixa, conta nova sem nota e corrida com paradas.",
            "Com nota mínima 4,80, um passageiro 4,60 é recusado.",
            R.drawable.ic_person, Accent.VIOLET
        ),
        "main_fuel_title" to Help(
            "Combustível",
            "Preencha o preço e quantos km o seu veículo faz por litro. O card passa a mostrar o gasto e quanto sobra.",
            "Gasolina a R$ 6,29 e 35 km por litro: 6 km de corrida gastam R$ 1,08.",
            R.drawable.ic_fuel, Accent.ORANGE
        ),
        "main_map_title" to Help(
            "Sua área no mapa",
            "Desenhe em verde onde você aceita corrida e em vermelho onde não entra. A primeira zona verde é a Zona 1, a principal.",
            "Quer a área de um colega? Ele toca em “Enviar zonas” e você em “Receber zonas”.",
            R.drawable.ic_map, Accent.BLUE
        ),
        "main_rules_title" to Help(
            "Regras das zonas",
            "Defina o que o app faz quando a corrida passa de uma zona para outra ou volta para a sua área.",
            null, R.drawable.ic_place, Accent.VIOLET
        ),
        "main_risk_title" to Help(
            "Segurança",
            "Recusa corridas em áreas marcadas como de risco e endereços que não dá para confirmar.",
            null, R.drawable.ic_warning, Accent.RED
        ),
        "main_streets_title" to Help(
            "Listas de ruas",
            "O app já conhece as ruas das suas zonas. Use as listas só para exceções, uma por linha.",
            "Dá para bloquear pelo nome do lugar, como “Caxias Shopping”: as entradas dele também ficam bloqueadas.",
            R.drawable.ic_list, Accent.SLATE
        ),
        "main_shots_title" to Help(
            "Fotos das corridas",
            "Guarda um print de cada oferta, com o card por cima, só no seu celular.",
            "Uma decisão pareceu errada? Abra a corrida no Histórico e confira a foto.",
            R.drawable.ic_camera, Accent.CYAN
        ),
        "main_history_title" to Help(
            "Últimas corridas",
            "Mostra as últimas ofertas com a decisão e o motivo.",
            "Toque numa corrida para ver a foto, liberar ou bloquear a rua ou salvar como favorito.",
            R.drawable.ic_history, Accent.BLUE
        ),
        "main_visual_title" to Help(
            "Aparência",
            "Escolha o tamanho do card:\n• Compacto: só a decisão, o valor e o motivo.\n• Normal: também distância e combustível.\n• Grande: tudo, com letra maior.",
            null, R.drawable.ic_palette, Accent.ROSE
        ),
        "main_logs_title" to Help(
            "Diagnóstico",
            "Só mexa aqui se o suporte pedir.",
            "Para mandar os registros ao suporte, toque em Compartilhar e escolha o WhatsApp.",
            R.drawable.ic_code, Accent.SLATE
        ),

        // ---------- Opções ----------
        "switchAutoAccept" to Help(
            "Aceitar sozinho as corridas boas",
            "Aceita na hora a corrida que passa em todos os seus filtros. Endereço incerto ou valor não lido nunca é aceito sozinho.",
            "Ligue depois de conferir por alguns dias que as recusas estão certas.",
            R.drawable.ic_check_circle, Accent.CYAN
        ),
        "switchAutoReject" to Help(
            "Recusar sozinho as corridas ruins",
            "Recusa na hora a corrida que falha em algum filtro (área, valor, distância ou nota). O motivo aparece no card.",
            null, R.drawable.ic_error, Accent.CYAN
        ),
        "switchAutoContinue" to Help(
            "Tocar em “Continuar” sozinho (99)",
            "Depois de muitas recusas, a 99 pergunta se você quer continuar recebendo corridas. O app responde por você e você não fica offline.",
            null, R.drawable.ic_touch, Accent.CYAN
        ),
        "switchHumanDelay" to Help(
            "Esperar um instante antes de tocar",
            "Espera meio segundo antes de tocar, como uma pessoa faria. Deixe ligado.",
            null, R.drawable.ic_touch, Accent.CYAN
        ),
        "switchFloatingBtn" to Help(
            "Botão flutuante",
            "Fica por cima da 99 e da Uber. Cada toque troca:\n• ON: lê e age sozinho.\n• PAUSA: só mostra o card.\n• OFF: para de ler.\n\nSegure o botão para marcar um erro ou salvar um favorito.",
            "Vai abrir o app do banco? Deixe em OFF antes.",
            R.drawable.ic_power, Accent.CYAN
        ),
        "edtOffButtonMinutes" to Help(
            "Botão OFF na tela",
            "Depois desse tempo, o botão OFF some para economizar bateria. Use 0 para ele sumir na hora.",
            null, R.drawable.ic_power, Accent.CYAN
        ),
        "switchModule99" to Help("99 Motorista", "Ligue se você roda na 99.", null, R.drawable.ic_phone, Accent.BLUE),
        "switchModuleUber" to Help(
            "Uber Driver",
            "Ligue se você roda na Uber. Para aceitar e recusar sozinho na Uber, libere também o toque automático logo abaixo.",
            null, R.drawable.ic_phone, Accent.BLUE
        ),
        "switchChainApps" to Help(
            "Encaixar corrida do outro app",
            "Com o passageiro a bordo, aceita uma corrida do outro app que comece perto do seu destino, se ela valer a pena.",
            "Faltam 2 min na 99 e a busca da Uber fica a 1 min desse destino. Com espera máxima de 3 min, ele encaixa.",
            R.drawable.ic_swap, Accent.VIOLET
        ),
        "edtChainMaxWait" to Help(
            "Espera máxima para encaixar",
            "Soma o que falta da corrida atual com a ida até o próximo passageiro. Acima desse tempo, não encaixa.",
            null, R.drawable.ic_swap, Accent.VIOLET
        ),
        "switchDualConflictGuard" to Help(
            "Travar o outro app durante a corrida",
            "Enquanto você está em corrida num app, o outro não aceita nada.",
            "A trava não soltou? Toque em “1 corrida” no botão flutuante.",
            R.drawable.ic_lock, Accent.VIOLET
        ),
        "switchFavAlerts" to Help(
            "Avisar antes do horário",
            "Manda um aviso 30, 20 e 10 minutos antes do horário de cada passageiro fixo.",
            null, R.drawable.ic_notifications, Accent.ROSE
        ),
        "switchFilterHourly" to Help(
            "Mínimo por hora",
            "Recusa a corrida que paga menos por hora do que o valor escolhido. Conta a busca, a viagem e 2 minutos de espera.",
            "R$ 12 em 24 minutos = R$ 30/h.",
            R.drawable.ic_money, Accent.AMBER
        ),
        "switchUseNetHourlyRate" to Help(
            "Descontar o combustível do R$/h",
            "Usa o ganho já sem o combustível no mínimo por hora. Preencha o preço e o consumo em Combustível.",
            "R$ 35/h pode virar R$ 30/h depois do combustível.",
            R.drawable.ic_fuel, Accent.AMBER
        ),
        "switchFilterPricePerKm" to Help(
            "Mínimo por km",
            "Recusa a corrida que paga menos por km (busca + viagem) do que o valor escolhido.",
            "R$ 9 em 10 km dá R$ 0,90/km. Com mínimo de R$ 1,20, é recusada.",
            R.drawable.ic_route, Accent.AMBER
        ),
        "switchTrafficCheck" to Help(
            "Verificar trajeto real (rota)",
            "Antes de aceitar, mede os km reais e o trajeto de Você → Embarque → Destino para pegar passarela, volta longa, barreira ou desvio fora da área.",
            "No campo “km mín.”, use 0 para conferir todas as corridas (Av. Brasil, passarela e BRT sempre verificam).",
            R.drawable.ic_route, Accent.CYAN
        ),
        "switchTrafficTimeCheck" to Help(
            "Verificar tempo com trânsito (R$/h)",
            "Recalcula o ganho por hora (R$/h) usando o tempo real de carro no trânsito. Na Moto vem desligado por padrão; no Carro vem ligado.",
            "Se o trânsito atrasar a viagem e o R$/h cair abaixo da sua meta, o card avisa em vermelho para você decidir.",
            R.drawable.ic_info, Accent.CYAN
        ),
        "switchNegociaHourly" to Help(
            "Mínimo por hora próprio na Negocia",
            "Usa outro mínimo por hora só nas corridas Negocia da 99, para aceitar e para a contraproposta.",
            "Normal R$ 30/h e Negocia R$ 40/h: uma oferta de R$ 35/h recebe contraproposta para chegar a R$ 40/h.",
            R.drawable.ic_money, Accent.AMBER
        ),
        "switchUberCustomHourly" to Help(
            "Mínimo por hora próprio na Uber",
            "Usa outro mínimo por hora só nas corridas da Uber.",
            null, R.drawable.ic_money, Accent.AMBER
        ),
        "switchFilterTotalDist" to Help(
            "Distância total máxima",
            "Recusa a corrida em que busca + viagem passam do limite.",
            "Limite de 12 km: 2 km de busca + 11 km de viagem (13 km) é recusada.",
            R.drawable.ic_route, Accent.BLUE
        ),
        "switchFilterMinPrice" to Help(
            "Valor mínimo da corrida",
            "Recusa a corrida abaixo desse valor, seja qual for a distância.",
            "Mínimo de R$ 10: uma corrida de R$ 8,50 é recusada.",
            R.drawable.ic_money, Accent.AMBER
        ),
        "switchFilterPickupDist" to Help(
            "Distância máxima até o embarque",
            "Recusa quando o passageiro está longe demais. Vale para todas as corridas, inclusive as de volta para a área.",
            "Limite de 2 km: um embarque a 2,6 km é recusado.",
            R.drawable.ic_route, Accent.BLUE
        ),
        "switchFilterRating" to Help(
            "Nota mínima do passageiro",
            "Recusa passageiro com nota abaixo do valor escolhido.",
            null, R.drawable.ic_person, Accent.VIOLET
        ),
        "switchRejectNewPassenger" to Help(
            "Recusar passageiro sem nota",
            "Recusa contas novas, que ainda não têm nota. Funciona junto com a nota mínima.",
            null, R.drawable.ic_person, Accent.VIOLET
        ),
        "switchRejectUberStops" to Help(
            "Recusar corrida com paradas (Uber)",
            "Recusa corridas da Uber com uma ou mais paradas no caminho.",
            null, R.drawable.ic_route, Accent.VIOLET
        ),
        "switchFuelEnabled" to Help(
            "Mostrar gasto e lucro no card",
            "Mostra no card quanto a corrida gasta de combustível e quanto sobra.",
            "“⛽ R$ 1,20 de gasolina · 💰 Lucro R$ 13,80”",
            R.drawable.ic_fuel, Accent.ORANGE
        ),
        "switchZonesEnabled" to Help(
            "Usar zonas",
            "• Ligado: o app confere embarque e destino nas suas zonas.\n• Desligado: vale qualquer lugar. O app não aceita sozinho e só recusa o que foge dos seus filtros.",
            null, R.drawable.ic_map, Accent.BLUE
        ),
        "switchRequireBoth" to Help(
            "Exigir embarque e destino na área",
            "• Ligado: confere o embarque e o destino.\n• Desligado: confere só o destino (zona vermelha continua bloqueada).",
            null, R.drawable.ic_place, Accent.VIOLET
        ),
        "switchRequireSameZone" to Help(
            "Permitir corridas entre zonas",
            "Para quem tem mais de uma zona verde.\n• Ligado: libera a corrida que vai de uma zona para outra, com o card na cor da zona de destino.\n• Desligado: recusa.",
            "Você na Zona 1 e a corrida vai para a Zona 2: entra nesta regra.",
            R.drawable.ic_swap, Accent.VIOLET
        ),
        "switchAutoAcceptInterZone" to Help(
            "Aceitar sozinho entre zonas",
            "Escolha para quais zonas de destino o app pode aceitar sozinho. As outras tocam até o fim para você decidir.",
            "Marque Zona 1 e Zona 2: destino nelas é aceito sozinho; a Zona 3 pede a sua decisão.",
            R.drawable.ic_swap, Accent.VIOLET
        ),
        "switchIntoArea" to Help(
            "Voltar para a área",
            "Quando o embarque é fora e o destino é dentro da sua área:\n• Destino na Zona 1: aceita sozinho.\n• Destino nas outras zonas: você decide.",
            null, R.drawable.ic_place, Accent.VIOLET
        ),
        "switchYellowOutside" to Help(
            "Avisar busca fora (destino dentro)",
            "Mostra o card para você decidir quando o embarque é fora da área e o destino é dentro.",
            null, R.drawable.ic_place, Accent.VIOLET
        ),
        "switchZoneCardColors" to Help(
            "Uma cor para cada zona no card",
            "Pinta o card com a cor da zona de destino. Toque em “Escolher as cores das zonas” para definir cada uma.",
            null, R.drawable.ic_palette, Accent.VIOLET
        ),
        "switchAvBrasilOdd" to Help(
            "Av. Brasil: só o lado ímpar",
            "Na Av. Brasil, aceita os números ímpares (lado Bonsucesso/Ramos) e recusa os pares (lado Maré).",
            null, R.drawable.ic_warning, Accent.RED
        ),
        "switchRejectRiskBadge" to Help(
            "Recusar selo “Área de risco” (99)",
            "Recusa toda corrida que a 99 marca com o selo de área de risco.",
            null, R.drawable.ic_warning, Accent.RED
        ),
        "switchRejectUncertain" to Help(
            "Recusar quando o endereço for incerto",
            "Vale para endereço incompleto (só o bairro, ou rua de divisa sem número).\n• Desligado: mostra o card laranja para você decidir.\n• Ligado: recusa sozinho.",
            null, R.drawable.ic_help, Accent.RED
        ),
        "switchSaveRideScreenshots" to Help(
            "Salvar foto de cada corrida",
            "Guarda um print da oferta com o card por cima, só no seu celular.",
            null, R.drawable.ic_camera, Accent.CYAN
        ),
        "switchDarkTheme" to Help(
            "Tema escuro",
            "Deixa o app escuro para cansar menos a vista à noite.",
            null, R.drawable.ic_palette, Accent.ROSE
        ),
        "switchShowRideBanner" to Help(
            "Mostrar o card na corrida",
            "Mostra o card colorido por cima da 99 e da Uber. Quando o app decide sozinho, o card some no tempo escolhido abaixo. Quando você precisa decidir, ele fica enquanto a oferta estiver na tela.",
            null, R.drawable.ic_layers, Accent.ROSE
        ),
        "edtBannerDurationSec" to Help(
            "Tempo do card na tela",
            "Segundos que o card fica na tela depois que o app aceita ou recusa sozinho.",
            "Use 3 s para os cards recusados sumirem rápido quando chega uma corrida atrás da outra.",
            R.drawable.ic_layers, Accent.ROSE
        ),
        "switchDebug" to Help(
            "Salvar registros detalhados",
            "Grava os textos lidos da tela para o suporte achar erros. Ligue só se o suporte pedir.",
            null, R.drawable.ic_code, Accent.SLATE
        ),
        "switchXrayDiagnostic" to Help(
            "Raio-X da tela",
            "Grava a posição dos botões na tela. Ligue só se o suporte pedir.",
            null, R.drawable.ic_code, Accent.SLATE
        ),
        "edtMaxRideHistory" to Help(
            "Fotos guardadas",
            "Quantas corridas com foto ficam no celular (de 20 a 500). As mais antigas saem sozinhas.",
            null, R.drawable.ic_camera, Accent.SLATE
        ),
    )
}
