# Plano de implementação da expansão do Ligeirinho

**Para revisão do proprietário e do Gemini · 19/12/2026 · Sem autorização para implementação.** Base local 3.55 (77), Android mínimo 30, alvo 36. A inspeção anterior registrou 3.53 (75) no Moto G86. Confirmar novamente antes de qualquer atualização. Este plano não altera código, configurações, dados nem aplicativos instalados.

## Decisão executiva

Recomendo aprovar primeiro **a Fase 0**. Ela separa expectativas antigas de defeitos, estabelece uma referência reproduzível de Uber Moto e 99 Moto e prepara testes sem depender de cadastro nas outras plataformas. O primeiro piloto no aparelho seria iFood, com pacote distinto e apenas leitura. Depois viria o inDrive, que exige separar cartões. Carro fica em comparação paralela, sem substituir o leitor atual. Compartilhar uma janela com Uber ou 99 é a última etapa, pelo risco de a mesma oferta receber duas interpretações.

**Invariantes de liberação.** Zero regressão observável em Moto, inclusive tempo e ordem das ações. Nenhuma alteração na rota `trafficVehicle = "car"`. A BETA nasce desligada e nunca aciona toques, áudio, mensagens, prints automáticos, histórico, ganhos ou coordenação de corridas. Uma única violação suspende a etapa. Zero divergência em um conjunto finito é requisito de passagem, não promessa de comportamento em qualquer celular.

| Marco | Resultado que autoriza o seguinte | Entrega no aparelho |
|---|---|---|
| 0A–0C | Falhas explicadas, expectativas aprovadas, contraste corrigido e repetição de Moto sem diferenças | Primeiro emulador. Referência 3.55 no G86 só após autorização e verificação da assinatura |
| 1A–1C | iFood distingue oferta de saldo e cede à Uber/99 mesmo durante OCR | Somente observação, adesão explícita |
| 2A / 2B | Listas separadas no inDrive e relatório independente de Carro | inDrive observacional. Carro começa apenas no laboratório |
| 3A–3C | Extras opcionais sem mudança de decisão, tempo ou captura padrão | Apenas para saídas estáveis autorizadas. BETA continua silenciosa |
| 4A–4E | Keeta confirmado. Cada otimização passou isolada em A/B | Uma opção por vez, em leitores novos |
| 5A / 5B | Nenhuma colisão no mesmo pacote. Vínculos regionais validados individualmente | Bloqueado por padrão, uma modalidade ou pacote de cada vez |

## 1. Reconciliação das evidências

Li a [equivalência técnica](EQUIVALENCIA_TECNICA_LIGEIRINHO_X_GIGU.md), a [revisão da auditoria](REVISAO_AUDITORIA_GEMINI.md), a [descoberta](GIGU_DESCOBERTA.md), a [matriz](MATRIZ_SUPORTE_BETA.md), a [inspeção no aparelho](gigu_1315/INSPECAO.md), os [oito exemplos](gigu_1315/exemplos.csv) e as capturas de [apps](gigu_1315/apps.png), [cartão](gigu_1315/card.png), [automações](gigu_1315/automacoes.png) e [prévia](gigu_1315/exemplo.png). As conclusões abaixo substituem as classificações divergentes nesses documentos, sem editar os originais.

### 1.1 As sete falhas

**Concordo com a divisão 5 + 1 + 1. Corrijo a classificação anterior de duas falhas geográficas.** As execuções completas desta investigação, anteriores ao pedido de somente planejar, registraram por variante 455 casos, 441 aprovados, 7 falhas e 7 ignorados em `sideloadDebug` e `playDebug`. São as mesmas sete falhas. Node passou em 49/49. A análise causal a seguir cruza o XML, as entradas, os cálculos e os ramos do fonte. Os testes de controle propostos ainda precisam ser executados. Uma primeira asserção falha pode esconder outras.

| Caso e localização no teste | Causa conferida | Decisão proposta para 0A |
|---|---|---|
| D1 · `CoreFeaturesTest.kt:557–569` | Espera filtro/h ligado a 30, bruto, km desligado a 1,10, metas especiais 30 e nota desligada. `FilterConfig.kt:95–134` traz hora desligada a 25, líquido, km ligado a 1,40, metas especiais 25 desativadas e nota ativa a 4,75. | Atualizar o contrato do construtor após OK. Separar dele instalação limpa, migração, primeira seleção e guardas sem área. Verificar todas as asserções seguintes. |
| D2 · `DriverPresetsTest.kt:61` | Fluxo Rápido Moto espera R$ 1,10/km. `DriverPresets.kt:403–407` especifica 1,40. | Esperar 1,40 no preset de fábrica, mantendo presets salvos. |
| D3 · `NineNineContinueAndPerKmTest.kt:80–85` | Espera filtro/km desligado. O padrão é ligado. O restante do caso já desliga explicitamente o filtro. | Renomear e separar o padrão ligado do comportamento desligado. Preservar o teste de `UNKNOWN_KEEP`. |
| D4 · `CoreFeaturesTest.kt:1183–1206` | A configuração desliga hora e distância de busca, mas herda km ativo. `14,09 / (2,5 + 8,0) = 1,3419`. Mesmo com a tolerância 0,0001, é inferior a 1,40. O texto estimado de 1,40 não substitui essa divisão. `AreaEvaluator.kt:287–295` gera violação financeira que pode resultar em `OUTSIDE_AREA`. | Desligar só o filtro/km no teste espacial e verificar rua interna, limítrofe, externa e índice vencido. Criar o par com filtro ligado e exigir motivo R$/km. Não mudar a geometria. |
| D5 · `FlowLogicAuditTest.kt:96–117,439–453` | O teste desliga `fuelCostEnabled`, mas herda `useNetHourlyRate=true`. `FuelCalculator.estimateForFilter` ignora a preferência de exibição. `TrafficCheck.kt:525–528,685–686` seleciona o líquido. Em 14,8 min, bruto 7,30 × 60 / 14,8 exibe 29,59. Com 5,5 km a 6,29/47, exibe 26,61 líquidos. | Fixar bruto explicitamente no teste de truncamento e adicionar o caso líquido. Ambos abaixo de 30. |
| B1 · `PacoteABCFixesDec05Test.kt:126–129` | A entrada é uma passarela cerca de 5 m fora. `LocationRules.kt:421–429` trata barreira viária ou ferroviária fora, mas a até 45 m, como `UNCERTAIN` após checar área proibida. | Manter a regra. Separar POI comum fora, barreira a 44/45/46 m e bloqueio prioritário. Controlar a distância efetiva calculada em vez de confiar no nome da variável. |
| C1 · `CoreFeaturesTest.kt:1241,1254` | Defeito real de contraste do cartão. `#330A0A` seleciona a família vermelha noturna em `CardPalette.kt:263–265,540–544`. Acento `#F87171` sobre `#991515` fica próximo de 3,07:1, abaixo de 4,5. A luminância do topo também excede 0,045. | Ajustar o par fundo/acento da família noturna, conferir ambos os fundos e células, mantendo opacidade. Não reduzir os limiares nem alterar os detectores de pixels da Uber. |

**Risco adicional de D1.** `ConfigRepository.kt:119–138` grava autoaceite, autorrecusa e continuar desligados na primeira instalação antes da escolha inicial. Alguns booleanos do construtor são verdadeiros. Copiar os padrões de um para o outro poderia ativar ações indevidas. Validar separadamente instalação nova, upgrade, preferências existentes e troca de veículo. Não normalizar a conta do usuário durante um teste.

### 1.2 O que confirmei e o que relativizo

| Ponto | Parecer e evidência | Consequência |
|---|---|---|
| View IDs | **Concordo.** `res/xml/accessibility_service_config.xml:5` declara `flagReportViewIds`. Nenhum uso de `viewIdResourceName`, getter ou busca por ID identificado no Kotlin de produção. Há uso de texto, descrição e limites de nós. | Implementar sinal opcional por perfil na Fase 4, sem exigir novos privilégios nem confundir ausência de ID com tela negativa. |
| Som e voz | **Concordo em parte.** `RouteAlertPlayer` tem aviso de piora de rota, sem som selecionável por categoria. O resumo atual passa por `UberAccessibilityService.kt:5175–5226` e `OfflineVoiceListener.kt:86–116`, com janela de voz, permissão e modelo Vosk. `AccountGate.kt:627–630` aceita **Pro ou trial**, não somente Pro. | Separar locução de escuta, manter a política comercial até decisão e nunca duplicar uma fala. |
| Print | **Concordo com ressalva.** Disponível nas duas variantes, **desligado de fábrica**. `ConfigRepository.kt:293,1319–1328,1369–1371`, `UberAccessibilityService.kt:1066,2303`. Play usa armazenamento interno. Sideload pode usar diretório externo privativo e JSONL. | Não assumir que a galeria Play fornece os frames limpos do replay nem que habilitar a BETA autoriza guardar imagens. |
| Metas e veículo | **Concordo.** Entre as metas numéricas citadas, só a mínima por hora admite override Uber e regra Negocia (`FilterConfig.kt:338–346`). Existem ainda regras específicas de risco 99 e paradas Uber. O seletor aplica proposta e consumo, sem trocar o leitor. Tipo e preço do combustível são compartilhados. `ConfigRepository.kt:269–270` e `server/lambda/index.mjs:2278` mantêm rota carro. | Não introduzir metas por app nem trocar roteamento nesta expansão. |
| GigU e prints | **Concordo no intervalo entre versões.** `CdgScreenshotSettings`, `cdg-captures`, `cdg-capture-writer`, `cdg-capture-retention` e `capture_keeps` aparecem na 1315 e estão ausentes na 1305 examinada. `CdgServices.b:04f6` aplica filtro de sinal depois do valor mínimo. | São persistência e retenção de imagens. Sua presença não prova aumento de frequência do OCR. |
| Janela e escala | **Concordo.** Na 1315, `lq0.j:0000–0038` classifica largura ≥85% como FULL. `CdgServices.u:0068–0090` usa a imagem inteira nessa classe, mesmo em uma janela baixa. Fora dela há interseção. `CdgServices.H` atualiza métricas. | Recortar em ambos os eixos na BETA. Slot lateral não identifica um cartão dentro de lista. |
| Borda da prévia | **Concordo só para a prévia.** `CdgResult.forPreview:00d8–0119` usa km e hora habilitados. Verde vale 2, amarelo 1, vermelho 0. Com ambos, soma ≥3 dá verde, 2 amarelo, ≤1 vermelho. Com um, segue o indicador. Sem ambos, amarelo. Nota não entra. Na oferta real há resultado do módulo e regra mínima. | Não copiar a borda como autorização de aceitar. Manter sinal global compatível com o motivo do Ligeirinho e símbolos além da cor. |
| Escala, repetição e gatilhos | **Concordo com limites.** `CdgServices.G`, `dp0.apply`, `ro0.onSuccess` e `lq0.i/q/x` indicam ajuste posterior, nova leitura condicional do mesmo bitmap, comparação de campos e assinatura que omite `rating`. O segundo OCR não é uma espera fixa. SAD e gatilhos dependem da configuração. | Uma nota nova ou preço alterado não pode desaparecer em cache. A/B por técnica. |
| Ciclo do GigU | **Divergência de certeza.** A comparação final de valor + distância, às vezes tempo, não testa os 7 s naquele ramo. Há outras assinaturas, retenção por pacote, limpeza ao parar e recuperação de ciclo preso. Não foi medida perda inevitável de uma oferta real nem ausência universal de limpeza. | Não deduplicar só por preço/distância. Separar identificação, atualização e fim confirmado. |
| Catálogo e precisão | **Concordo com 13 perfis BR compilados e 10 visíveis.** As plataformas adicionais e variantes regionais não estão todas validadas. A presença de uma opção não prova precisão nem universalidade de pacote. | Regras, IDs, scripts ativos e layouts reais continuam desconhecidos. Não equiparar Flash, Delivery, Direct e comida pelo nome ou ícone. |

Outros achados locais úteis para a revisão do Gemini. Em `wo0.a:02a2–02cd` o limite de altura é superior a 120 px e o descarte de quadrados depende do tipo da janela. Em `ro0.onSuccess:007f–009e` a filtragem superior descarta linhas **monetárias** no limite, não todos os textos. A comparação visual exclui a faixa inteira de 7,5%. O agrupamento vertical de blocos antes de ler linhas pode misturar colunas. Na BETA, segmentar antes. A exclusão geométrica de caixas do próprio overlay não recupera conteúdo já encoberto. O gravador de ofertas do GigU tem outra verificação de repetição em `CdgSyncableResultDatabase.lambda$add$0`. Oferta gravada não equivale a ganho confirmado.

### 1.3 Conferência numérica dos oito exemplos

Valores em R$/h. GigU é a prévia bruta. Para Uber no Ligeirinho, `UberCaptureModule.kt:532–567` usa o maior entre duração lida e 1,4 min/km por trecho, mais 2 min e 2 por parada. O piso não elevou estes oito tempos. Líquido estimado desconta apenas combustível a R$ 6,29/L, com 47 km/L ou 10 km/L. A tabela usa **truncamento de exibição** de `FuelCalculator.hourlyAmount` nas três colunas Ligeirinho. Comparações internas mantêm precisão. Não transportar a fórmula de espera para entregas.

| # | Valor | km | Min + paradas | Min efetivos | GigU | Lig. bruto | Moto líquido | Carro líquido |
|---|---:|---:|---|---:|---:|---:|---:|---:|
| 1 | 20,21 | 11,7 | 23 + 1 parada | 27 | 52,72 | 44,91 | 41,43 | 28,55 |
| 2 | 14,72 | 3,4 | 9 + 0 | 11 | 98,13 | 80,29 | 77,80 | 68,62 |
| 3 | 24,57 | 11,8 | 32 + 0 | 34 | 46,07 | 43,35 | 40,57 | 30,26 |
| 4 | 12,19 | 7,4 | 20 + 2 | 26 | 36,57 | 28,13 | 25,84 | 17,38 |
| 5 | 24,19 | 9,0 | 34 + 0 | 36 | 42,69 | 40,31 | 38,30 | 30,88 |
| 6 | 30,58 | 12,3 | 40 + 0 | 42 | 45,87 | 43,68 | 41,33 | 32,63 |
| 7 | 42,11 | 25,7 | 52 + 0 | 54 | 48,59 | 46,78 | 42,96 | 28,82 |
| 8 | 16,13 | 9,0 | 23 + 0 | 25 | 42,08 | 38,71 | 35,82 | 25,12 |

Os 16 indicadores de km e hora do CSV conferem. No ensaio de texto desta investigação, os oito modelos com marcadores UberX, Exclusivo e Aceitar foram lidos, inclusive sem preferência explícita. Sem os marcadores, os oito retornaram nulo. Usei endereços sintéticos e texto sem bitmap nem caixas. É evidência sobre o interpretador, não sobre taxa de acerto em campo. O cálculo de Carro acima é matemático. Chamar uma estimativa de “mais realista” exige comparar com durações e custos observados.

## 2. Fronteiras do projeto e riscos que mudam a ordem das fases

### 2.1 Arquivos congelados e pontos de integração

Caminhos relativos à raiz do repositório. Nas listas de arquivos, `M/` significa `app/src/main/java/com/ligeirinho/filtrocorridas/`, `T/` significa `app/src/test/java/com/ligeirinho/filtrocorridas/`, `D/` significa `app/src/debug/java/com/ligeirinho/filtrocorridas/`, `B/` significa `M/beta/` e `A/` significa `app/src/main/assets/beta/`. Nomes entre chaves indicam arquivos separados com o mesmo prefixo e extensão. Listas fechadas por etapa. Se surgir outra dependência compartilhada, revisar o plano antes de mexer nela.

Congelar por SHA-256 e comparação no Git desde o marco inicial os nove arquivos abaixo. Não há necessidade planejada de editá-los nem para Carro. Qualquer exceção exige proposta separada e nova autorização.

- `M/driver/{UberCaptureModule,NineNineCaptureModule,AppCaptureRouter}.kt` e, adicionalmente, `M/driver/DriverCaptureModules.kt`.
- `M/engine/{RideOfferParser,OfferCycleGuard,DualRideCoordinator,RideLedgerTracker}.kt`.
- `M/service/{ServiceTaps,ServiceNegocia}.kt`.

Não alterar `M/engine/{AreaEvaluator,TrafficCheck,LocationRules,ParsedRideOffer}.kt`, `M/model/{FilterConfig,DriverPresets}.kt` ou `server/lambda/index.mjs` para acomodar a BETA. Manter o motor de decisão atual, os delays, o tratamento de tela apagada e os caminhos de clique. O único ponto de captura compartilhado previsto é `M/service/UberAccessibilityService.kt`. Não há novo serviço de acessibilidade.

| Risco confirmado ou provável | Decisão de contenção |
|---|---|
| `ParsedRideOffer` presume 99. `UberAccessibilityService.kt:727,740,1032` também tem alternativas binárias. `EarningsStore.kt:419–425` soma como 99 toda corrida não cancelada que não seja Uber. | A BETA não constrói `ParsedRideOffer` nem escreve em `EarningsStore`. Identidade explícita ou descarte. |
| `processParsedScreen` atualiza ledger e coordenação em 1403–1420. O ramo de continuar em 1468 tem condição própria antes de `forActions`. `ServiceTaps.kt:107` tem alternativa genérica. | Não usar `actionsPaused`, módulo 99, botão de pausa nem `processParsedScreen` como isolamento. Proibir dependências em testes e contar efeitos em execução. |
| `state.isMonitored` depende da configuração. Um app desmarcado pode continuar visível. Uma janela Uber pode aparecer enquanto o OCR da BETA processa. | Avaliar janelas realmente visíveis por pacote exato, sondas e tarefas pendentes. Invalidar resultados tardios. Incerteza de foco, tela bloqueada ou rotação suspendem o piloto. |
| A captura de tela do Android é compartilhada. Uma captura nova pode atrasar a próxima da Uber. | Não enfileirar capturas experimentais. Sem disputa, no máximo uma em andamento. Medir também transição iFood → Uber no pior instante. Qualquer perda por intervalo de captura bloqueia integração ao vivo. |
| O modelo de OCR usa Play Services (`app/build.gradle.kts:165`). Disponibilidade do modelo, licença, voz e rede são condições distintas. | Laboratório com modelo preparado e versão registrada. Testar ausência do modelo. Nunca contornar a licença. BETA sem IA remota, telemetria, uploads ou gravação automática. |
| `tools/replay_phone_shots.py:149–210` pode buscar o primeiro celular, instalar com permissões, mudar ajustes e apagar diretório de teste. A activity de debug é exportada. | Modo novo exige fonte local sanitizada, serial explícito de emulador, pacote debug comprovado e pasta nova por execução. Nenhum comando legado que altere permissões, configurações ou dados do telefone. Comandos de lote limitados a debug, sem caminhos arbitrários. |
| Projeto já possui mudanças locais. Debug, Play e sideload compartilham o ID. `allowBackup=false`. O binário do aparelho pode ter assinatura e código de versão diferentes. | Não tratar HEAD como cópia fiel, não sobrepor debug ao app real, não desinstalar. Para rollback usar chaves locais e atualização corretiva assinada, nunca depender de downgrade ou backup Android. |

### 2.2 Contratos de implementação própria

**Sem código ou assets do GigU.** Kotlin tipado e JSON local empacotado, versionado e protegido pela assinatura do aplicativo. Sem Lua, download de expressão executável, avaliação dinâmica, OTA, nova dependência nativa ou permissão. Descritor com `schemaVersion`, `profileVersion`, `profileId`, pacotes, variantes verificadas, idioma, capacidades, IDs opcionais, marcadores positivos e negativos, campos e referências a extratores Kotlin pré-aprovados. Valores desconhecidos, colisões, estruturas enormes ou incompatibilidade desabilitam só o perfil. Sem regex arbitrária em JSON. Validação no build e na leitura.

| Eixo | Tipo | Fronteira |
|---|---|---|
| Veículo | `VehicleProfile` atual, Moto ou Carro | Regras financeiras e consumo. Não escolhe o leitor do pacote. |
| Pacote | `PackageBinding` | Identidade Android original, comparação **case-sensitive** e integral, sem `contains`, conversão para minúsculas ou curingas. N pacotes explicitamente cadastrados podem apontar à mesma família. |
| Família visual | `LayoutFamily` | Layout e versão, marcadores e segmentação. Um pacote pode ter múltiplos candidatos. Dois resultados incompatíveis implicam ambiguidade. |
| Domínio | `OfferDomain` | Passageiro, encomenda ou comida. Define quais campos fazem sentido e se agrupamentos são esperados. |
| Superfície | `OfferSurface` | Cartão único, negociável ou lista. A lista pode conter cartões negociáveis. Superfície não é veículo ou domínio. |

**Dados e dependências permitidas.** A camada de Android fornece cópias imutáveis e não conserva referências de nós, janela ou bitmap no modelo. A camada de extração é Kotlin puro, com relógio e fonte de quadros substituíveis. O único destino do resultado BETA é uma visualização informativa sem interação.

- `BetaScreenObservation` contém geração da sessão, ID do quadro, tempo monotônico, pacote original, ID e camada da janela, rotação, dimensões reais, limites de janela e recorte, transformação de coordenadas, caixas excluídas, linhas OCR e qualidade. Coordenadas inteiras esquerda/topo inclusivos e direita/base exclusivos. Cada observação é de uma única janela.
- `BetaWindowResolver` escolhe no máximo uma janela elegível em primeiro plano. Converte as coordenadas de `WindowMetrics` para o bitmap com deslocamento, rotação e escalas X/Y. Intersecta com o bitmap **mesmo se a largura for 100%**. Rejeita transformação incerta, limites vazios, janela protegida ou conteúdo ocluído. Nenhuma tentativa de furar captura protegida.
- `BetaCardExtractor` retorna zero ou mais `BetaCardOffer`. Cada cartão possui retângulo próprio, identificador opcional de pedido, campos com valor, unidade, fonte e evidências geométricas. Dinheiro em centavos, distância em metros, tempo em segundos. Estado de campo entre observado, derivado, não aplicável, não informado, falha de OCR e conflitante. Não transformar ausência em zero.
- `BetaCardOffer` separa oferta base, total anunciado, adicionais incluídos, separados ou incertos, lista ordenada de coletas/entregas, pedidos, trechos, distância e duração totais, proposta atual, faixa negociada, nota opcional e destino parcial. Não somar total e trechos. Só somar trechos completos, disjuntos e do mesmo cartão. Exibir `+R$` à parte se inclusão desconhecida. Não interpretar pedido duplo como parada de passageiro.
- Sem duração explícita total ou composição integral de tempos explícitos, **R$/h e R$/min indisponíveis**. Sem distância válida, sem R$/km. Não aplicar nota mínima quando inaplicável. Sem destino suficiente, área indeterminada. Nenhuma recomendação automática. Se faltar preço confiável, não exibir uma oferta como completa.
- `BetaObservationDedup` usa sessão, janela, pacote, perfil, ID quando existente e evidências de rota/loja e posição. Preço ou ETA são revisões possíveis e não identidade exclusiva. Mudança de centavos atualiza o cartão certo. Desaparecimento confirmado por tela negativa confiável, remoção de janela ou troca de contexto encerra a identidade imediatamente. OCR vazio ou falha isolada oculta o cartão e suspende a leitura, sem contar evento novo. Dois quadros válidos consecutivos sem o cartão confirmam ausência quando não houver evento explícito. Se uma oferta idêntica retornar após fim, criar outra. Não herdar campos entre IDs ou entre cartões ambíguos.
- `BetaObserverCoordinator` recebe só uma função restrita de captura, relógio, política, extratores e saída visual. Nada de referência geral ao serviço nos extratores. Estados desligado, aguardando, lendo, mostrando, suspenso e bloqueado por falha. Sem fila e sem retry contínuo. Exceções de cancelamento propagadas, recursos sempre liberados ao concluir a tarefa de OCR. Uma tarefa cancelada não pode publicar.

## 3. Verificação e reversão comuns

**Todos os comandos abaixo são para execução futura, após aprovação.** Rótulos V, L, G, A e P são atalhos documentais para os blocos correspondentes. Novos scripts e opções são entregas planejadas, não existem hoje. Não rodar o replay atual como se já aceitasse o contrato futuro.

### V · Testes existentes em PowerShell, raiz do projeto

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$Adb = Join-Path $Sdk 'platform-tools\adb.exe'
$Bt = Join-Path $Sdk 'build-tools\36.0.0'
git status --short
git diff --check
.\gradlew.bat --offline --continue --console=plain :app:testSideloadDebugUnitTest :app:testPlayDebugUnitTest
node --test server/lambda/server.test.mjs tools/test_landing.mjs
```

Registrar saídas e códigos separadamente. Em 0A guardar os XMLs de `app/build/test-results/test{Sideload,Play}DebugUnitTest/` e ler as asserções. Após 0A exigir **zero falhas, zero erros, nenhum novo ignorado**, no mínimo 448 aprovados por variante dentre os 455 originais e todos os novos obrigatórios. Não declarar 455/455 se sete não executaram. Identificar os três casos de `LogReplayTest`, V2/V3, `RealTransitLiveAuditTest` e `ValidacaoOlariaTest`, anexar motivo e só habilitar com insumos e acesso apropriados. Não chamar produção no laboratório. Node pelo menos 49/49 existentes. Cache Gradle ausente é bloqueio de ambiente, não permissão para pular testes.

### L · Laboratório futuro de 0B–0C

Preparação única em AVD descartável e dedicado, sem contas ou dados do motorista. A versão 2 de replay deve exigir serial de emulador e negar dispositivo físico, inclusive se o serial for omitido. Verificar que `emulator-5554` é o AVD de teste antes de usar. Não compartilhar com o app real. Instalar só no emulador do laboratório após aprovação. Modelo ML Kit disponível antes de desconectar a rede. Nunca baixar imagens automaticamente.

```powershell
$Emu = 'emulator-5554'
$Lab = 'build\expansao'
$Corpus = Join-Path $env:USERPROFILE 'LigeirinhoLab\anonimo'
& $Adb devices -l
& $Adb -s $Emu emu avd name
.\gradlew.bat --offline :app:assembleSideloadDebug
& $Adb -s $Emu install -r 'app\build\outputs\apk\sideload\debug\app-sideload-debug.apk'
python tools/lab_manifest.py verify --root $Corpus --schema tools/lab/manifest_v2.schema.json
python tools/lab_manifest.py matrix --root $Corpus --out "$Lab\matrix"
```

Executar por conjunto e variante conforme a tabela de fases. O script V2 empacota apenas entradas autorizadas, usa `SIM_AUDIT_ALL` em ambiente debug, aguarda confirmação de lote e valida IDs, quantidade e versão do APK. Não instala nem concede permissões. Para comparar duas builds repetir a preparação de APK no emulador e manter a referência imutável em outra pasta.

```powershell
$Suite = 'moto'
$Modo = 'baseline'
python tools/replay_phone_shots.py --lab-v2 --serial $Emu --dir "$Lab\matrix" --suite $Suite --mode $Modo --out "$Lab\$Suite\$Modo"
```

### G · Comparação obrigatória

```powershell
python tools/lab_diff.py --oracle "$Corpus\oracle.jsonl" --actual "$Lab\$Suite\$Modo\audit_results.jsonl" --suite $Suite --policy tools/lab/gates.json
python tools/lab_diff.py --baseline "$Lab\moto\baseline\audit_results.jsonl" --actual "$Lab\moto\beta-off\audit_results.jsonl" --suite moto --policy tools/lab/gates.json
python tools/lab_diff.py --baseline "$Lab\moto\baseline\audit_results.jsonl" --actual "$Lab\moto\beta-on\audit_results.jsonl" --suite moto --policy tools/lab/gates.json
python tools/lab_manifest.py check-freeze --lock tools/lab/moto.lock.json
```

Para cada par indicado, atribuir `$Suite` e `$Modo` e repetir L (bloco de execução) e a primeira linha G. Sempre repetir `moto` em `beta-off` e `beta-on`, depois as outras três linhas G. Em 0C, os modos off/on são controles idênticos do laboratório até a integração real. Não declarar que validam o gancho antes de 1C. Qualquer falta de arquivo, caso, resultado, versão ou amostra mínima retorna erro. Não atualizar referência para aceitar uma regressão.

**Critérios M, B e R aplicáveis a todas as fases após 0C**

- **M — Moto.** Comparar mesma versão do modelo, mesmo aparelho, tema, sequência e estado inicial. Zero diferenças de identificação, campos, decisão, motivo, destino, cálculo, presença, ciclo, acionamento previsto, ordem, atraso configurado, voz, conflito, persistência e Negocia. Instrumentar comandos em memória, nunca executar ações de teste em conta real. Nenhum toque extra, perdido ou deslocado numa entrada idêntica. Separar alterações visuais aprovadas de contraste da equivalência funcional. O oráculo humano valida acerto e a referência anterior mede regressão. Um defeito conhecido não vira resultado correto por estar no baseline.
- **B — BETA.** Por layout, mínimo inicial de 30 ofertas e 20 negativos independentes para desenvolvimento. Reservar **outro** conjunto cego de pelo menos 30 ofertas e 20 negativos por piloto antes de campo, sem compartilhar viagens nem variantes da mesma imagem. Uma tela com vários cartões conta por cartão pareado. FP inclui cartão inexistente, duplicado ou origem errada. FN inclui cartão real omitido. Denominadores explícitos por layout e por sessão. Exigir zero FP nos negativos, zero mistura, zero campo fabricado, FN ≤5% e ≥95% de acerto de preço e distância entre todas as ofertas legíveis anotadas, contando omissões como erro. Preço exato em centavos, distância ±100 m, duração ±60 s quando fornecida, zero inversão origem/destino. Relatar taxa de campos indisponíveis à parte. 30 exemplos permitem no máximo um erro nessa métrica. Amostra pequena não comprova percentual populacional.
- **R — Recursos, concorrência e desligamento.** Pelo menos três pares de execuções alternadas, 100 transições medidas por condição após aquecimento, com aparelho, temperatura e energia comparáveis. Medir do evento à primeira leitura correta, duração OCR, p50/p95, erros de captura, CPU, memória e chamadas/min. Separar replay de aparelho. Sem regressão detectável em Moto. Proponho tolerância de ruído de medição de 5 ms em p95, **não** um atraso a adicionar. Piora repetível mesmo menor, amostra insuficiente, maior taxa de erros, perda de frame crítico, ANR ou crescimento persistente de memória bloqueiam promoção. Off não agenda tarefas nem cria overlays. Ao desligar ou perder prioridade, invalidar geração no próprio evento e remover a apresentação no próximo ciclo da UI. Exigir zero publicação posterior, mesmo se o OCR terminar depois. Não prometer cancelamento físico instantâneo de uma tarefa do sistema.

**Reversão comum.** Antes da primeira mudança, inventariar arquivos rastreados, não rastreados e artefatos da instalação atual. Criar referência revisada da cópia de trabalho e branch `codex/expansao-observacao` somente após aprovação. Não usar HEAD antigo como base de produção nem incluir chaves, logs ou capturas. Um commit por subfase em ordem de dependência, controles independentes desligados de fábrica e preferências em namespace versionado sem apagar as antigas. Desativar primeiro, cancelar sessão, testar M, depois reverter o commit específico com `git revert <hash-do-commit>` na ordem inversa se necessário. Nunca resetar alterações pessoais. Para o aparelho usar a estratégia P. Nenhuma fase depende de alteração destrutiva de dados.

## 4. Fases de implementação propostas

Cada linha de arquivos usa **+** para criar e **~** para alterar. Fora dos arquivos indicados, a fase não autoriza outras mudanças. V, L, G e os critérios M/B/R foram definidos na seção 3. Os controles por etapa devem ser testados desligados e ligados, inclusive após reiniciar o processo. O versionamento da distribuição só ocorre na etapa P.

### Fase 0 — Restabelecer a referência antes de expandir

**0A · Testes e contraste, em dois commits.** Não alterar valores de produção, automações nem regras de área. Primeiro documentar as sete falhas, congelar os nove arquivos mais o seletor de módulos e guardar os resultados de referência anteriores à correção visual.

- ~ `T/{CoreFeaturesTest,DriverPresetsTest,NineNineContinueAndPerKmTest,FlowLogicAuditTest,PacoteABCFixesDec05Test}.kt` conforme D1–D5 e B1. Não remover asserções de decisão. + `T/{DefaultContractsTest,BarrierBoundaryTest}.kt` para pares de controle, incluindo a oferta financeira de 1,34/km com e sem filtro.
- ~ `M/overlay/CardPalette.kt` somente a família vermelha noturna. Risco compartilhado de modificar também zonas que usam tons vermelhos. + `T/NightContrastMatrixTest.kt`, ~ `T/CardPaletteTest.kt` para testar todas as decisões, cores, células, brilho, contraste e estados de trânsito sem parar na primeira falha. Verificar topo e base, acento ≥4,5, primário ≥7, topo noturno <0,045 e opacidade 255 nos elementos exigidos pelo contrato atual.
- Verificação V e inspeção das imagens dia/noite antes e depois. Após o primeiro commit, deve restar só C1 entre as sete. Após o segundo, zero falhas. Se surgirem outras asserções antigas, registrar e reavaliar antes de ampliar escopo. Rollback independente de paleta e contratos, sem migrar perfil salvo.

**0B · Corpus dourado e infraestrutura.** Sem código principal. + `tools/lab/{manifest_v2.schema.json,gates.json,moto.lock.json}`, `tools/{lab_manifest,lab_diff}.py`, `tools/test_lab.py`, `T/lab/{GoldenObservation,GoldenReplayTest}.kt`, `app/src/test/resources/lab/moto_minimo.jsonl`. Guardar no Git só exemplos sintéticos ou anonimizados revisados. Guardar imagens autorizadas, `oracle.jsonl` e identificação de lotes fora do repositório. O lock contém hashes dos arquivos estáveis, das amostras sanitizadas, do modelo, da build e das configurações de teste.

- `manifest_v2` registra sequência e tempo relativo, evento, resolução, rotação, densidade, escala, tema, pacote com grafia original, camadas, limites de janela/cartão, máscara do próprio cartão, linhas e caixas de quatro lados, rótulos esperados, veículo, perfil, rota simulada e versão. Não fornecer conteúdo do oráculo como dica ao leitor. Separar conjunto de treino de validação por sessão. Remover nomes, placas, identificadores, GPS e endereços pessoais. Usar endereços fictícios consistentes e zonas artificiais para testes espaciais.
- Cobrir Uber Moto e 99 Moto separadamente, modo simultâneo, popup, lista negativa, ofertas quase iguais, negociação, múltiplas paradas, carregamento, cancelamento, tela inicial, voz, atraso, troca de janela durante OCR e durante atraso pré-toque, saldo, notificação, galeria, overlay próprio e conflitos de duas corridas. Pelo menos 30 ofertas e 20 negativos por plataforma mais 20 sequências de transição dupla, com revisão manual dos casos de risco. Sem material suficiente, a etapa fica incompleta.
- Matriz 720×1600, 1080×1920, 1080×2340, 1080×2400, 1220×2712 e 1440×3200. Incluir claro, escuro, fonte 0,85/1/1,30, rotação, recorte parcial e tela dividida. Redimensionar uma imagem testa escala, não reproduz quebra de linha de fonte maior. Validar recomposição com layouts realmente renderizados. Na JVM, usar coordenadas puras e adaptador que preencha os quatro campos do `Rect`. Métodos do Android simulados com retornos padrão não servem como oráculo de geometria.
- Verificação V, `python -m unittest discover -s tools -p "test_lab.py"`, `python tools/lab_manifest.py verify --root $Corpus --schema tools/lab/manifest_v2.schema.json`. Provar que preço adulterado, caixa ausente, cartão misturado, frame omitido e mudança de origem fazem o comparador falhar. Rollback por retirada das ferramentas, preservando os originais locais.

**0C · Replay com OCR real.** ~ `D/sim/LiveSimulatorActivity.kt` e `tools/replay_phone_shots.py`. + `D/sim/{LabV2Runner,LabOutput,LabEffectRecorder}.kt` e `T/lab/ReplayGeometryTest.kt`. Não mudar a experiência legada. Separar entrada V2 da rota atual, que presume 99 quando falta `app` em 406 e 1292. Registrar execução com e sem preferência, janelas simuladas, inclusive raiz ausente, e eventuais divergências. Adaptar `SIM_AUDIT_ALL` para lotes determinísticos com OCR real, tempo monotônico, cronologia e exportação JSONL. Sem gravação em produção, voz, rede ou execução de toques. Criar no runner um cenário de instalação limpa e um de migração em contexto isolado de teste.

Verificação V, L e G com `moto` em `baseline`, `beta-off` e `beta-on`, validar assinatura do corpus por `python tools/lab_manifest.py freeze --root $Corpus --baseline "$Lab\moto\baseline" --lock tools/lab/moto.lock.json` **uma única vez**, após revisão manual e antes do primeiro check-freeze. Capturar também a referência anterior de contraste como evidência, sem aceitar mudanças extras. Repetir o lote duas vezes. Exigir M, e erros deliberados detectados pelo comparador. Rollback por desativar `--lab-v2` e reverter 0C. A referência não é regenerada pelo candidato.

### Fase 1 — Observador isolado e iFood

**1A · Dados e leitor offline.** + `B/model/{BetaIdentity,BetaScreenObservation,BetaCardOffer}.kt`, `B/config/{PlatformDescriptor,DescriptorRegistry}.kt`, `A/{schema,ifood}.json`, `B/extract/{BetaCardExtractor,FoodDeliveryExtractor,DeliveryMetrics}.kt`, `B/state/BetaObservationDedup.kt` e `T/beta/{DescriptorRegistryTest,FoodDeliveryTest,DeliveryMetricsTest,ObservationDedupTest}.kt`. ~ `D/sim/LabV2Runner.kt` para selecionar leitor experimental. Só `br.com.ifood.driver.app`. Validar janela, exigir pistas positivas de oferta e eliminar saldo/rotas em curso. Se os campos de duas ofertas não puderem ser atribuídos a cartões distintos, não produzir oferta. Não inventar IDs ou textos antes das amostras reais.

**1B · Captura passiva.** + `B/capture/{BetaWindowResolver,BetaFrameSource,FrameTransform,OverlayExclusion}.kt`, `B/runtime/{BetaObserverCoordinator,BetaSessionGuard,BetaCircuitBreaker}.kt`, `B/ui/BetaObservationOverlay.kt`, `B/config/BetaSettings.kt`, `T/beta/{WindowResolverTest,OverlayExclusionTest,SessionGuardTest,BetaIsolationTest}.kt`. ~ `D/sim/{LabV2Runner,LabEffectRecorder}.kt` para simular corridas de callbacks, eventos e falhas. Captura por função emprestada, sem alterar `ServiceScreenCapture.kt`. Cortar a janela real, transformar exclusões com arredondamento para fora, suprimir caixas que cruzam a máscara e invalidar campo encoberto. Um cartão identificado “BETA · somente leitura”, não focável, sem toque e sem cobrir ações do motorista. Sem persistir texto ou imagens.

**1C · Gancho mínimo e interruptor local.** ~ `M/service/UberAccessibilityService.kt` apenas para ciclo de vida, invalidação de eventos e chamada no ramo ocioso após a decisão estável. ~ `M/ui/V7Ajustes.kt` para aderir e desligar, + `M/ui/BetaSettingsUi.kt` e `app/src/main/res/values/beta_strings.xml`. + `T/beta/{BetaDependencyTest,PreemptionRaceTest}.kt`. Riscos são aumentar o tempo do scanner, publicar resultado antigo, reativar após reinício ou capturar fora de contexto. Não modificar a ordem de avaliação da Uber/99. Não inserir plataforma nova em `CaptureMode` nem na lista da 99. Começar só no sideload. Em Play, impedir inicialização e ocultar UI até revisão própria.

1. Com flag desligada, não criar leitor ou recursos. Com flag ligada, exigir serviço habilitado, licença válida, tela interativa desbloqueada, autorização local, sem pausa, sem corrida ativa ou enfileirada, sem sonda Uber, ações pendentes, janela da Uber/99, tela de configurações ou conflito de sobreposição. Revalidar pacote exato após captura, após OCR e na UI.
2. Ao detectar Uber/99 ou desligamento, incrementar geração sincronamente, retirar o cartão, limpar estado da janela e invalidar trabalho atrasado. Não aguardar o fim do OCR para devolver prioridade. Exigir a mesma geração e ID de janela antes de publicar. Suspender em captura protegida ou foco ambíguo.
3. Três erros consecutivos ou esgotamentos de tempo bloqueiam o piloto naquela sessão, sem religamento automático durante o turno. Uma violação de isolamento bloqueia na primeira ocorrência. Desligamento mestre local e por pacote, com observador direto, sem esperar o polling. Os extratores não importam classes de ações, conta, ADB, voz, ledger ou coordenador estável.

**Verificação 1.** V em cada subfase. L/G para `ifood` em `shadow`, depois `beta-on` e `beta-off`, mais M/B/R. `shadow` registra apenas no laboratório. Casos obrigatórios de valor em centavos, saldo, gorjeta, duas coletas, ETA tardia, sem tempo, pedido novo com mesmo preço, bloqueio, timeout e troca de janela após captura. Injetar 100 cancelamentos e três erros consecutivos. Zero escritas reais e publicações tardias. Offline antes de P1. **Reversão:** desligar iFood e mestre, reverter 1C primeiro, depois 1B e 1A se necessário. O núcleo segue aceitando apenas Uber/99.

### Fase 2 — inDrive e trilha separada de Carro

**2A · Lista e negociação apenas informativas.** + `A/indrive.json`, `B/extract/{CardRegionSegmenter,InDriveExtractor,NegotiableOfferExtractor}.kt`, `T/beta/{ListSegmentationTest,InDriveTest,CardIdentityTest}.kt`. ~ `B/config/DescriptorRegistry.kt`, `B/state/BetaObservationDedup.kt` e `B/ui/BetaObservationOverlay.kt` para aceitar coleções. Não modificar o serviço. Comparar exatamente `sinet.startup.inDriver`. Segmentar por cabeçalho, espaçamento, divisores e limites antes de associar campos. Nunca pegar preço de vizinho. Tratar rolagem, recorte incompleto, propostas simultâneas e valor editável. Mostrar somente o cartão inequivocamente selecionado ou indicar quantidade sem fundir números. Sem enviar contraproposta.

V e L/G `indrive` em `shadow` e `beta-on`, repetir `ifood` e M/B/R. Incluir no mínimo 20 pares adicionais com totais parecidos e ordem invertida. Zero mistura e zero duplicação indevida. Rollback por flag inDrive e reversão 2A independente de Carro.

**2B · Carro em comparação paralela.** + `B/car/{CarShadowReader,CarMetadata,CarLegs,CarNegotiation,CarVisualAnchors,CarPriceEvidence}.kt`, `A/{uber_car,99_car}.json`, `T/car/{CarShadowTest,CarStopsTest,CarPriceTest,CarNegociaTest,CarGeometryTest}.kt`. ~ `D/sim/LabV2Runner.kt` para comparar saída estável e proposta. O leitor experimental recebe dados de teste e produz diferenças. Nenhuma saída alimenta toque, mapa ou ganhos. Escolher Carro não basta para ativar uma interpretação alternativa.

- Comprovação em texto sintético: 3 trechos Uber de 1+2+3 km retornaram 3 km e o segundo endereço. Diferenciar resumo agregado de trechos individuais. Com evidência de três trechos independentes exigir 6 km e último destino. Preservar parada intermediária. Quantidade desconhecida não vira uma parada por conveniência. A 99 pode agregar trechos mesmo sem popular `stopsCount`.
- `R$ 150` a 3 km virou R$ 1,50 nos dois leitores. `R$ 150,00` foi preservado. Testar centavos omitidos de verdade, valor alto legítimo e divergência com R$/km. Sem evidência suficiente, preço incerto em vez de correção cega.
- `Pop Negocia` com “Aceitar” não sinalizou negociação, com “Aceitar por” sinalizou. Cobrir botão ausente, títulos e editor apenas como observação. Separar UberX, Uber X, Black, Comfort, mensagens e preferências de endereços reais. Testar nomes de rua com palavras semelhantes.
- Tema escuro, títulos vazando, etapas de incremento e `count >= 45` são riscos de layout, não falhas universais comprovadas. Comparar âncoras por texto, nós e contraste local, densidade relativa à região amostrada em vez de contagem fixa. Não promover coordenadas em tema ou resolução sem amostra.

**2C · Combustível por veículo, mudança independente e opcional.** + `M/storage/VehicleFuelStore.kt`, `T/car/VehicleFuelMigrationTest.kt`. ~ `M/ui/{MainPresetsUi,V7Sheets,MainActivity}.kt` e `M/storage/ConfigRepository.kt`. Arquivos compartilhados com risco de mudar Moto na troca ou no desfazer. Inicializar lendo tipo/preço legados sem sobrescrevê-los, reaproveitar km por unidade já separado. Persistir somente ao editar explicitamente. Testar Moto → Carro → Moto, desfazer, upgrade e reinstalação limpa em ambiente de teste. Não alterar trânsito, perfil automático ou cálculo atual.

**Verificação 2B/C.** V, L/G `carro-uber` e `carro-99` em `shadow` e `baseline`, mais M e R. Exigir nenhum novo erro no corpus estável, todos os casos de controle de preço, destinos e negociação corretos ou explicitamente incertos nos ambíguos. Requerer telas reais antes de propor ativação. Nenhuma promoção de Carro para ação neste plano. Rollback por remover observador do laboratório e desligar a preferência de combustível segregada, voltando aos valores legados sem excluir os novos.

### Fase 3 — Experiência do motorista sem modificar a leitura

Trilha opcional e independente de Carro, só após M. Nunca conectar os extras a eventos BETA ou de comparação. Publicar uma visão imutável de uma oferta **estável** já avaliada. Todos os extras desligados inicialmente. O cartão, os tempos e as preferências antigos permanecem como padrão.

**3A · Métricas e acessibilidade visual.** + `M/overlay/{ExtraMetrics,AccessibleSignals,CardPreferences}.kt`, `M/ui/OfferExtrasUi.kt`, `T/overlay/{ExtraMetricsTest,AccessibleSignalsTest}.kt`. ~ `M/overlay/{RideCardModel,RideCardBuilder,OverlayManager,CardLayoutMetrics}.kt`, `M/ui/V7Ajustes.kt` e `app/src/main/res/values/beta_strings.xml`. O modelo e a montagem têm risco de mudar apresentação e identidade do cartão. Preferências de apresentação devem ficar fora da assinatura da oferta e da decisão. Preservar quatro posições padrão. Só habilitar reordenação expressa. Testar que altura, área de exclusão e legibilidade não prejudicam o próximo OCR.

- Oferecer R$/min com duração válida e origem do tempo indicada. Mostrar margem estimada = 100 × (valor − combustível − custo adicional) / valor, só com valor positivo e custos conhecidos. Custo/km adicional não inclui combustível, padrão zero, informação visual sem alterar filtro, rota, ledger ou dupla contagem. Se faltar dado, exibir indisponível.
- Paletas normal, protanopia, deuteranopia e tritanopia implementadas de forma própria, com ícones e texto. Uma reprovação efetiva continua identificável. Validar contraste em todos os estados, sem copiar a regra da borda da demonstração.

**3B · Sons e locução por classificação.** + `M/voice/{OfferAnnouncementPolicy,OfferSpeaker,OfferTone}.kt` e `T/voice/{OfferAnnouncementPolicyTest,OfferAudioConflictTest}.kt`. ~ `M/ui/OfferExtrasUi.kt` e `M/service/UberAccessibilityService.kt` apenas no ponto de apresentação estável e no encerramento. Risco de duplicidade ou realimentação pelo microfone. Usar TTS do sistema com voz local disponível, velocidade configurável, categorias, modo silencioso e áudio sem exigir Vosk ou microfone para apenas falar. Respeitar pausa, foco, chamada, indisponibilidade e plano comercial aprovado. Uma emissão por oferta válida. Se Vosk estiver ativo, decidir um só emissor e nunca tocar som durante a escuta. Priorizar avisos existentes. Sem mudar `OfflineVoiceListener` ou `RouteAlertPlayer`. Falha de voz não bloqueia a decisão.

**3C · Prints por classificação e texto ao passageiro.** + `M/overlay/{OfferPrintPolicy,PassengerClipboard}.kt`, `T/overlay/{OfferPrintPolicyTest,PassengerClipboardTest}.kt`. ~ `M/ui/OfferExtrasUi.kt`, `M/overlay/OverlayManager.kt` e `M/service/UberAccessibilityService.kt`. Riscos de guardar conteúdo indevido e substituir o clipboard. Filtrar antes de persistir o print nos caminhos normal e de trânsito, sem mudar a captura OCR. Manter a chave mestre atual, respeitar retenção e diferenças de Play/sideload. Definir uma classificação final por oferta, não gravar duplicado durante reavaliação. Com recurso desativado, saída idêntica à atual. Mensagem somente por comando explícito de copiar no próprio app, sem envio ou interação com app de terceiros. Marcar texto sensível quando suportado. Não substituir clipboard silenciosamente.

**Verificação 3.** V e L/G `ux` em `baseline` e `beta-on` com extras individualmente habilitados no cenário de teste estável. Repetir M/R e controles de BETA com extras ligados. Zero mudança em decisão, assinatura, alvos, falas antigas com extras off, ledger e prints não elegíveis. Testar sem microfone, modelo ausente, Bluetooth, rotação, fonte grande, contraste, exibição da margem e histórico na troca de classificação. Rollback por chave de cada extra e commits 3C, 3B e 3A independentes. Uma cópia ou print já realizado não se desfaz por rollback. Por isso, usar apenas dados fictícios na validação.

### Fase 4 — Experimentos independentes e Keeta

**4A–4D · Somente na BETA.** + `B/capture/BetaFrameGate.kt`, `D/sim/ExperimentRunner.kt`, `tools/lab_ab.py` e `T/beta/FrameGateTest.kt`. ~ `B/runtime/BetaObserverCoordinator.kt`, `B/config/{PlatformDescriptor,DescriptorRegistry}.kt`, `A/schema.json`, `D/sim/LabV2Runner.kt`. Nenhuma otimização habilitada globalmente. Mesma referência da Fase 1, uma variável por comparação. Captura do sistema, processamento de imagem e segunda tentativa são etapas diferentes.

| Marco e arquivos novos | Experimento | Controle de falha e critério adicional |
|---|---|---|
| 4A · `B/capture/AdaptiveFontScaler.kt`, `T/beta/AdaptiveFontScalerTest.kt` | Após medir caixas confiáveis, comparar largura nativa com alvo 32 px de altura mediana de linha. Inicialmente zona neutra 28–36, média móvel 70% anterior e 30% nova, largura 720–2560, no máximo 2× e teto de ampliação 5,2 MP. | Estado por janela/perfil. Invalidar na rotação e troca de escala. Não alterar fonte do sistema. Exigir melhora de acerto em letras extremas sem perda no grupo normal. |
| 4B · `B/capture/SecondPassPolicy.kt`, `T/beta/SecondPassPolicyTest.kt` | OCR novamente a 0,9× na mesma imagem se faltarem campos críticos e houver evidência parcial. Reaplicar exclusões transformadas. Uma tentativa, com orçamento total experimental de 1.500 ms. | Não esperar deliberadamente o limite. Mesmo cartão e campos comuns coerentes ou declarar conflito. Nunca usar um preço da primeira oferta com destino da segunda. Exigir recuperação real de casos sem novos falsos positivos. |
| 4C · `B/capture/FrameSimilarity.kt`, `T/beta/FrameSimilarityTest.kt` | Comparar soma de diferenças absolutas em luminância 64×64 com e sem os 7,5% superiores. Limiar local por perfil, zero desativa. Manter última amostra aceita. | Nunca eliminar o topo indiscriminadamente do OCR. Forçar leitura após troca de janela, sumiço, mudança de região crítica, preço ou incerteza. Máximo experimental de um ciclo descartado antes de nova leitura. Exigir redução ≥15% das chamadas OCR em ociosidade e zero perda de alterações só de centavos. |
| 4D · `B/capture/ProfileViewIdGate.kt`, `T/beta/ProfileViewIdGateTest.kt` | Ativar somente IDs vistos em telas reais de cada versão e perfil. Limitar percurso da árvore por tempo/nós. | Ausência de raiz ou ID não comprovado exige alternativa visual para aquele perfil. Um perfil sem IDs não invalida os demais. Exigir menor carga em negativos e nenhuma queda de cobertura. |

**4E · Keeta.** + `A/keeta.json`, `B/extract/KeetaExtractor.kt`, `T/beta/KeetaTest.kt`. ~ `B/config/DescriptorRegistry.kt`. Não habilitar até confirmar instalado, versão, janela e exemplos. `com.sankuai.sailor.courier` é candidato. Não presumir caligrafia, idioma, coleta, preço ou ETA do iFood. Validar ofertas iguais com rotas distintas e pedido sem tempo. Piloto inicia com 4A–4D desligadas.

**Verificação 4.** V, L/G `ifood` e `indrive` em `beta-on`, `ab-scale`, `ab-retry`, `ab-sad` e `ab-ids`, depois `keeta` em `shadow` e `beta-on`. Rodar A para cada piloto elegível. B e R por grupo, sem piora de p95 ou acurácia. Resultado inconclusivo mantém a opção desligada. Só combinar vencedoras após novo ensaio conjunto.

```powershell
# A — após produzir os cinco lotes para o mesmo conjunto
$Suite = 'ifood'
python tools/lab_ab.py --root "$Lab\$Suite" --control beta-on --variants ab-scale ab-retry ab-sad ab-ids --policy tools/lab/gates.json
```

Rollback por chave independente da técnica ou pacote. Limpar em memória a escala, imagens e assinaturas desse perfil. Reverter apenas o commit da opção. Nunca reaproveitar o limiar na Moto por efeito colateral.

### Fase 5 — Mesmo pacote e expansão regional

**5A · 99 Opções, 99 Food e Uber Delivery/Direct, um por vez.** + `A/{99_options,99_food,uber_delivery}.json`, `B/extract/{RadarListExtractor,NineNineFoodExtractor,UberDeliveryExtractor}.kt`, `B/runtime/SharedPackageGuard.kt`, `T/beta/{SharedPackageGuardTest,StableCollisionTest}.kt`. ~ `B/config/DescriptorRegistry.kt` e `D/sim/LabV2Runner.kt`. **Apenas replay enquanto a preempção absoluta for obrigatória.** O contrato “BETA suspensa com qualquer Uber/99” impede exibir ao vivo a BETA na mesma janela. Não criar exceção silenciosa.

1. Executar o leitor estável primeiro e preservar sua saída. Recusar o candidato se houver oferta estável, ação pendente, editor, confirmação, avaliação, ciclo ativo, sonda, incerteza ou marcadores concorrentes.
2. Um resultado nulo não autoriza classificação. Exigir evidências positivas exclusivas e delimitação completa por cartão. Separar “14 corridas nas opções” de lista aberta, pedido de comida de entrega comum e Delivery de Flash. Não selecionar um item pelo saldo.
3. Verificar também o sentido inverso. Se o leitor estável atribuir uma entrega ao fluxo de passageiro, registrar colisão no laboratório e bloquear a promoção. Um observador posterior não impede que o fluxo antigo já tenha decidido.
4. Só após **nova aprovação explícita** de uma exceção restrita, propor 5A-live. Únicos arquivos adicionais previstos nessa exceção são ~ `M/service/UberAccessibilityService.kt` e `B/runtime/SharedPackageGuard.kt`, + `T/beta/SharedPackageLiveTest.kt`. Usar uma cópia imutável da leitura já concluída sem segunda captura ou acesso ao caminho de ações. Nenhuma exceção para ofertas estáveis, sonda, atividade real ou dúvida. Se não for possível provar separação, manter laboratório apenas.

**5B · Regionais.** + `A/{urbano_norte,machine,fabrica704,lady_driver}.json`, `B/config/RegionalBindings.kt`, `B/extract/{MachineExtractor,Fabrica704Extractor,LadyDriverExtractor}.kt`, `T/beta/RegionalBindingsTest.kt`. ~ `B/config/DescriptorRegistry.kt` e `M/ui/BetaSettingsUi.kt` para adesão individual. Iniciar Urbano Norte só se confirmado. Machine e Fábrica 704 podem ter variantes regionais. Cada pacote precisa de amostras e aprovação próprias. Se Urbano Norte divergir de Machine, parar e replanejar a família antes de ativar. Não procurar nem cadastrar apps por prefixo genérico. Lady Driver permanece independente.

**Verificação 5.** V e L/G em `shadow` com `99_options`, `99_food`, `uber_delivery` e cada identificador regional acima, mais M/B/R. Para regionais aprovados repetir `beta-on`. Critério adicional de zero colisões em ambos os sentidos, incluindo transições rápidas entre passageiro, entrega, popup e lista. Reverter um descritor e sua ativação por vez. Remover 5A-live primeiro, caso tenha sido autorizado. Nenhuma alteração de motor estável.

## 5. P — Build, instalação futura, campo e retorno

**Somente depois da revisão do Gemini, aprovação do proprietário e critérios da etapa atendidos.** Não foi executada instalação nesta revisão. Os comandos são um roteiro para quem fará a entrega, com verificação humana entre blocos. Não executar todo o capítulo como um script.

### P0 · Preparação da versão

Arquivos de distribuição a alterar futuramente: ~ `app/build.gradle.kts` apenas para versionamento aprovado e monotônico, sem mudar applicationId, ABI, SDK, empacotamento ou chave. Risco de instalar sobre dados de outra variante. + `tools/lab_android_artifact.py` para verificar manifesto, ABIs, segmentos ELF de todas as bibliotecas e registrar hashes localmente, sem imprimir credenciais. ~ `M/ui/Disclosures.kt` e `M/ui/HelpCatalog.kt` quando mudar a finalidade de leitura ou os extras disponíveis. Atualizar separadamente os textos e declarações da loja antes de liberar Play. Não habilitar por padrão em nenhuma variante.

**Divergência importante.** Kotlin e JSON local eliminam a necessidade de incluir uma nova VM de scripts, mas não comprovam conformidade. Encontrei `libconscrypt_jni.so`, `libjnidispatch.so`, `libspake2.so` e `libvosk.so` no APK Play 3.55 local. Verificar as dependências nativas do artefato final, não só o fonte. Seguir o [guia Android de páginas de 16 KB](https://developer.android.com/guide/practices/page-sizes) para conferir segmentos LOAD, empacotamento, APKs gerados do AAB e execução real em dispositivo ou AVD de 16 KB. Para o uso de acessibilidade, rever finalidade, consentimento destacado, declaração e tratamento de dados de cada variante conforme a [política oficial da Google Play](https://support.google.com/googleplay/android-developer/answer/10964491). Não prometer aprovação automática.

Após V/L/G, controle de efeitos e revisão dos artefatos, usar em PowerShell desde a raiz com as variáveis de V. Não registrar senhas ou chaves. Se a assinatura de release não estiver disponível, parar antes da instalação.

```powershell
.\gradlew.bat --offline --console=plain :app:lintSideloadDebug :app:lintPlayDebug :app:assembleSideloadRelease :app:assemblePlayRelease :app:bundlePlayRelease
$Apk = (Resolve-Path 'app\build\outputs\apk\sideload\release\app-sideload-release.apk').Path
$PlayApk = (Resolve-Path 'app\build\outputs\apk\play\release\app-play-release.apk').Path
$Aab = (Resolve-Path 'app\build\outputs\bundle\playRelease\app-play-release.aab').Path
Get-FileHash -Algorithm SHA256 -LiteralPath $Apk,$PlayApk,$Aab
foreach ($File in @($Apk,$PlayApk)) {
    & "$Bt\apksigner.bat" verify --verbose --print-certs $File
    if ($LASTEXITCODE -ne 0) { throw 'Assinatura inválida' }
    & "$Bt\zipalign.exe" -v -c -P 16 4 $File
    if ($LASTEXITCODE -ne 0) { throw 'Falha de alinhamento ZIP' }
    & "$Bt\aapt.exe" dump badging $File | Select-String '^package:|^sdkVersion:|^targetSdkVersion:|^native-code:'
}
python tools/lab_android_artifact.py --apk $Apk --play-apk $PlayApk --bundle $Aab --min-load-align 16384 --require-release --check-no-debug-simulator
```

O verificador deve falhar com qualquer ABI ausente em relação ao contrato da variante, segmento LOAD desalinhado, atividade de debug em release, versão incorreta ou manifesto inesperado. Validar também os splits efetivamente entregues por trilha interna da Play, com a mesma verificação em cada APK gerado e teste em ambiente onde `adb shell getconf PAGE_SIZE` retorne `16384`. Resultado 4096 no G86 não prova compatibilidade com 16 KB. Nenhuma publicação está autorizada neste plano.

### P1 · Pré-voo e instalação controlada no Moto G86 5G

1. Motorista estacionado e fora de atendimento. Conferir integridade do APK conhecido, versão, canal, pacote, instalador e assinatura. Registrar somente contagens e ajustes essenciais com o proprietário, sem expor endereço, login ou localização. Confirmar recuperação das preferências, zonas e histórico pelo mecanismo suportado. Com `allowBackup=false` não presumir cópia ADB. Sem restauração confiável e versão de retorno, usar aparelho de teste ou não instalar.
2. Obter o serial atual de `adb devices -l`, nunca usar IP antigo ou selecionar o primeiro da lista. Se o ADB não estiver autorizado, interromper. Selecionar explicitamente o G86. Conferir modelo, versão e dimensões contra a referência anterior.
3. Antes de cada marco preparar duas builds assinadas do mesmo canal. Candidata com versão maior que a instalada e versão de retorno com código **maior que o candidato**, contendo o último comportamento aprovado e sem migração destrutiva. Testar reversão e preservação de dados primeiro em ambiente descartável.

```powershell
& $Adb devices -l
$G86 = Read-Host 'Serial autorizado do Moto G86 exibido acima'
if ([string]::IsNullOrWhiteSpace($G86) -or $G86.StartsWith('emulator-')) { throw 'Selecionar o telefone correto' }
$Pkg = 'com.ligeirinho.filtrocorridas'
& $Adb -s $G86 get-state
& $Adb -s $G86 shell getprop ro.product.model
& $Adb -s $G86 shell getprop ro.build.version.sdk
& $Adb -s $G86 shell getconf PAGE_SIZE
& $Adb -s $G86 shell wm size
& $Adb -s $G86 shell wm density
& $Adb -s $G86 shell settings get system font_scale
& $Adb -s $G86 shell dumpsys package $Pkg | Select-String 'versionName=|versionCode=|installerPackageName='
$Base = & $Adb -s $G86 shell pm path $Pkg | Where-Object { $_ -match '/base\.apk$' } | Select-Object -First 1
if (-not $Base) { throw 'Base instalada não identificada. Revisar o canal antes de continuar' }
$Installed = Join-Path $env:TEMP ("ligeirinho-base-" + [guid]::NewGuid().ToString() + ".apk")
& $Adb -s $G86 pull ($Base.Trim() -replace '^package:','') $Installed
if ($LASTEXITCODE -ne 0) { throw 'Não foi possível conferir a base' }
& "$Bt\apksigner.bat" verify --print-certs $Installed
& "$Bt\apksigner.bat" verify --print-certs $Apk
```

4. Comparar os certificados SHA-256, applicationId e versões **antes de instalar**. O APK extraído serve para identificação e não recupera o banco de dados nem todos os splits. Se o instalador for Play, usar o mesmo canal via trilha de testes autorizada e assinatura da loja. Não misturar com sideload. Se o canal for incerto, houver divergência ou faltar consentimento, abortar. Não desinstalar, não limpar dados, não forçar downgrade, não desabilitar proteções e não conceder permissões por script.
5. **Somente para sideload já confirmado e autorizado**, instalar por atualização. Sem `-g`, sem `-d` e sem alterar serviços do Android. No Play, substituir esta instalação pela atualização aprovada da trilha e executar só a conferência de versão.

```powershell
& $Adb -s $G86 install -r $Apk
if ($LASTEXITCODE -ne 0) { throw 'Interromper atualização. Não desinstalar' }
& $Adb -s $G86 shell dumpsys package $Pkg | Select-String 'versionName=|versionCode='
```

6. Abrir pelo ícone e verificar conta, permissões já existentes, Moto, proposta, zonas, combustível, voz, ganhos e configurações. Confirmar BETA desligada. O piloto exige uma ação afirmativa do proprietário. Se a versão anterior era 3.53, comparar primeiro a 3.55 estável aprovada à versão em uso, sem misturar a mudança de versão com o efeito da BETA.

### P2 · O que testar em cada marco

No laboratório, o simulador verifica OCR, regras, geometria, decisões e ações **apenas registradas**. O aparelho confirma eventos reais, ordem das janelas, disponibilidade de IDs, sobreposição, comportamento de OEM, restrição de captura, modelo, consumo e latência. Não usar o telefone dirigindo. Não aceitar, rejeitar, enviar mensagens ou abrir negociação para produzir evidência. Caso a configuração estável possa agir, validar primeiro em replay ou ambiente sem consequências. Nunca provocar corridas reais para teste.

| Etapa | Roteiro com o proprietário, em ordem | Aprovação ou aborto |
|---|---|---|
| 0 | 1. Abrir limpo no emulador. 2. Repetir upgrade com preferências fictícias. 3. Executar lotes com fonte grande, escuro e conflito. 4. No G86 verificar paleta e preservação do perfil em repouso. | V, M e contraste aprovados. Abortar se valores ou zonas mudarem. |
| 1 | 1. Confirmar chave off. 2. Habilitar só iFood. 3. Verificar saldo e histórico negativos. 4. Observar oferta autorizada e comparar valor, km, ETA e destino com o visível. 5. Alternar para Uber/99 durante leitura. 6. Desligar e reabrir. | Nenhum fantasma, toque, voz, registro ou atraso da Moto. Qualquer efeito da BETA implica desligamento imediato. |
| 2A | 1. Habilitar inDrive. 2. Observar lista com dois preços. 3. Rolar, reordenar e observar proposta atualizada sem responder. 4. Alternar para Uber. | Zero mistura e zero ação. Sem acesso à lista real, manter pendente. |
| 2B/C | 1. Reproduzir UberX/Comfort/Black e 99Pop/Negocia em laboratório. 2. Conferir preço inteiro e destino final. 3. Validar consumo e desfazer em ambiente de teste. 4. Comparar com imagens reais de Carro autorizadas. | Sem acionar leitor alternativo na conta Moto. Não liberar Carro sem validação própria. |
| 3 | 1. Ativar uma opção por vez. 2. Conferir leitura do cartão e contraste. 3. Testar som e fala local sem microfone. 4. Ligar escuta e verificar ausência de duplicação. 5. Testar impressão seletiva e cópia apenas com exemplo fictício. | Extras off restauram padrão. Zero saída em cartões BETA. Abortar diante de áudio indevido, dados expostos ou mudança de decisão. |
| 4 | 1. Repetir A/B no mesmo aparelho, mesma temperatura e estado de bateria. 2. Alterar apenas centavos no material de teste. 3. Conferir latência em troca rápida. 4. Validar pacote e telas Keeta, sem presumir tempo. | Reverter opção sem benefício demonstrado ou com perda. Keeta fica off sem evidência. |
| 5 | 1. Reproduzir listas, avisos, Food, Flash e Direct no laboratório. 2. Registrar falsos positivos do leitor antigo em ofertas novas. 3. Regionais só no pacote comprovado. 4. Mesmo pacote no aparelho apenas se 5A-live for aprovado. | Qualquer colisão, perda ou dúvida suspende aquele perfil. |

Para declarar piloto **validado em campo**, repetir B com pelo menos 30 ofertas reais distintas e 20 negativos autorizados por família em mais de uma sessão, além de R em transições controladas. Guardar só contagens, erros de campo anonimizados, versão e latências. Um teste sem oferta não aprova o leitor. Sem conta ou amostra, manter “laboratório” ou “em observação”. Dados pessoais, rotas e imagens não seguem para o Gemini.

**Parada e retorno em qualquer marco.** Desligar a chave de sessão ou o extra, confirmar desaparecimento do cartão experimental e ausência de tarefas pendentes. Se o núcleo não recuperar o comportamento conhecido, suspender o uso da candidata. Reverter na branch, reconstruir e repetir V/M. Aplicar a versão de retorno já validada **pelo mesmo canal** e conferir contagens, ajustes e versão. Não confundir voltar o código com desfazer efeitos externos. Sem garantia de restauração, não iniciar a atualização.

## 6. Fechamento para o Gemini e decisões do proprietário

### Divergências e qualificações

1. Aceito a correção da falha financeira em `CoreFeaturesTest:1194`. Os cinco testes de padrões não justificam cinco mudanças no app. Duas falhas são testes que herdaram opções sem relação com seu objetivo.
2. O resumo de voz atual inclui trial. Print existe em ambos os canais, mas não está ligado por padrão. Uma opção listada não demonstra cobertura de todos os layouts.
3. Não há base para garantir zero falha em tema escuro, quebra total nesse tema, desaparecimento nunca reconhecido no GigU nem melhor precisão ou bateria por arquitetura. A tela de demonstração também não equivale a uma oferta em produção.
4. Não aprovo colocar novos apps em `CaptureMode` ou reutilizar pausa, ledger e toques. Não limito o gancho a um número arbitrário de linhas. Preempção no evento, proteção contra callback atrasado, cancelamento e descarte de imagens têm de ser verificáveis.
5. A regra estrita de suspender BETA em Uber/99 impede 5A ao vivo sem nova decisão. Um overlay posterior não corrige uma ação estável anterior. A otimização de imagem e o áudio também podem afetar a Moto indiretamente.
6. O plano não depende de Lua, regras baixadas, cópia de código, bypass de permissões ou de serviços do concorrente. Nenhuma promessa de aprovação na Play ou de alinhamento nativo sem testes do pacote final.

### O que precisa do seu OK

| Decisão | Minha recomendação |
|---|---|
| Padrões D1, D2 e D3 | Manter produção atual e atualizar expectativas de teste. Se quiser voltar a 1,10/km ou alterar o perfil de fábrica, tratar isso como produto separado. |
| Testes D4 e D5 | Isolar geografia de preço e truncamento bruto de líquido. Adicionar os pares de controle. |
| Barreira e contraste | Manter proteção de 45 m, ajustar B1 e corrigir apenas a paleta vermelha noturna com comparação visual. |
| Escopo inicial e dados | Começar por 0A–0C. Depois iFood e inDrive apenas observacionais, sem envio de capturas. Confirmar quais amostras locais podem compor o corpus e o canal do aparelho. |
| Carro | Aprovar ou não o armazenamento separado de tipo/preço. Manter a leitura alternativa no laboratório até revisão específica e preservar a rota carro. |
| UX da primeira entrega | Recomendo somente métricas opcionais e paletas após o piloto estável. Decidir se TTS sem Vosk será Pro/trial, quais categorias poderão falar, custo adicional, retenção de prints e texto manual no clipboard. Nenhuma dessas saídas na BETA. |
| Limites e promoção | Aprovar amostras mínimas e tolerância de medição. Mesmo pacote ao vivo, Play, instalação no G86 e qualquer automação de novas plataformas exigem decisões posteriores distintas. |

**Pedido ao Gemini.** Revisar primeiro D4/D5, a precedência de `processParsedScreen` e o caso de captura em andamento quando chega uma Uber. Em seguida, procurar caminhos que contem iFood como 99, publiquem um cartão antigo ou mudem a decisão após ajustes visuais. Para cada divergência, devolver arquivo, método, entrada mínima, resultado esperado e alteração sugerida no plano. Não implementar ou instalar durante essa revisão.
