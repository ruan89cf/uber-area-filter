# Ligeirinho | Cobertura e candidatos à BETA

**Moto e Carro compartilham os leitores da Uber e da 99.** A escolha do veículo carrega critérios e consumo. O app visível e o conteúdo do cartão determinam a interpretação. Assim, a mesma oferta pode ter os mesmos campos lidos e uma decisão diferente ao trocar de perfil.

## 1. O que o projeto atende hoje

| Veículo | Plataforma | Passageiros | Encomendas | Negociação | Situação |
|---|---|---|---|---|---|
| Moto | 99 | 99 Moto | 99 Entrega Moto | 99 Negocia com sugestões e contraproposta | Uso em moto validado pelo proprietário. Preservar |
| Moto | Uber | Uber Moto | Moto Flash / Flash | Sem fluxo específico | Uso em moto validado pelo proprietário. Preservar |
| Carro | 99 | 99Pop e Comfort em texto simulado | Texto simulado de Entrega | Mesmo leitor da 99, sem validação em carro | A validar com telas reais |
| Carro | Uber | UberX, Comfort e Black em texto simulado | Texto simulado de Uber Flash | Sem fluxo específico | A validar com telas reais |

O relato de uso em moto refere-se às plataformas. O teste não certifica todas as variantes de cada modalidade. Entrega de encomenda e entrega de comida exigem validações separadas. Um cartão com o título “Flash” não demonstra que o leitor interpreta Uber Delivery. Da mesma forma, 99 Entrega e 99 Food não são equivalentes.

## 2. O que adicionar ou validar

| Prioridade sugerida | Perfil | Origem da tela | Primeiro teste da BETA |
|---|---|---|---|
| 1 | iFood | `br.com.ifood.driver.app` confirmado no aparelho | Distinguir valor da oferta de saldo, coleta e destino, distância e tempo total quando exibidos |
| 1 | inDrive | `sinet.startup.inDriver` confirmado no aparelho | Isolar cada oferta e distinguir preço proposto de contraproposta |
| 2 | Keeta | `com.sankuai.sailor.courier` a confirmar | Validar entrega sem tempo visível e com mais de uma parada |
| 2 | 99 Food | Janela da 99 no GigU | Diferenciar pedido de comida de encomenda e corrida com passageiro |
| 2 | 99 Opções | Janela da 99 no GigU | Distinguir aviso, lista e cartão individual. Impedir combinação entre ofertas |
| 2 | Uber Delivery | Janela da Uber no GigU | Diferenciar entrega, Flash e passageiro em uma janela compartilhada |
| 3 | Urbano Norte | `br.com.urbanonorte.taxi.drivermachine` a confirmar | Obter uma sequência do app local |
| 3 | Lady Driver, Machine, Fábrica 704 | Somente no catálogo BR compilado nesta inspeção | Confirmar disponibilidade, pacote e layout de cada um |

As prioridades refletem a possibilidade de testar sem interferir na operação atual. Nenhum dos novos leitores foi ativado. Para carro, testar o leitor existente antes de planejar outro. Para as novas plataformas, confirmar quais veículos e categorias realmente aparecem nas ofertas de cada conta.

## 3. O que acontece quando o motorista troca Moto por Carro

1. `ui/V7Sheets.kt` chama `switchVehicleProfile` em `ui/MainPresetsUi.kt:922`. O app salva o consumo anterior e restaura o consumo e a proposta ativa do veículo escolhido.
2. `model/DriverPresets.kt:100` aplica limites de ganho, distância, nota, paradas e critérios de trânsito. Os valores iniciais de consumo são 47 km/L para moto e 10 km/L para carro. Podem ser personalizados.
3. `driver/DriverCaptureModules.kt` escolhe entre apenas 99, apenas Uber, ambos ou desativado. No modo simultâneo, `driver/AppCaptureRouter.kt` usa sinais como Taxa99, contagem de corridas, Exclusivo e janela Uber. Não consulta o veículo selecionado.
4. `driver/UberCaptureModule.kt:349` reconhece vários títulos no mesmo leitor. `engine/RideOfferParser.kt:573` identifica uma disposição de cartão superior da 99 usando textos e posições. Essa regra pode ser acionada em qualquer perfil.

**Particularidade da rota.** Em `storage/ConfigRepository.kt:269–270` e `ui/MainActivity.kt:1526`, a consulta de trânsito fica em `car` nos dois perfis. O comentário indica uma escolha para aproximar a rota da 99 em moto. O serviço usa esse campo em `service/UberAccessibilityService.kt:4771`. Isso não interfere no OCR. Manter a calibração atual durante a BETA.

Os caminhos acima partem de `app/src/main/java/com/ligeirinho/filtrocorridas/`.

## 4. Como a leitura se adapta à tela

| Etapa | Ligeirinho atual | GigU 1.3.15 |
|---|---|---|
| Medir | Métricas do aparelho e retângulos das janelas. Para interpretar o OCR, usa a largura e altura do bitmap capturado | `CdgServices.H` acessa `getCurrentWindowMetrics` e atualiza as medidas quando a configuração muda |
| Localizar | Verifica posição, tamanho e sobreposição. Na Uber, pode filtrar linhas cujo centro fica fora da janela | `wo0.a` consulta os limites da janela e da raiz acessível. `CdgAppTarget` guarda pacote, retângulo e posição |
| Preparar | No fluxo principal, o ML Kit recebe a tela inteira. O leitor usa texto, posições relativas, pixels e, em certos casos, nós da janela | `CdgServices.u` limita o retângulo à imagem. `lq0.g` pode recortar e redimensionar a região proporcionalmente |
| Interpretar | Dois módulos. No leitor Uber, uma das buscas por título usa a faixa de 26% a 72% da altura. Na 99, há lógica para cartões no alto e embaixo | IDs opcionais de componentes, OCR, regras por perfil e funções Lua. Os IDs e scripts efetivamente ativos de cada tela ainda são desconhecidos |

Na rotina padrão de escala observada no GigU, a **largura** de referência é 1.080 px em retrato e 1.920 px em paisagem. Sem largura explícita, a rotina reduz imagens maiores e preserva as menores. Com largura explícita, pode ampliar até 2×, limitando a ampliação pela área de 5,2 milhões de pixels. Isso não significa que toda captura tenha resolução fixa.

**Exemplo no Moto G86.** A tela inteira de 1.220 × 2.712 px, se passar pela regra padrão em retrato, resulta em aproximadamente 1.080 × 2.401 px. É uma projeção matemática. Uma janela menor terá outro recorte. A dimensão do aparelho não revela o veículo.

**Regra sugerida para a BETA.** Localizar a janela pelo pacote, identificar cada cartão e calcular posições dentro dele. Se um cartão começa em y = 1.000 e tem 800 px de altura, o ponto y = 1.400 está a 50% do cartão, independentemente da altura total da tela. Guardar a origem do recorte e o fator de escala. Separar reconhecimento da modalidade, extração de campos e avaliação financeira.

## 5. Teste local realizado

Executei três testes JUnit na variante `sideloadDebug`, sem falhas. Um teste temporário comparou as configurações iniciais Moto/Fluxo Rápido e Carro/Equilibrado com as duas plataformas ativas. Foram dois modelos de texto, variando apenas o título, com a origem preferencial fornecida ao roteador.

| Modelo | Títulos usados | Resultado nos dois perfis |
|---|---|---|
| Uber | Moto, UberX, Comfort, Black, Moto Flash, Uber Flash | R$ 24,00, 9,5 km, nota 4,88, uma parada |
| 99 | Moto, 99Pop, Comfort, Entrega Moto, Entrega | R$ 13,00, 11,3 km, nota 4,89 |

Os 11 pares também coincidiram em origem, endereços, sinalização de oferta e negociação. Os dois testes existentes verificaram parada real no UberX versus rua com “Parada” no nome, e a leitura de botões sugeridos da 99 Negocia.

**Limite do ensaio.** A entrada foi texto já reconhecido, sem pixels ou caixas de posição. O ensaio comprova a igualdade dos campos nesses exemplos. Não valida o OCR, a identificação autônoma da categoria, os endereços de uma entrega real, o modo flutuante ou os alvos de toque.

**Próxima validação.** Para cada nova modalidade, reunir telas anonimizadas antes, durante e após uma oferta, com tema claro e escuro, fonte ampliada, pop-up e uma tela negativa de saldo ou histórico. Na primeira BETA, mostrar somente a leitura, sem toques, voz ou lançamentos em ganhos. Se faltar duração, não calcular R$/h. Se não houver nota de passageiro, não aplicar nota mínima.

[Inspeção do GigU no aparelho](gigu_1315/INSPECAO.md) · [Catálogo e análise inicial](GIGU_DESCOBERTA.md)
