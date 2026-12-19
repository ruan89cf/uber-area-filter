package com.ligeirinho.filtrocorridas.ui

import com.ligeirinho.filtrocorridas.BuildConfig

/**
 * Lista de novidades por atualizacao. A cada nova versao: suba versionCode no build.gradle.kts
 * e adicione um Release NO TOPO com o mesmo versionCode. A tela de Novidades abre sozinha uma vez
 * por atualizacao mostrando tudo que veio depois da ultima versao vista.
 */
object Changelog {

    data class Item(val emoji: String, val title: String, val body: String)
    data class Release(val versionCode: Int, val versionName: String, val date: String, val items: List<Item>)

    val releases: List<Release> = listOf(
        Release(
            versionCode = 73, versionName = "3.51", date = "11/12/2026",
            items = listOf(
                Item("🚧", "Passarela e voltas também na viagem", "O Trajeto real agora detecta desvios longos de passarela ou retorno também na perna da viagem (embarque → destino) e no trajeto total, preservando 100% o modo Moto sem alertas falsos de trânsito de carro."),
                Item("🚦", "Card cinza “Conferindo trajeto real” no modo manual", "Em corridas Entre Zonas manuais e Retorno à área, o card nasce cinza enquanto confere o trajeto real — evitando aceitar no dedo antes do alerta vermelho, com aviso claro caso a internet oscile."),
                Item("👁️", "Leitura mais limpa em pop-up e Mapa Aprendido", "O leitor ignora valores de outros apps no fundo em janelas pop-up (evitando consultas desnecessárias), remove ruídos de borda nos endereços e impede salvar nomes de estabelecimentos cortados no Mapa Aprendido."),
                Item("🔔", "Avisos oficiais mais confiáveis", "Melhorias internas no cadastro e diagnóstico das notificações do app, além de um convite discreto para ativar avisos no Android 13+.")
            )
        ),
        Release(
            versionCode = 72, versionName = "3.50", date = "10/12/2026",
            items = buildList {
                add(Item("🧭", "Trajeto real separado do Tempo com trânsito", "Agora existem 2 controles independentes em Ajustes › Apps e em cada perfil: \"Verificar trajeto real (rota)\" (km reais, passarela, barreira e zonas) e \"Verificar tempo com trânsito\" (recalcula o R$/h pelo trânsito de carro)."))
                add(Item("🏍️", "Padrão certo para Moto e para Carro", "Na Moto, todos os perfis vêm por padrão com Trajeto real LIGADO e Tempo com trânsito DESLIGADO (sem falso alerta de trânsito de carro). No Carro, os dois vêm LIGADOS."))
                add(Item("🚧", "Passarela e BRT sempre conferidos", "Com Trajeto real ligado, corridas envolvendo passarela, BRT, estação de trem ou Av. Brasil conferem o trajeto real sempre — mesmo abaixo do km mínimo escolhido."))
                add(
                    Item(
                        "🎁",
                        "Indique e ganhe",
                        if (BuildConfig.IS_PLAY) {
                            "Compartilhe seu código pessoal em Ajustes › Indique e ganhe: seus amigos ganham +3 dias extras no teste grátis e você acumula créditos para trocar por dias grátis no app."
                        } else {
                            "Compartilhe seu código pessoal em Ajustes › Indique e ganhe: seus amigos ganham +3 dias extras no teste grátis e você ganha 30% na 1ª assinatura paga — troque por dias grátis ou peça saque via Pix."
                        }
                    )
                )
                add(Item("💬", "Comunidade Ligeirinho", "Nova área em Ajustes › Comunidade com links dos grupos oficiais, suporte direto e mural de avisos."))
                add(Item("🔔", "Avisos oficiais e novidades", "Receba notificações instantâneas sobre novidades, melhorias e comunicados importantes do Ligeirinho."))
                if (!BuildConfig.IS_PLAY) {
                    add(Item("🏷️", "Cupom de desconto no pagamento", "Agora você pode aplicar cupons de desconto direto na tela de pagamento antes de gerar o Pix ou abrir o checkout."))
                }
            }
        ),
        Release(
            versionCode = 71, versionName = "3.49", date = "09/12/2026",
            items = listOf(
                Item("🛡️", "Rota ruim nunca fecha corrida boa sozinha", "Quando uma corrida toca dentro das regras (ou incerta) e a rota real/trânsito piora, o card fica vermelho avisando o problema (\"ROTA REAL PIOR · VOCÊ DECIDE\") para você decidir — nunca fecha no X sozinho."),
                Item("👁️", "Leitor ignora a área do próprio card do Ligeirinho", "O leitor de tela agora ignora a faixa ocupada pelo nosso próprio card, evitando que uma leitura acidental do texto do card gere leitura falsa ou recusa errada."),
                Item("🔒", "Trava firme enquanto a oferta estiver aberta", "A trava anti-releitura agora acompanha a corrida enquanto o card da 99/Uber continuar visível na tela (sem vencer aos 7 s), e zera na hora ao aceitar, recusar ou mudar de tela."),
                Item("⚡", "Cache só quando é ruim ou quando você recusa", "Corridas que já tocam vermelhas de cara entram direto no cache. Se virou vermelha por rota ruim (ou ficou em Você decide), só vai pro cache se você recusar — se não decidiu, reavalia normalmente se tocar de novo.")
            )
        ),
        Release(
            versionCode = 70, versionName = "3.48", date = "09/12/2026",
            items = listOf(
                Item("🔒", "Trava anti-releitura (7 s) e cache de ofertas repetidas", "Quando a rota real piora e o card vira vermelho, ele não volta mais para verde/roxo enquanto a oferta continua na tela. A trava zera na hora ao aceitar, recusar ou fechar a oferta, e o cache reaproveita a avaliação se a 99 tocar a mesma corrida de novo."),
                Item("📏", "KM mínimo personalizado para verificar a rota", "Agora você escolhe em Ajustes › Apps a partir de quantos km totais a rota real (3 pontos) é consultada (0 km = todas as corridas; Av. Brasil continua verificando sempre)."),
                Item("🛠️", "Correções de leitura e ciclo de corridas", "Abrir o perfil do passageiro (\"Avalie após o término\") não encerra mais a corrida antes da hora, o atalho de cancelamento sobre a navegação não cancela viagem em andamento, cancelamentos de 99 Entrega são reconhecidos e o OCR/Ganhos preservam melhor preço e km.")
            )
        ),
        Release(
            versionCode = 69, versionName = "3.47", date = "07/12/2026",
            items = listOf(
                Item("📍", "Aprender ponto exato de locais incertos no seu mapa", "Quando você aceitar uma corrida com embarque ou destino incerto/na divisa, o app captura o GPS exato (≤ 30 m) no embarque real (passageiro a bordo) e no fim da corrida e oferece o botão “📍 Salvar ponto exato” na tela de avaliação — ao lado de Favoritar e Marcar erro."),
                Item("☁️", "Banco pessoal local + cópia automática na sua conta", "Cada local específico (rua+número ou estabelecimento/condomínio) salvo por você passa a resolver em 0 ms offline nas próximas corridas, continuando sujeito às suas zonas verdes, zonas proibidas e rota real — e sincroniza na sua conta para não perder se trocar de celular."),
                Item("🗺️", "Gerenciar locais aprendidos em Zonas", "Nova lista “Locais aprendidos no mapa” na aba Zonas para visualizar ou remover qualquer ponto salvo com 1 toque.")
            )
        ),
        Release(
            versionCode = 68, versionName = "3.46", date = "07/12/2026",
            items = listOf(
                Item("📱", "Card de notificação responsivo em qualquer tela", "O card agora se adapta automaticamente à resolução do celular, à fonte do sistema e aos 3 tamanhos (Compacto, Normal e Grande), evitando textos cortados, botão ✓ por cima do endereço ou informações sumindo na lateral."),
                Item("🔴", "Card vermelho quando a rota real piora em Você Decide", "Em corridas Entre Zonas ou Retorno à área, se a rota real (3 pontos) ficar pior que suas regras, o card agora muda para vermelho com “ROTA REAL PIOR · VOCÊ DECIDE” (com R$/h e R$/km reais completos), sem manter a cor da zona."),
                Item("🏷️", "Status longos em faixa própria", "Avisos maiores como “CONFERINDO ROTA (3 PONTOS)”, “ROTA REAL PIOR · VOCÊ DECIDE” e “PAUSADO · SÓ LEITURA” descem sozinhos para uma linha limpa abaixo do título quando não cabem ao lado."),
                Item("⚡", "Mais estabilidade na voz e economia nas consultas de rota", "Oscilações de vírgula/espaço no OCR não interrompem mais o comando de voz nem gastam consultas repetidas, graças ao cache local de rotas por coordenadas (90 s) e ao aviso claro caso a cota diária seja atingida.")
            )
        ),
        Release(
            versionCode = 67, versionName = "3.45", date = "07/12/2026",
            items = listOf(
                Item("🛣️", "Número vizinho na mesma pista em vias largas", "Quando o número exato de uma avenida larga (ex.: Av. Brasil) não estiver na base do IBGE, o app agora aceita usando o número vizinho oficial do IBGE na mesma pista (par/ímpar) dentro da sua área — mantendo a pista oposta bloqueada."),
                Item("🛡️", "Sem recusa falsa em via larga se a internet oscilar", "Se o servidor demorar a responder numa avenida larga, o app não auto-recusa usando ponto aproximado sem número do Android: mostra em “Você decide” para não perder corrida boa."),
                Item("✨", "Organizador de endereços por IA mais certeiro", "Correção no servidor para preservar sempre o número da porta e o bairro oficial do fim do endereço, evitando confusão com complementos escritos no meio da linha."),
                Item("⚡", "Servidor mantido aquecido 24h", "Aquecimento automático do servidor a cada 4 minutos para reduzir atrasos de primeira resposta na rua.")
            )
        ),
        Release(
            versionCode = 66, versionName = "3.44", date = "06/12/2026",
            items = listOf(
                Item("🎙️", "Comando por voz offline (Aceitar / Recusar)", "Diga “Aceitar” ou “Recusar” quando uma corrida aguardar sua decisão ou no modo Cidade Livre — 100% offline, sem bip e com ícone discreto de microfone no card. Liberado no teste grátis de 7 dias e exclusivo do plano Profissional depois (ative em Ajustes → Comando por voz)."),
                Item("🖼️", "Galeria em tela cheia no histórico de corridas", "Deslize para o lado para trocar de print sem precisar fechar o card, veja a captura em proporção real sem esticar, toque na foto para alternar a moldura e abra os detalhes pelo botão flutuante (i)."),
                Item("🚦", "Mais precisão em passarelas, BRT, estações e vias largas", "Correção de desvios falsos na pista contrária de passarelas (ex.: Passarela 9), estações de BRT/trem e Av. Brasil, além da exibição do tempo de trânsito já descontado dos 2 min de folga."),
                Item("⚙️", "Padrões de fábrica otimizados para Moto e Carro", "Novas instalações já chegam pré-ajustadas com configurações prontas para rodar no dia a dia em Moto e Carro.")
            )
        ),
        Release(
            versionCode = 65, versionName = "3.43", date = "05/12/2026",
            items = listOf(
                Item("🗺️", "Modo Cidade Livre pronto para usar", "Ative Cidade Livre para filtrar corridas só por nota, R$/km, R$/h e distância sem precisar desenhar mapa — recusa o que foge das suas regras, mostra o card normal e desliga auto-aceite e trânsito enquanto as zonas estiverem desligadas."),
                Item("🚦", "Rotas mais precisas em BRT, passarelas e estações", "Correção de desvios falsos na pista contrária de vias expressas, passarelas e estações de trem no embarque e no destino, além de busca mais certeira de estações."),
                Item("✨", "Leitura de endereços mais inteligente", "Leitor OCR aprimorado na 99 e Uber com organização híbrida por IA para endereços bagunçados, reduzindo falhas de número e bairro."),
                Item("🛡️", "Aviso claro em regiões sem área desenhada", "Ao selecionar uma região personalizada ainda sem desenho no mapa, o card avisa para desenhar sua área ou alternar para Cidade Livre.")
            )
        ),
        Release(
            versionCode = 62, versionName = "3.40", date = "30/11/2026",
            items = listOf(
                Item("🎨", "Ajustes reorganizados com seu perfil no topo", "A aba Ajustes agora traz seu perfil, plano e atalhos rápidos organizados em um hub limpo logo no topo, sem precisar procurar na aba Sistema."),
                Item("🗺️", "Mapa de zonas mais seguro e offline", "O mapa de zonas e favoritos agora carrega instantaneamente sem depender de servidor externo e avisa antes de sair se você tiver alterações não salvas."),
                Item("🛡️", "Filtro mais confiável e app 67% mais leve", "Proteção reforçada contra auto-aceite com dados incompletos, fila dupla 99+Uber blindada, estabilidade aprimorada no leitor OCR e redução expressiva no tamanho do app.")
            )
        ),
        Release(
            versionCode = 61, versionName = "3.39", date = "28/11/2026",
            items = listOf(
                Item("🛡️", "Proteção na troca de planos e estabilidade", "Troca de planos recorrentes mais segura e melhorias gerais de estabilidade no pagamento e na renovação automática da licença."),
                Item("⚡", "Leitura e mapa mais rápidos", "Otimizações no leitor de ofertas, no cálculo de rotas em fila e na leitura de endereços e faixas numéricas.")
            )
        ),
        Release(
            versionCode = 59, versionName = "3.37", date = "28/11/2026",
            items = listOf(
                Item("✨", "Logo nova", "Ícone novo, o pino com rastros de velocidade, e o nome em letra redonda com os pingos dos “i” em rosa."),
                Item("🎨", "Visual novo, mais leve", "Letra redonda, fundo claro e cartões sem contorno. Valores em R$ e km continuam na letra de antes, para ler rápido. O card que aparece em cima dos apps de corrida não mudou."),
                Item("🏠", "Abas no rodapé", "As abas ficam numa barra flutuante: a aba aberta mostra o ícone e o nome. No topo aparece o nome da aba em letra grande."),
                Item("⏯️", "Ligado, Pausa e Desligado", "O quadro do filtro ganhou fundo claro na cor do estado, para você ver de relance se ele está ligado."),
                Item("🔤", "Textos mais curtos", "As ajudas (?) dizem o que a opção resolve e trazem uma dica. O passo a passo da configuração ficou só com o que tocar.")
            )
        ),
        Release(
            versionCode = 53, versionName = "3.31", date = "24/11/2026",
            items = listOf(
                Item("⚡", "Criar conta com Google ou e-mail", "Na tela Criar conta, agora você escolhe direto no topo entre entrar com 1 toque pelo Google ou preencher o cadastro com e-mail e senha."),
                Item("🛠️", "Correção de falso \"Plano vencido\"", "Ao reabrir o app depois de horas parado, ele renova a licença automaticamente e volta direto para o painel em vez de mostrar aviso falso de plano vencido.")
            )
        ),
        Release(
            versionCode = 52, versionName = "3.30", date = "23/11/2026",
            items = listOf(
                Item("🎁", "Dias de teste grátis direto do servidor", "As telas de apresentação, login, cadastro e boas-vindas agora mostram automaticamente o prazo de teste configurado no servidor.")
            )
        ),
        Release(
            versionCode = 51, versionName = "3.29", date = "23/11/2026",
            items = listOf(
                Item("⚡", "Leitura da tela mais leve", "A foto de cada leitura agora é tratada fora da tela principal: o app responde mais rápido aos seus toques enquanto lê as ofertas."),
                Item("🛟", "Zonas e favoritos mais protegidos", "Se uma zona ou um favorito salvo vier estragado, o app pula só aquele item (antes podia sumir a lista toda) e guarda uma cópia para recuperar."),
                Item("🔐", "Login com Google mais claro", "Se não houver conta Google no celular, o app leva direto para adicionar uma. Se o Google não abrir, diz o motivo e oferece entrar com o código."),
                Item("✍️", "Textos no singular e plural certos", "Nada de \"1 zona(s) liberada(s)\": agora aparece \"1 zona liberada\" ou \"3 zonas liberadas\".")
            )
        ),
        Release(
            versionCode = 50, versionName = "3.28", date = "21/11/2026",
            items = listOf(
                Item("📦", "Ligeirinho, app novo", "O app agora tem um pacote próprio. Ele veio como app novo: suas zonas, filtros, ganhos e favoritos vêm da sua conta. Libere a Acessibilidade de novo e desinstale o app antigo quando ele pedir."),
                Item("🟢", "Botão do filtro novo", "No lugar da chave, um botão redondo que pulsa quando o filtro está ligado e a escolha Ligado, Pausa e Desligado. O quadro fica verde (ligado), amarelo (pausa) ou vermelho (desligado)."),
                Item("✨", "Apresentação nova", "Quem chega no app vê cartões animados que mostram o filtro, as zonas, a rota e os ganhos. Para rever, abra seu perfil e toque em \"Como o Ligeirinho funciona\"."),
                Item("🗺️", "Mapa das zonas dentro da tela", "O mapa não passa mais por baixo das barras do celular, o botão Salvar aparece inteiro e a tela ganhou o botão Voltar."),
                Item("🎨", "Logo e cores novas", "Ícone e nome novos, nas cores azul e rosa. Os cartões ganharam contorno escuro e as letras ficaram em negrito, para ler melhor no sol."),
                Item("🚦", "Trânsito só pelo servidor do app", "O campo \"Chave Google própria\" saiu dos Filtros. O trânsito é conferido pelo servidor do Ligeirinho, que já vem com a sua conta."),
                Item("📐", "Menus alinhados", "Os botões de ajuda (?) ficam numa coluna só, na direita de cada cartão, e não sobra mais \"?\" solto em Regras das zonas e Segurança e risco."),
                Item("🛠️", "Tela inicial da 99 não é mais oferta da Uber", "O cartão de recompensa da 99 (\"R$15 | Moto\") era lido como oferta da Uber e abria o card à toa. Corrigido.")
            )
        ),
        Release(
            versionCode = 49, versionName = "3.27", date = "21/11/2026",
            items = listOf(
                Item("⚡", "Agora é Ligeirinho", "Nome novo, logo nova e cores novas: preto, amarelo e vermelho, com fundos mais limpos. Letras um pouco menores."),
                Item("💵", "Valor mínimo da corrida", "Novo filtro em Filtros: \"Valor mínimo da corrida\". Ligue e escolha o valor (ex.: R$ 10 ou R$ 20). Corrida abaixo disso é recusada."),
                Item("↓", "Tocou de novo mais barata? Não aceito", "No \"aceitar se tocar de novo\", se a 99 mandar a mesma corrida com valor menor, o app não aceita sozinho: o card mostra a seta ↓ e o preço antigo e o novo. Você decide."),
                Item("🛠️", "Cancelamento falso corrigido", "Abrir o Ligeirinho durante a corrida com a bolinha da 99 na tela fazia o app achar que a corrida foi cancelada e tirar do ganho. Corrigido."),
                Item("💰", "Ganhos no seu perfil", "O botão de Ganhos saiu do topo e está no seu perfil (ícone de pessoa). A fileira de atalhos do topo também saiu."),
                Item("✅", "Verificação só quando falta algo", "O que já está feito some da lista. Com tudo pronto, o quadro da verificação some; se faltar algo, aparece o botão \"Configuração pendente\"."),
                Item("🛣️", "Só as suas ruas na lista", "Em \"Ruas liberadas\" aparecem só as ruas que você digitou. As ruas tiradas do mapa das zonas continuam valendo, mas não aparecem, e as que você digitou não se perdem mais ao salvar o mapa."),
                Item("🚫", "Sem a regra da Av. Brasil", "A opção \"Av. Brasil: só lado ímpar\" saiu do app.")
            )
        ),
        Release(
            versionCode = 48, versionName = "3.26", date = "21/11/2026",
            items = listOf(
                Item("↩️", "Visual de antes", "As telas voltaram a ser como na versão 3.24: mesmas abas, botões e tamanhos. Continua valendo a correção das zonas desligadas: o app só recusa o que está fora dos filtros e você aceita as boas.")
            )
        ),
        Release(
            versionCode = 47, versionName = "3.25", date = "21/11/2026",
            items = listOf(
                Item("✋", "Zonas desligadas não aceitam sozinho", "Com a chave \"Usar zonas\" desligada, o app não aceita mais nenhuma corrida sozinho: ele só recusa as que estão fora dos seus filtros de preço, distância e nota. As boas tocam normal, em qualquer lugar, e você aceita. Aceitar sozinho continua só com as zonas ligadas, porque aí o app sabe onde você roda.")
            )
        ),
        Release(
            versionCode = 46, versionName = "3.24", date = "21/11/2026",
            items = listOf(
                Item("🌎", "Desligar as zonas", "Na aba Zonas, a chave \"Usar zonas\": desligada, o app vale para qualquer lugar e só recusa as corridas com preço, distância ou nota ruins (e palavras bloqueadas). Bom para quem vai a qualquer lugar e só não quer preço ruim. Suas zonas ficam guardadas para quando ligar de novo."),
                Item("🗑️", "Apagar favorito pede confirmação", "A lixeira fica do lado do \"Ir p/ Destino\": agora o app pergunta antes de apagar, para não sumir um passageiro por toque sem querer."),
                Item("📍", "Ponto certo do favorito", "O pino do passageiro fixo agora usa o número exato da base do IBGE e a cidade certa (antes podia cair 100 a 200 m longe, ou num ponto fixo em Olaria quando o mapa não achava). A navegação abre com o endereço por extenso."),
                Item("🛠️", "Correção pela conta", "Favoritos corrigidos pelo suporte chegam sozinhos no seu celular.")
            )
        ),
        Release(
            versionCode = 45, versionName = "3.23", date = "20/11/2026",
            items = listOf(
                Item("⭐", "Favoritos recuperados", "Os passageiros favoritos que estavam em contas antigas voltam para o seu celular. O app só acrescenta: nada do que você já tem é apagado ou repetido.")
            )
        ),
        Release(
            versionCode = 44, versionName = "3.22", date = "20/11/2026",
            items = listOf(
                Item("🧩", "Zonas gravadas uma por uma", "Ao salvar as zonas, as ruas de cada zona são analisadas e gravadas separadamente. Antes era tudo junto, com limite total; com muitas zonas as últimas ficavam sem ruas. Se alguma falhar, ela é refeita sozinha, e o aviso mostra qual zona faltou."),
                Item("🔢", "Número vizinho", "Se o mapa não acha o número da corrida, mas acha um vizinho na mesma rua (ex.: o 10 em vez do 12), o app usa a posição do vizinho com folga de segurança de 100 m. Vizinho fora da linha continua sendo fora."),
                Item("📏", "Rua curta inteira na zona", "Quando o mapa da AWS acha só a rua e ela inteira cabe dentro da zona, a corrida conta como dentro."),
                Item("🔤", "Leitura de endereços", "\"Comte.\" agora é lido como \"Comandante\", o \"I\" que a tela lê como \"l\" é corrigido (\"Rua ltacora\" = Itacorá) e números com ponto (\"1.465\") são entendidos. Também \"Sd.\", \"Jr.\", faixa de números (\"423-491\"), rua escrita sem \"Rua\" e sujeira antes do nome."),
                Item("🏙️", "Cidade certa em Caxias", "Endereço sem cidade no card era procurado como se fosse no Rio. Agora o app usa a cidade da zona onde você está. E rua com o mesmo nome em outra cidade (a Av. Brasil do Rio x a de Caxias) não é mais aceita só pelo nome."),
                Item("🗂️", "Endereços do IBGE", "O servidor agora consulta primeiro a base oficial de endereços do Censo 2022 (IBGE), com a posição de cada número em Caxias e no Rio. Mais ruas e números achados, mais rápido e sem gastar a busca da AWS."),
                Item("🏘️", "Bairro diferente no mapa", "Quando a 99 e o mapa dão bairros diferentes: se o número cai fora da zona, recusa; para aceitar sozinho, só com prova de distância (seu GPS no embarque, os km da corrida no destino).")
            )
        ),
        Release(
            versionCode = 43, versionName = "3.21", date = "20/11/2026",
            items = listOf(
                Item("🗺️", "Ruas que \"não existiam\" (Caxias)", "Rua que não está na lista da zona agora é procurada no mapa antes de decidir — e, se o mapa do celular não achar, no mapa da AWS. Número dentro da zona: aceita. Fora: recusa com os metros. Só a rua achada: toca para você decidir."),
                Item("🔁", "Avenida x Rua", "\"Avenida Raul Soares\" na 99 e \"Rua Raul Soares\" no mapa agora contam como a mesma rua, sempre conferindo o número no mapa."),
                Item("🛟", "Aparecer sobre outros apps", "Quando o Android trava essa opção (app instalado por arquivo), a verificação do app mostra o passo dos 3 pontinhos.")
            )
        ),
        Release(
            versionCode = 42, versionName = "3.20", date = "20/11/2026",
            items = listOf(
                Item("🧹", "Menos permissões pedidas", "Tiramos 3 permissões que o app nem usava (telefone e arquivos) e que vinham de uma biblioteca antiga. A instalação fica mais limpa para o Play Protect.")
            )
        ),
        Release(
            versionCode = 41, versionName = "3.19", date = "20/11/2026",
            items = listOf(
                Item("🎯", "Aceite entre zonas por zona escolhida", "Agora você escolhe exatamente quais zonas podem aceitar automaticamente nas corridas entre zonas. As zonas não marcadas tocam para você decidir, e com a opção desligada nenhuma zona aceita sozinha — inclusive quando a corrida sai da zona onde você está."),
                Item("👤", "Visual renovado e Perfil unificado", "Fonte Inter em todo o app, barra de salvar aparece só quando você altera campos, filtros rápidos no Histórico e novo Perfil & Dashboard reunindo seu resumo de corridas (Hoje, 7d e 30d), planos/cupons, favoritos, backup, privacidade e exclusão de conta."),
                Item("⚡", "Aviso de Favoritar some na hora", "Ao finalizar a corrida e sair da avaliação, o card de ❤️ Favoritar / 🐞 Algo deu errado some imediatamente (sem ficar sobrando na tela) e ganhou botão ✕ + botões separados para evitar toque errado."),
                Item("🛡️", "Correções importantes de leitura e ganhos", "Fim dos falsos alertas da Uber nas telas de pagamento da 99, proteção contra recusa por erro de leitura em endereços incertos, melhor leitura de números/endereços e tempo da 99, ganho salvo mesmo em corrida da fila aceita manualmente, R$/h do trânsito com centavos e sem falso 'em viagem' sobre outros apps.")
            )
        ),
        Release(
            versionCode = 40, versionName = "3.18", date = "20/11/2026",
            items = listOf(
                Item("📤", "Enviar o app pelo WhatsApp", "No botão de pessoa (topo), \"Enviar o app (arquivo)\" manda o arquivo de instalação desta versão direto pelo WhatsApp ou outro app. Sem link, então nada de abrir o app do banco por engano.")
            )
        ),
        Release(
            versionCode = 39, versionName = "3.17", date = "20/11/2026",
            items = listOf(
                Item("✅", "Botão ✓ para validar a corrida", "O texto \"Aceitar se tocar de novo\" virou um botão redondo verde com ✓. Toque nele para validar a corrida: se ela tocar de novo, o app aceita (e se ainda estiver na tela, aceita na hora)."),
                Item("🫥", "Botão flutuante some na oferta", "Enquanto a oferta da 99/Uber ou o card do filtro estiverem na tela, o botão flutuante some para não cobrir os valores. Ele volta sozinho quando a oferta sai: não precisa mais arrastar para o lado."),
                Item("🔤", "Fonte nova no card", "O card e os avisos do filtro usam a fonte Inter, mais confortável de ler, com os números alinhados.")
            )
        ),
        Release(
            versionCode = 38, versionName = "3.16", date = "20/11/2026",
            items = listOf(
                Item("🎨", "Cor de cada zona no editor", "Ao abrir uma zona no mapa, escolha a cor dela (sempre disponível). A zona aparece pintada com essa cor no mapa e zona nova já nasce com uma cor diferente. A chave \"Usar a cor no card da corrida\", ali mesmo, faz o card usar a cor da zona.")
            )
        ),
        Release(
            versionCode = 37, versionName = "3.15", date = "20/11/2026",
            items = listOf(
                Item("🚫", "Fora da zona é fora: tolerância zero", "Embarque ou destino fora da zona, mesmo 1 metro, é \"fora da zona\" e o app recusa, esteja você onde estiver. Acabaram o \"voltar para a área\" e o \"retorno\" aceitando ou tocando sozinhos. Quer ir mesmo assim? Na 99, toque em \"Aceitar se tocar de novo\"."),
                Item("📏", "Divisa sem \"incerto\"", "Endereço que cai fora da linha da zona por poucos metros agora aparece como \"X m fora da área\" (antes até 40 m virava \"local incerto\").")
            )
        ),
        Release(
            versionCode = 36, versionName = "3.14", date = "20/11/2026",
            items = listOf(
                Item("🗺️", "Editar a zona inteira", "Ao abrir uma zona no mapa: Aumentar (toque no mapa onde a zona deve chegar e ela estica até ali), Mover tudo (arraste o botão azul do meio), Desfazer e Redesenhar (faz o contorno de novo mantendo nome, tipo e cor)."),
                Item("📍", "Já está na zona? Embarque longe toca para você decidir", "Se você já está dentro de uma zona e o embarque é fora dela (mais de 400 m da borda, ou nem achado no mapa), o app não aceita mais sozinho: o card toca e você decide. Embarque colado na zona continua aceitando.")
            )
        ),
        Release(
            versionCode = 35, versionName = "3.13", date = "20/11/2026",
            items = listOf(
                Item("✨", "Textos mais simples e telas mais limpas", "Rótulos curtos de 1 linha nas opções e menos texto solto nas abas, deixando o app mais leve de ler."),
                Item("❓", "Ajudas “?” revisadas e atualizadas", "Cada botão “?” agora explica de forma curta e em tópicos como a opção funciona, incluindo os campos de tempo do card automático e chave de trânsito.")
            )
        ),
        Release(
            versionCode = 34, versionName = "3.12", date = "20/11/2026",
            items = listOf(
                Item("🎨", "Cores por zona corrigidas + botão direto", "Novo botão \"Escolher cores das zonas\" na aba Zonas e suporte completo no mapa. Entre zonas, retorno para Zona 2+ e Negocia pintam o card com a cor da zona de destino (não mais roxo/amarelo fixo) e as cores não se perdem ao salvar."),
                Item("⏱️", "Card maleável quando você decide", "Em corridas que ficam tocando para você decidir (entre zonas, retorno Zona 2+, dúvida ou pausa), o card acompanha o tempo da oferta na 99/Uber e fecha quando ela some. Ações automáticas continuam usando o tempo curto."),
                Item("🧭", "Retorno padronizado sem disputa", "Embarque fora para a Zona 1 aceita sozinho; para Zona 2 em diante toca até o final com a cor da zona — sempre usando a distância máxima de embarque configurada no app (sem limite fixo de 1 km). Sem GPS, voltar para a Zona 1 aceita normal."),
                Item("🚦", "Fluxo mais seguro (trânsito, Negocia e cadastro)", "Negocia automática agora confere trânsito/passarela antes de propor valor, aceite após trânsito lento confirma se a oferta não mudou, trava pós-corrida zera na hora ao finalizar e cadastro entra direto sem exigir código de e-mail por enquanto.")
            )
        ),
        Release(
            versionCode = 33, versionName = "3.11", date = "19/11/2026",
            items = listOf(
                Item("🛡️", "Sem falso Uber durante a 99", "A barra de navegação da 99 em viagem não é mais confundida com oferta da Uber sem preço. Também tiramos o botão rápido de cima do X da 99 e o aviso de favoritar de cima do R$."),
                Item("📈", "Novos gráficos na planilha de ganhos", "Gráfico de ritmo R$/h líquido com linha de meta, gráficos de rosca (apps e gastos), tendência líquida nas barras, média tracejada e destaque nos horários de pico."),
                Item("🎁", "Telas de 7 dias grátis e prévia", "Apresentação renovada, tela dedicada de 7 dias grátis com liberação dos recursos, banner de teste no app, cópia na conta corrigida e opção de testar as telas de novo usuário no menu."),
                Item("🔋", "Mais leve, estável e nacional", "Fila de corridas e trava mais precisas, R$/h líquido no aviso do trânsito, pausa automática com tela apagada, suporte para zonas fora do RJ e painel do dono redesenhado.")
            )
        ),
        Release(
            versionCode = 32, versionName = "3.10", date = "19/11/2026",
            items = listOf(
                Item("👁️", "Lê ofertas com \"mirn\"", "Às vezes a leitura da tela troca \"min\" por \"mirn\" ou gruda uma letra no número (\"a10 min\"). A oferta inteira era ignorada; agora é lida normalmente."),
                Item("✕", "Recusa insistente", "Se a 99 não fechar a oferta depois de 2 toques no X, o app passa a tocar como um dedo, mudando um pouco o ponto. Antes chegou a precisar de 6 toques."),
                Item("⏱", "Corrida sem fim visto", "Quando o app não vê a viagem terminar, o registro diz que vale o tempo estimado pela 99 (antes aparecia \"0 min\").")
            )
        ),
        Release(
            versionCode = 31, versionName = "3.9", date = "19/11/2026",
            items = listOf(
                Item("📏", "Rota real com folga", "A busca real só barra se passar o seu embarque máximo em mais de 500 m (GPS e o ponto do endereço variam). Antes recusou uma corrida na sua zona por 100 m. Passarela só conta se a busca real for 1 km maior que a da 99."),
                Item("🟣", "Entre zonas continua roxo", "Se a rota real for pior, o card entre zonas mostra a linha de aviso mas continua roxo, para você decidir. Na recusa pela rota real, o card diz que a zona estava ok.")
            )
        ),
        Release(
            versionCode = 30, versionName = "3.8", date = "19/11/2026",
            items = listOf(
                Item("🔁", "Recusou pela rota real? Você ainda pode aceitar", "Quando o app recusa por causa do trânsito ou dos km reais (passarela, volta), o card mostra \"Aceitar se tocar de novo\". Às vezes você quer ir para aquele lugar mesmo pagando pouco: toque e, se a 99 mandar de novo, o app aceita.")
            )
        ),
        Release(
            versionCode = 29, versionName = "3.7", date = "19/11/2026",
            items = listOf(
                Item("📏", "Km reais na conferência", "Antes de aceitar sozinho, o app agora confere também os km da rota real (você → embarque → destino). Se a 99 contou a passarela e de moto/carro a busca é bem maior, ou se o R$/km com os km reais não fecha, ele não aceita."),
                Item("🟣", "Entre zonas mostra a rota real", "Nas corridas entre zonas (você decide), o card ganha uma linha com os km e o tempo reais. Se a rota real for pior que a da 99, o card fica vermelho."),
                Item("🔎", "Motivo quando o trânsito não responde", "O registro diz se faltou GPS, se não achou o endereço no mapa ou se a internet demorou.")
            )
        ),
        Release(
            versionCode = 28, versionName = "3.6", date = "19/11/2026",
            items = listOf(
                Item("🛠️", "Painel do dono no app", "Só na conta e no celular do dono: o painel completo (usuários, cupons, atualizações, avisos) abre dentro do app, pelo botão de pessoa."),
                Item("📣", "Avisos do suporte", "Quando o suporte mandar um aviso, ele aparece uma vez na tela do app."),
                Item("🚦", "Inclui a 3.5", "Trânsito mais rápido pelo servidor, contador do card contando a zona e atualização checada a cada 10 minutos.")
            )
        ),
        Release(
            versionCode = 27, versionName = "3.5", date = "19/11/2026",
            items = listOf(
                Item("🚦", "Trânsito volta a responder", "Na 3.4 todas as consultas de trânsito passavam do tempo (1,5 s). O servidor ficou mais rápido, o app já abre a conexão quando a oferta aparece e espera até 2,5 s."),
                Item("🔢", "Contador do card conta a zona", "Corrida recusada por estar fora da zona mostrava \"5/5 ok\". Agora embarque e destino entram na conta (ex.: \"5/7 ok\")."),
                Item("⬇️", "Atualização aparece mais rápido", "Com o app aberto, ele procura versão nova a cada 10 minutos (antes era a cada hora).")
            )
        ),
        Release(
            versionCode = 26, versionName = "3.4", date = "19/11/2026",
            items = listOf(
                Item("🟣", "Ida e volta entre zonas: você decide", "Você está na Zona 1 e a corrida busca na Zona 2 e volta para a Zona 1? Antes o app aceitava sozinho. Agora o card toca roxo e você decide. \"Volta para a Zona 1\" só aceita sozinho quando você está fora dela."),
                Item("💲", "Sem valor lido, não aceita sozinho", "Se o app não conseguiu ler o R$ da corrida, ele não tem como conferir R$/km e R$/h: mostra o card e você decide."),
                Item("⬇️", "Instalar pelas Novidades", "Quando tem versão nova, a tela de Novidades mostra o botão para baixar e instalar. O arquivo fica salvo na pasta Download do celular.")
            )
        ),
        Release(
            versionCode = 25, versionName = "3.3", date = "19/11/2026",
            items = listOf(
                Item("🔘", "Dois botões em vez de três", "Em corrida, o aviso \"1 corrida 99\" (ou \"2 corridas\") aparece dentro do botão ON, numa linha pequena embaixo. Tocar nessa linha libera a trava."),
                Item("🚦", "Card cinza enquanto confere o trânsito", "Quando a corrida passa em tudo, o card fica cinza (\"Conferindo trânsito\"). Depois fica na cor da zona se o trânsito estiver ok, ou vermelho se estiver pesado."),
                Item("🗺️", "Em corrida, embarque fora da zona é recusado", "Antes, com passageiro na Zona 1, o app podia aceitar uma 2ª corrida com embarque fora da zona (ex.: estação do outro lado da passarela) só porque o destino era dentro. Agora recusa."),
                Item("⭐", "Favoritos: voltar volta", "Voltar do Favoritos leva para a tela do app em vez de fechar tudo."),
                Item("👋", "Apresentação e telas de conta novas", "Na primeira vez, cards explicam o app. As telas de entrar e criar conta ganharam o visual do app."),
                Item("☁️", "Trânsito pelo nosso servidor", "A chave antiga de teste deixou de ser usada: a consulta de trânsito passa pela sua conta.")
            )
        ),
        Release(
            versionCode = 24, versionName = "3.2", date = "19/11/2026",
            items = listOf(
                Item("⬇️", "Teste de atualização", "Versão para testar a atualização pelo próprio app, sem cabo. Nada mudou no filtro.")
            )
        ),
        Release(
            versionCode = 23, versionName = "3.1", date = "19/11/2026",
            items = listOf(
                Item("👤", "Conta com e-mail e senha", "Crie sua conta com nome, sobrenome, nascimento e gênero, confirme o e-mail com um código e entre com e-mail e senha. Esqueceu a senha? Receba um código e crie outra."),
                Item("🎁", "Dias grátis, cupom e planos", "Ao entrar, aparece quantos dias grátis você tem. Assinando durante o teste, os dias que sobram são somados ao plano. Cupom e planos ficam no botão de pessoa, no topo."),
                Item("🏍", "Trânsito para moto ou carro", "Em Filtros, escolha se o trânsito é calculado para moto ou para carro: a moto passa no corredor e o tempo muda."),
                Item("☁️", "Seus dados na conta", "Zonas do mapa, ganhos, histórico e registros ficam salvos na sua conta. Trocou de celular? Ao entrar, eles voltam sozinhos."),
                Item("⬇️", "Atualização pelo app", "Quando sair versão nova, o app avisa e baixa sozinho. Se for obrigatória, o filtro só volta depois de atualizar.")
            )
        ),
        Release(
            versionCode = 22, versionName = "3.0", date = "19/11/2026",
            items = listOf(
                Item("🔐", "Conta obrigatória", "Agora o app funciona com conta: entre com o Google (ou com um código de acesso). Conta nova em celular novo ganha 7 dias grátis. Depois, assinatura mensal ou anual pelo Google Play, ou cupom."),
                Item("☁️", "Ligado ao servidor", "O plano é conferido no nosso servidor e o trânsito também passa por ele. Sem internet ou sem plano, o filtro para e avisa. Toque no ícone de pessoa no topo para ver seu plano, usar cupom e assinar.")
            )
        ),
        Release(
            versionCode = 21, versionName = "2.7", date = "18/11/2026",
            items = listOf(
                Item("🚦", "Trânsito de agora antes de aceitar", "Último passo antes de aceitar sozinho: o app pergunta ao Google quanto tempo a corrida leva com o trânsito de agora e refaz o R$/h. Av. Brasil parada e o R$ 40/h virou R$ 16/h? Ele não aceita. Sem chave, sem internet ou sem resposta em 1,5 s, aceita normal pela estimativa da 99. Precisa da chave grátis do Google em Filtros → “Conferir o trânsito antes de aceitar”.")
            )
        ),
        Release(
            versionCode = 20, versionName = "2.6.3", date = "18/11/2026",
            items = listOf(
                Item("🔔", "Notificação por cima do X", "Quando uma notificação (WhatsApp, etc.) cobria o “X Não afeta a TA”, o toque caía nela e a recusa precisava de 3 a 5 tentativas. Agora o app arrasta a notificação para cima antes de recusar."),
                Item("🔒", "Cancelamento e fim de corrida", "“Você cancelou a corrida” fica no topo da tela e o app não via: agora vê. E a mesma tela de avaliação lida duas vezes não fecha mais a corrida que estava na fila (antes ela aparecia como concluída em 0 min)."),
                Item("👀", "Tempo ilegível", "Quando a 99 mostra o tempo do trecho ilegível (“J min (1,4 km)”), o app usa o km e lê a corrida em vez de ignorar.")
            )
        ),
        Release(
            versionCode = 19, versionName = "2.6.2", date = "18/11/2026",
            items = listOf(
                Item("📏", "Medindo a rota real", "Para descobrir quantas vezes a 99 erra o km por causa de passarela, Av. Brasil e linha do trem, o app anota no registro, em cada corrida, onde você estava (GPS) e onde fica o embarque. Fica só no celular e não muda nada no funcionamento.")
            )
        ),
        Release(
            versionCode = 18, versionName = "2.6.1", date = "18/11/2026",
            items = listOf(
                Item("⏳", "Botão corrigido", "O texto ON/PAUSA aparece sempre inteiro e o botão do OFF também virou ampulheta: o ícone de cima abre o app mesmo com o filtro desligado.")
            )
        ),
        Release(
            versionCode = 17, versionName = "2.6", date = "18/11/2026",
            items = listOf(
                Item("⏳", "Botão novo em ampulheta", "O ícone do app e o ON/PAUSA viraram um botão só: em cima o ícone (toque para abrir o app, sem passar pelas configurações do Android), embaixo o estado (toque para pausar/ligar). Arrastando, vão os dois juntos. Segurar continua abrindo o “🐞 Algo deu errado?”."),
                Item("🎨", "Cores de cada app", "Com a 99 na frente: ON amarelo e PAUSA preto. Com a Uber: ON preto e PAUSA âmbar, como antes. Desligado continua vermelho. Ícone novo, sem fundo."),
                Item("💬", "R$/h próprio na Negocia", "Em Filtros, “Mínimo por hora diferente na Negocia”: ligado, esse valor vale no lugar do mínimo normal só nas corridas Negocia (para aceitar e para calcular quanto pedir). Ex.: normal R$ 50/h e Negocia R$ 40/h → nas Negocia vale R$ 40/h."),
                Item("🔁", "“Aceitar se tocar de novo” só na 99", "A Uber não repete a mesma corrida, então o botão agora só aparece nas corridas da 99.")
            )
        ),
        Release(
            versionCode = 16, versionName = "2.5", date = "18/11/2026",
            items = listOf(
                Item("💬", "Negocia no automático", "Se o valor do passageiro passa nas suas regras, o app aceita como uma corrida normal. Se só o preço não bate, ele calcula o menor valor que passa no seu R$/km e R$/h e envia a contraproposta sozinho: toca no lápis, escreve o valor no campo (sem usar o teclado), confere na tela e toca em “Confirmar oferta”. Se algo sair diferente, ele desiste e mostra o valor para você digitar. Se o passageiro aceitar, a corrida entra no painel de Ganhos com o valor pedido."),
                Item("🛡️", "Sempre com as suas regras", "Só envia com o aceite automático ligado e nunca confirma um valor abaixo do mínimo. Se precisar pedir mais de 50% acima do passageiro, ou se o problema for área, bloqueio ou nota, recusa como sempre.")
            )
        ),
        Release(
            versionCode = 15, versionName = "2.4", date = "18/11/2026",
            items = listOf(
                Item("🛠️", "Visual novo da 99", "A 99 colocou um ícone redondo antes do tempo de cada trecho e o app lia “O6 min” no lugar de “6 min”: a corrida era ignorada (nem aparecia o card) ou o destino era lido como embarque. Agora o app lê os dois visuais, o novo e o antigo — se a 99 voltar atrás, continua funcionando."),
                Item("📱", "Só a 99 ligada (ou só a Uber)", "Com um app só, o filtro agora também acompanha a corrida: “Corrida aceita”, “Iniciar/Finalizar corrida”, o painel “Mais” e “Você cancelou a corrida”. Cancelamento conta como cancelado no painel de Ganhos e a corrida que você aceita na mão também entra."),
                Item("💬", "Corridas Negocia", "Na Negocia o app nunca aceita sozinho: o valor é do passageiro e você decide. Se só o preço não bate com as suas regras, ele não recusa e mostra quanto pedir (ex.: “Negocie: peça 24,30” = qual botão da 99 tocar, ou o valor para digitar no lápis). Se o problema for área, bloqueio ou nota, recusa como sempre. A tela do lápis (“Sua oferta”) nunca é tocada.")
            )
        ),
        Release(
            versionCode = 14, versionName = "2.3", date = "18/11/2026",
            items = listOf(
                Item("🗺️", "Trocar zonas com amigos", "Na aba Zonas: “Enviar zonas” gera um arquivo com as suas zonas para mandar pelo WhatsApp. Quem recebe toca no arquivo e escolhe “Filtro Inteligente” (ou usa “Receber zonas”), e decide se JUNTA com as dele (a Zona 1 dele continua a principal) ou SUBSTITUI. As ruas de cada zona vão junto.")
            )
        ),
        Release(
            versionCode = 13, versionName = "2.2", date = "18/11/2026",
            items = listOf(
                Item("🛠️", "Marcar problema na hora", "Algo deu errado (aceitou corrida ruim, travou, recusou uma boa)? Segure o botão flutuante e toque em “🐞 Algo deu errado agora?”. Fica uma marca no registro com a hora e o que o app estava vendo, para achar e corrigir depois."),
                Item("📸", "Até 500 corridas com foto", "O histórico agora guarda até 500 corridas, cada uma com a sua foto (antes eram 20). Dá para mudar em Diagnóstico → Opções de desenvolvedor. Na lista, toque em “Mostrar mais” para ver as antigas."),
                Item("📋", "Registro mais completo", "O registro guarda vários dias (antes perdia a manhã num dia longo), anota por que o Android fechou o app (falta de memória, travamento, atualização) e, a cada 10 min, se o celular está esquentando e se a tela está ligada.")
            )
        ),
        Release(
            versionCode = 12, versionName = "2.1", date = "18/11/2026",
            items = listOf(
                Item("🟣", "Encaixe 99/Uber com a sua regra", "Só encaixa a próxima corrida do outro app com o passageiro atual JÁ A BORDO (depois de iniciar a corrida). Indo buscar ou esperando o passageiro, nunca encaixa. E o que falta da corrida mais a ida até o próximo passageiro tem que caber em 3 min (dá para mudar): faltando 2 min, o próximo embarque pode estar a até 1 min do destino; quanto mais perto do destino, mais longe ele pode estar.")
            )
        ),
        Release(
            versionCode = 11, versionName = "2.0", date = "18/11/2026",
            items = listOf(
                Item("🟣", "Encaixe entre 99 e Uber", "Durante uma corrida num app, a oferta do outro app agora é medida a partir do DESTINO da corrida atual (onde você fica livre), não de onde o carro está. Se a busca a partir de lá for curta, passar nas suas regras e a corrida atual estiver acabando, o app aceita e ela entra na fila. O card mostra “Depois da 99: busca a 1,2 km do destino dela”."),
                Item("🔁", "Botão “Aceitar se tocar de novo”", "Quando o app recusa ou não aceita uma corrida, aparece um botão discreto embaixo do card. Toque nele e, se a mesma corrida tocar de novo nos próximos 20 min, o app aceita sozinho. Se ela ainda estiver na tela, aceita na hora."),
                Item("🧭", "Bloqueio pelo endereço", "Bloqueou um lugar pelo nome (ex.: Caxias Shopping)? O app aprende o endereço dele e também recusa as entradas com outro nome no mesmo lugar (ex.: “Entrada norte, Rod. Washington Luiz, 2895”). No histórico, “Bloquear” agora pergunta: só o local, só o endereço, a rua inteira ou o bairro."),
                Item("🔒", "Cancelamento feito por você", "“Você cancelou a corrida” agora é reconhecido: a corrida sai do ganho e a trava 99/Uber libera sozinha. Aceitou por engano e voltou para a tela inicial sem iniciar a viagem? Também conta como cancelada."),
                Item("💰", "Horas online de verdade", "O painel só conta horas enquanto chegam ofertas ou há corrida em andamento. Pausa de mais de 20 min e a tela “Você está offline” não contam mais, nem o app aberto sem você estar online. Agora mostra também o tempo em corrida e o ganho por hora em corrida."),
                Item("🧾", "Fim das corridas fantasmas", "Corrida que o app não viu terminar não fica mais aberta para sempre (ela inflava as horas e entrava na fila de corridas novas)."),
                Item("📸", "Foto da corrida com o card", "A foto guardada agora junta o card do filtro em cima da tela da 99/Uber, para comparar o que o app decidiu com o que apareceu."),
                Item("📏", "Quanto fora da área", "Quando o app sabe o número da rua, o card diz quanto o endereço fica fora da área (ex.: “1,8 km fora da área”).")
            )
        ),
        Release(
            versionCode = 10, versionName = "1.9", date = "17/11/2026",
            items = listOf(
                Item("📱", "Motor da Uber com qualquer Wi-Fi", "Depois de reiniciar o celular, basta conectar em qualquer Wi-Fi por uns 10 segundos, até no roteador de outro celular sem internet. O app liga o motor sozinho, sem você abrir nada, e ele segue no 4G/5G até o próximo reinício. Antes, Wi-Fi sem internet não era reconhecido.")
            )
        ),
        Release(
            versionCode = 9, versionName = "1.8", date = "17/11/2026",
            items = listOf(
                Item("🎨", "Cores com uma piscadinha", "O app agora se veste com as cores dos colegas: preto e verde no estilo Uber quando está ligado, amarelo no estilo 99 para dinheiro e pausa, e vermelho no estilo iFood para risco e o que está faltando. No painel de Ganhos, a 99 aparece em amarelo e a Uber em preto.")
            )
        ),
        Release(
            versionCode = 8, versionName = "1.7", date = "17/11/2026",
            items = listOf(
                Item("🛠️", "Fim dos cancelamentos falsos", "O atalho de voz \"OK, corrida cancelada\" que fica no mapa da 99 às vezes era lido junto com o nome da rua e o app achava que a corrida tinha sido cancelada: tirava do ganho e soltava a trava no meio da viagem. Corrigido."),
                Item("🚗", "Corrida aceita durante a viagem", "Quando a 99 manda a próxima corrida antes de você terminar a atual, ela agora espera na fila. Antes a corrida nova era marcada como concluída na hora em que a anterior terminava."),
                Item("💰", "Valor da corrida mesmo com a tela borrada", "Se o preço não der para ler, o painel de Ganhos usa o R$/hora da 99 para estimar o valor (marcado como \"estimado — confira\") em vez de gravar R$ 0."),
                Item("🔒", "Corrida não se perde ao religar", "Desligar e religar o filtro (ou uma atualização) no meio de uma corrida não faz mais o app esquecer dela."),
                Item("⏱️", "Botão OFF sem religar sem querer", "Um toque rápido logo depois de desligar caía no botão OFF que acabou de aparecer e religava o filtro. Agora ele ignora toques no primeiro segundo."),
                Item("✅", "Aceite que não virou corrida", "Se o aceite automático não pegar (outro motorista levou), a corrida sai do ganho sozinha depois de 1 min e meio na tela livre.")
            )
        ),
        Release(
            versionCode = 7, versionName = "1.6", date = "17/11/2026",
            items = listOf(
                Item("✨", "Visual novo", "Cada assunto tem a sua cor (dinheiro em âmbar, mapa em azul, regras em violeta, risco em vermelho), ícones de verdade no lugar dos emojis e um topo com o estado do filtro sempre à vista."),
                Item("🚦", "Verificação do app que diz o que falta", "Cada item aparece em verde (pronto), amarelo (recomendado) ou vermelho (falta), com uma frase simples do que fazer e um botão “Resolver” que abre a tela certa do Android."),
                Item("❓", "Botões de ajuda", "Toque no “?” ao lado de qualquer opção para ver o que ela faz, quando usar e um exemplo do dia a dia."),
                Item("🔤", "Textos mais claros", "Todas as opções foram reescritas com palavras do dia a dia do motorista."),
                Item("🎬", "Transições suaves", "As abas aparecem com movimento, as seções abrem e fecham sem pular, o cartão principal muda de cor com o estado e as chaves dão um toque leve ao virar."),
                Item("🎨", "Cartão principal colorido", "Verde quando o filtro está ligado, laranja na pausa (com botão para sair dela), vermelho quando falta uma permissão e cinza quando está desligado.")
            )
        ),
        Release(
            versionCode = 6, versionName = "1.5", date = "17/11/2026",
            items = listOf(
                Item("🧲", "Corrida que leva você para a área", "Embarque fora da área com destino dentro agora é ✔ e conta como corrida boa (pode ser aceita sozinha). Antes era recusada. Embarque em zona proibida continua recusado, e o limite de km até o embarque continua valendo. Dá para desligar em Zonas."),
                Item("🏠", "Zona 1 é a principal", "A primeira zona criada é a sua área principal: corrida de uma zona adicional voltando para a Zona 1 não conta mais como \"entre zonas\"."),
                Item("🟣", "Entre zonas: recusar e fechar", "O botão agora diz o que faz: com \"Permitir corridas entre zonas\" desligado, a corrida entre zonas é recusada e fechada sozinha."),
                Item("🃏", "Card de exemplo corrigido", "O exemplo de \"Local incerto\" agora mostra a dúvida no destino (o embarque fora não é mais motivo de dúvida).")
            )
        ),
        Release(
            versionCode = 5, versionName = "1.4", date = "17/11/2026",
            items = listOf(
                Item("💰", "Painel de Ganhos", "Nova tela com bruto, gastos e líquido em 7, 15 e 30 dias, semana de segunda a domingo, balanço do mês, horas trabalhadas, R$/h e R$/km reais, melhores horários e de onde veio o dinheiro (99 e Uber na mesma conta)."),
                Item("🧾", "Gastos e extras", "Lance pneu furado, troca de óleo, lavagem, combustível, gorjetas e bônus. Gastos fixos mensais (aluguel do carro, seguro, celular) entram rateados por dia."),
                Item("✅", "Vale a pena?", "Diga quanto vale sua hora e o balanço do mês mostra se está compensando, com projeção do fim do mês e meta semanal com barra de progresso."),
                Item("🚗", "Corridas registradas sozinhas", "Aceite automático ou no dedo vira corrida no painel; a tela de avaliação conclui e a de cancelamento tira do ganho. Dá para corrigir qualquer corrida."),
                Item("⏯️", "Botão de 3 estados", "ON → PAUSA (só lê, não aceita nem recusa) → OFF (desliga a leitura de tela, para apps de banco)."),
                Item("⏱️", "OFF com contagem regressiva", "No OFF o botão fica na tela contando o tempo (padrão 10 min, ajustável). Toque para religar; segure para esconder. Acabou o tempo, o app fecha para poupar bateria."),
                Item("🧩", "Bloco \"Filtro\" nas Configurações rápidas", "Religue ou desligue o filtro pela cortina de notificações."),
                Item("🗺️", "Mapa de zonas renovado", "Busca de endereço, botão da sua localização, lista de zonas, editor para renomear, trocar permitida/proibida, arrastar e inserir pontos. Apagar tudo agora pede confirmação."),
                Item("🎨", "Cor do card por zona", "Pinte o card de cada zona adicional (roxo por padrão) para saber o destino sem ler. Desligado por padrão."),
                Item("📏", "R$ mínimo por km", "Recusa corridas abaixo do valor por km que você definir. Desligado por padrão."),
                Item("🔁", "\"Continuar aceitando\" da 99", "O app volta a tocar sozinho em \"Continuar aceitando solicitações\"."),
                Item("⛽", "Ícones de combustível e lucro", "⛽ e 💰 voltaram ao card da corrida."),
                Item("🛠️", "Correções", "\"OK, corrida cancelada\" do mapa da 99 não é mais lido como cancelamento; divisa mostra \"por dentro/por fora\" em vez de metros negativos."),
                Item("📋", "Logs muito mais completos", "Guarda dias de histórico, regras ativas, mudanças de regra, ciclo da corrida, ganhos, status a cada 10 min (bateria, leituras) e travamentos.")
            )
        ),
        Release(
            versionCode = 4, versionName = "1.3", date = "",
            items = listOf(
                Item("🧭", "Demarcação de área", "Regras por rua e por número, divisa e local incerto."),
                Item("🎨", "Visual novo", "Painel organizado em abas e card de corrida redesenhado."),
                Item("📱", "Instalação e status", "Guia de instalação e status de cada recurso.")
            )
        ),
        Release(
            versionCode = 3, versionName = "1.2", date = "",
            items = listOf(
                Item("🗺️", "Zonas desenhadas no mapa", "Polígonos e círculos como área permitida ou proibida."),
                Item("🔒", "Modo duplo 99 + Uber", "Ao aceitar numa, a outra fica travada."),
                Item("⛽", "R$/h líquido", "Desconta o combustível do trajeto inteiro."),
                Item("📸", "Print de cada oferta", "Guardado só no app, aberto pelo histórico."),
                Item("❤️", "Passageiros favoritos", "Aviso 30, 20 e 10 minutos antes.")
            )
        )
    )

    /** Releases mais novos que a ultima versao vista (todos se nada foi visto). */
    fun newerThan(lastSeen: Int): List<Release> = releases.filter { it.versionCode > lastSeen }
}
