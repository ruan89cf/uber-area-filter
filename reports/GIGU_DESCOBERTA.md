# GigU 1.3.5 e Ligeirinho | Análise de descoberta

**Atualização** — veja a [inspeção do GigU 1.3.15 no celular](gigu_1315/INSPECAO.md). A tela brasileira exibiu 10 das 13 opções compiladas e o serviço de acessibilidade estava ativo.

**Decisão para o Ligeirinho** — preservar integralmente a leitura, os tempos, os filtros e as ações de Uber Moto e 99. A primeira experiência recomendada é um leitor independente de iFood, desligado por padrão, que apenas mostra a interpretação da oferta. Se a prioridade for transporte de passageiros, o primeiro candidato é inDrive.

O diferencial mais útil do GigU é separar **qual janela observar**, **qual modalidade está aparecendo** e **como extrair os campos daquela modalidade**. Os dois projetos já têm recursos de acessibilidade e OCR. Não há medição que demonstre superioridade de velocidade ou precisão do GigU.

## 1. Cobertura encontrada

O enum `AppTypeEnum` tem 13 perfis BR. A tabela combina os nomes e identificadores presentes no DEX com o agrupamento observado no leitor de janelas. São pistas para selecionar amostras. A disponibilidade para uma conta, a cidade, a versão da tela e a qualidade da leitura ainda dependem de validação.

| Perfil BR | Nome | Chave no GigU | Implicação para o Ligeirinho |
|---|---|---|---|
| BR_Uber | Uber | `com.ubercab.driver` | Preservar leitor atual |
| BR_UberMoto | Uber Moto | `com.ubermoto.driver` | Agrupado na janela Uber. Preservar |
| BR_UberEats | Uber Delivery | `com.ubereats.driver` | Agrupado na janela Uber. Adiar |
| BR_99 | 99 | `com.app99.driver` | Preservar leitor atual |
| BR_99Options | 99 Opções | `com.app99.radar.driver` | Agrupado na janela 99. Adiar |
| BR_99Food | 99 Food | `com.app99.food.driver` | Agrupado na janela 99. Adiar |
| BR_IFood | iFood | `br.com.ifood.driver.app` | Primeiro piloto de entrega |
| BR_InDriver | inDrive | `sinet.startup.indriver` | Primeiro piloto de passageiros |
| BR_Keeta | Keeta | `com.sankuai.sailor.courier` | Segundo caso de entrega |
| BR_LadyDriver | Lady Driver | `br.com.ladydriver.driver` | Validar com telas locais |
| BR_UrbanoNorte | Urbano Norte | `br.com.urbanonorte.taxi.drivermachine` | Validar com telas locais |
| BR_Machine | Machine | `machine.global.drivers` | Conferir pacote da variante instalada |
| BR_Fabrica704 | Fábrica 704 | `br.com.fabrica704.fabrica704.driver` | Conferir pacote da variante instalada |

**Por que a distinção importa** — ao identificar a janela de `com.ubercab.driver`, o código também procura as configurações de Moto e Delivery. Para `com.app99.driver`, procura Food e Opções. Portanto, cadastrar cada chave da tabela como aplicativo Android instalado seria um erro. Para apps independentes, confirmar o pacote da janela real antes de habilitar qualquer leitor.

O enum também possui entradas de outros mercados, incluindo DiDi no México, Bolt e Bolt Courier em Portugal, Lyft, DoorDash, Grubhub, Spark e Instacart nos EUA. Isso não comprova suporte brasileiro a essas plataformas.

## 2. Como o GigU lê a tela

Fluxo reconstruído a partir das chamadas DEX. Os nomes curtos são os desta compilação ofuscada.

| Etapa | Evidência local | Interpretação |
|---|---|---|
| Detectar janela | `CdgServices.onAccessibilityEvent`, `CdgServices.o`, `hn0.a` | Mantém relação entre ID de janela e pacote, remove janelas encerradas e agenda varreduras periódicas. O tempo de notificação do XML, 1.000 ms, não determina sozinho a frequência do OCR. |
| Escolher alvos | `hn0.a`, `AppsSnapshot`, `CdgAppTarget` | Consulta janelas, raiz e limites. Forma alvos com pacote, retângulo e posição. Agrupa modalidades candidatas por janela. |
| Verificar gatilhos | `hn0.a` em 0x02fe–0x033b, `cp0.A` | Quando há IDs configurados para todos os candidatos desse caminho, percorre os filhos e compara o ID de recurso da interface. Se algum candidato tem lista vazia, esse teste deixa de ser obrigatório. A árvore ajuda a decidir quando olhar. |
| Obter a imagem | `c4.r`, `ao0.onSuccess`, `hn0.a`, `res/xml-v30/accessibility_service_config.xml` | O APK exige API 32 ou superior. Nessa faixa vale o XML v30, que declara leitura de janelas e `canTakeScreenshot=true`, sem declarar `canPerformGestures`. A rotina de API 30+ chama a captura por acessibilidade. Existe também código de MediaProjection com ImageReader para versões antigas. O funcionamento no aparelho depende da ativação do serviço. |
| Evitar trabalho repetido | `CdgServices.u`, `xn0`, `cp0.g` | Intersecta a área do alvo com a imagem, compara amostras atuais e anteriores pela soma de diferenças absolutas, consulta limiar configurável e pode pular quadros similares. Há recorte e ajuste de escala. |
| Reconhecer e ordenar | `CdgServices.z`, `cn0.onSuccess`, modelos OCR e biblioteca ML Kit | Processa linhas com posição, verifica interseções, limpa caracteres e trata marcadores monetários. Há caminho para outra passagem com imagem redimensionada. A presença de ML Kit local é consistente com o fluxo. |
| Interpretar a oferta | `CdgServices.b`, `LuaAppModule`, `ReadAppResult` | Considera palavras de carregamento, expressões regulares e variáveis. O módulo Lua oferece funções para limpar linhas, verificar sucesso, calcular e extrair endereços. O resultado guarda textos, variáveis e seus hashes. |
| Exibir e registrar | `CdgResult`, `CdgMinimumFareRule`, `CdgTripNotice` | Valor, tempo, distância, R$/km, R$/h, R$/min, nota, lucro, percentual, lucro/hora, cores por métrica, avisos e voz. A regra de valor mínimo altera a avaliação. Nenhuma dessas classes comprova um toque de recusa. |

**Configuração por versão.** O contrato entre Flutter e Android inclui pacote, país, variante, versão, IDs de gatilho, palavras de carregamento, variáveis por regex, limiar visual e script. O binário Flutter contém `setCdgAppsConfig`, `cdgAppsConfigChanges` e `CdgAppFlavorVersionVarRegexDto`. Isso indica que o leitor pode receber configurações diferentes. Não foi possível estabelecer de onde vem cada regra, sua frequência de atualização ou quais scripts estão ativos. Não encontrei um conjunto de arquivos Lua avulsos com os layouts prontos.

**Diagnóstico.** Há estruturas para dados de gatilho (tipo de componente, ID, texto) e de limpeza (linhas, variáveis, geometria e versão), além de indicadores condicionais de coleta. A existência das estruturas não prova envio de dados em uma sessão específica. No piloto, manter os exemplos localmente e remover dados pessoais antes de usá-los em testes.

**Prévia e teste de leitura.** O binário Flutter separa a prévia do cartão (`cdgCardPreview`) da execução de testes (`CdgTestRoute`, `cdgRunTest`, “Testar Scripts”). Há também um indicador `isCdgTester`. A exibição de um cartão de demonstração não comprova que o OCR leu uma oferta. É preciso verificar quais dessas opções a conta oferece normalmente.

## 3. Comparação com o código atual

Os caminhos abaixo são relativos a `app/src/main/java/com/ligeirinho/filtrocorridas/` na cópia de trabalho analisada.

| Tema | Ligeirinho hoje | Consequência para a expansão |
|---|---|---|
| Captura | `service/ServiceScreenCapture.kt:83,137` e `service/UberAccessibilityService.kt:1004–1046` capturam a tela e passam o bitmap inteiro ao ML Kit no fluxo principal. | Para o novo leitor, testar OCR só na janela. Guardar escala e origem para que as coordenadas retornem ao espaço da tela. |
| Acessibilidade | `service/UberAccessibilityService.kt:590,1259` resolve janelas e refina alvos de toque da Uber com nós nativos. | O novo leitor pode usar IDs antes do OCR se forem estáveis. Manter alternativa visual quando os nós faltarem. |
| Roteamento | `driver/DriverCaptureModules.kt` tem quatro modos, e `driver/AppCaptureRouter.kt` escolhe entre dois módulos. O modo de app único tem regras próprias. | Preservar o roteador. Evitar acrescentar combinações para cada novo par de plataformas. |
| Origem | `service/UberAccessibilityService.kt:245–246,727,740,996–1001,1032` usa listas, comparações parciais e caminhos que assumem 99 quando não reconhecem Uber. `engine/ParsedRideOffer.kt` tem 99 como padrão. | Adicionar iFood à lista da 99 poderia contaminar a origem, a presença online e o histórico. O novo modelo deve exigir identidade explícita. |
| Ações | `service/ServiceTaps.kt:73–107` tem verificações próprias para Uber e 99 e uma condição genérica para outras origens. | A condição genérica não confirma que a janela é da nova plataforma. Não encaminhar o piloto à rotina de toques, inclusive por voz. |
| Filtros | `model/FilterConfig.kt`, `engine/AreaEvaluator.kt`, `engine/DualRideCoordinator.kt` e `engine/RideLedgerTracker.kt` já cobrem critérios financeiros, áreas, conflitos e histórico. | Reaproveitar em etapas, após validar o significado de cada campo. A ausência de nota em uma entrega não equivale a nota baixa. |

O Ligeirinho já possui cálculo de combustível, resumo por voz, filtros geográficos, negociação da 99 e automações. No GigU, os pontos mais úteis para explorar são perfis por modalidade, validação da janela antes do OCR, comparação de quadros e métricas de lucro percentual e por hora. A análise não confirmou equivalência de filtros geográficos ou automação de aceite e recusa no GigU.

## 4. Piloto sugerido sem alterar Uber Moto e 99

1. **Começar fora do serviço ativo.** Criar um teste local que receba linhas OCR com coordenadas e dimensões de tela. Usar amostras autorizadas do iFood. O pacote distinto permite validar o novo leitor sem disputar os cartões atuais. O projeto já tem `tools/replay_phone_shots.py` como referência para testar imagens no emulador.
2. **Separar os campos de entrega.** Registrar plataforma, modalidade, identificador do cartão, valor oferecido, distância total ou por trecho, duração, coletas, destinos e origem de cada campo. Se houver várias ofertas, manter uma por retângulo. Nunca somar um total com seus trechos nem juntar o preço de uma oferta ao trajeto de outra.
3. **Validar antes de calcular.** Exemplo fictício de R$ 12 por 6 km e 30 min totais resulta em R$ 2/km e R$ 24/h brutos. Sem duração, mostrar apenas R$/km. Sem destino, a avaliação de área fica indeterminada. Sem valor legível, não recomendar a oferta.
4. **Depois, observar ao vivo.** Habilitação explícita, pacote exato, janela própria e resultado apenas informativo. Se houver sobreposição com Uber ou 99, dar prioridade integral ao fluxo atual e suspender o piloto. Não registrar ganhos, acionar voz, tocar, abrir contraproposta ou bloquear outra plataforma.
5. **Só otimizar após medir.** Comparar leitura integral e recortada no mesmo conjunto. Se implementar descarte por similaridade, invalidar ao mudar janela, geometria ou cartão e forçar releituras periódicas. Testar duas ofertas visualmente iguais com mudança apenas nos centavos.

### Critérios propostos para sair do teste local

- Começar com 30 ofertas e 20 telas negativas por plataforma, em claro e escuro, com exemplos de carregamento, mapa, histórico, oferta expirada e aviso sobreposto. Reservar uma parte inédita para validação. É um lote exploratório.
- Medir ofertas detectadas, falsos positivos, acerto por campo, mistura entre cartões, leituras OCR por minuto e latência mediana e p95 até o primeiro resultado correto. Separar tempos de replay de tempos medidos no aparelho.
- Exigir zero toques, zero alteração no histórico e zero mistura de cartões no lote. Repetir as amostras de Uber e 99 com o piloto desligado e ligado, comparando resultados e tempos com a base atual.
- Para inDrive, incluir lista com duas propostas, mudança de preço e tela de negociação. Para Keeta, verificar o que realmente é mostrado sobre tempos e múltiplas entregas. São cenários de teste, sem afirmar que todas as variantes exibem esses campos.

## 5. Escopo e rastreabilidade

Análise estática de `co.gigu.app` 1.3.5, código 1305, distribuído em base e APKs divididos. Foram examinados `info.json`, manifesto, XML de acessibilidade, recursos e DEX da base, além de bibliotecas e textos da variante ARM64. Os dois DEX da pasta extraída coincidem byte a byte com os de `base.zip`. Foram usados aapt, dexdump e inspeção de arquivos locais. Não houve instalação, login, consulta aos serviços do GigU ou teste de campo.

- SHA-256 de `base.zip` — `F6FA919B6E6E61595FB4B5B077E8681FC5ED845A48E7311D3E2170CC257AD499`
- SHA-256 de `split_config.arm64_v8a.apk` — `4D77CA82A26E543FE7D21D09A04DC1D98BD65F6550D3ED4E680B1514CF3CD0BE`

O próximo dado de maior valor é uma sequência anonimizada de telas reais da plataforma escolhida, incluindo o estado anterior, a oferta e o encerramento. Isso permite escrever regras próprias e verificar como distinguir uma oferta nova de uma tela parcial.
