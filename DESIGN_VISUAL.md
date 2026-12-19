# Design visual

## V9 (30/11/2026): Ajustes em Hub com Meu perfil no topo

- **Ajustes** (`ui/V7Ajustes.kt`, aprovada no esboço `design/prototipo_v9_ajustes.html` — Opção 1): substitui as 4 sub-abas
  horizontais por um Hub limpo com o cartão do **Meu perfil** em destaque logo no topo (avatar, nome, e-mail, selo do plano
  com borda de alerta se vencer/acabar, faixa com veículo + último sync real de `SyncManager.lastSyncAt` e "Ver perfil").
- **Categorias com resumos ao vivo:**
  - *Filtro e corridas:* **Propostas**, **Combustível e consumo** (separado do antigo paredão de Motor) e **Apps e automático**
    (Apps de corrida, 99 e Uber juntos e Ações automáticas).
  - *Visual e card:* chave direta de **Modo escuro** (1 toque) e **Botão flutuante e card**.
  - *App e suporte:* **Assistente de permissões** (com badge quando falta ajuste), **Novidades**, **Voltar à configuração padrão**
    e **Diagnóstico** (em sub-tela separada).
- **Navegação:** cada categoria abre sub-tela com botão `← Ajustes`; o botão/gesto Voltar do Android e tocar de novo na aba
  Ajustes voltam ao Hub (`V7Render.kt`, `SectionTabsLayout.kt`). Os atalhos de Operar continuam entrando direto em Propostas
  e Apps e automático.

## V8 (30/11/2026): Zonas refeitas, "99 e Uber juntos" explicado e configuração padrão

- **Zonas** (`ui/V7Zonas.kt`, aprovada no esboço `design/prototipo_v8_zonas.html`): mapa de verdade no topo
  (`V7ZoneMapView` em `ui/V7ZoneMap.kt`: ladrilhos do OpenStreetMap, os mesmos do editor, guardados 14 dias em
  `cacheDir/mapa_osm`; à noite o mapa escurece por filtro de cor; com as zonas desligadas fica cinza). Em cima do mapa:
  a região (abre a folha de regiões: trocar, nova, renomear/excluir, enviar e receber), "Ir p/ Casa" e "Desenhar".
  O ponto azul (GPS) só entra no quadro se estiver a até ~18 km das áreas. Embaixo: o estado em uma frase com a chave
  "Usar zonas", a lista das áreas (formato e cor de cada uma; tocar na lista ou no mapa abre ver de perto, editar no
  mapa, renomear, usar como Casa e a cor no card), "Como o app decide" em três faixas com as cores do card (verde dentro,
  roxo de uma área para outra com Recusar / Você decide / Aceitar sozinho, vermelho fora com "Regra fixa"), Segurança e
  Ruas (cada lista numa folha). Apagar área fica no editor do mapa, que recalcula as ruas da zona.
- **Regras de zona não mudaram**: as três escolhas do roxo são as duas chaves de antes ("Permitir corridas entre zonas"
  e "Aceitar sozinho entre zonas"), acionadas pelas chaves antigas, com a mesma validação.
- **99 e Uber juntos** (`ui/V7Juntos.kt`): a pergunta "Você está numa corrida de um app e toca uma no outro. O que o
  Ligeirinho faz?" com três opções (Mostrar, mas não aceitar sozinho · Recusar tudo até você ficar livre · Não travar),
  o encaixe como exceção e um exemplo com o limite de agora. Comportamento igual ao de antes.
- **Configuração padrão** (`ui/V7Padrao.kt`): as propostas de moto de fábrica são as do app do dono (Fluxo Rápido,
  Equilibrado, Seletivo e Noite Segura, tiradas do registro do celular dele em 30/11/2026), moto 47 km/L e gasolina
  R$ 6,49. Na primeira vez o app oferece essa configuração (no lugar de "moto ou carro?"); em Ajustes › Sistema dá para
  voltar a ela (propostas, ações automáticas e trava 99/Uber; zonas, ruas, combustível, segurança e aparência ficam).
- **Planos**: a tela mostra só os dois mensais, Profissional e Essencial, um embaixo do outro. Quem já tem Diário ou
  Trimestral continua vendo o nome do plano; o servidor ainda aceita esses dois para as versões antigas do app.

## Visual V7 (30/11/2026): telas principais iguais ao protótipo

Referência: `design/prototipo_v7_ligeirinho.html` (abrir no navegador). O app segue esse arquivo, de dia e de noite.

- **Como está montado:** as quatro abas (Operar, Zonas, Ganhos, Ajustes) são desenhadas por código em `ui/V7Operar.kt`,
  `V7Zonas.kt`, `V7Ganhos.kt` e `V7Ajustes.kt`, sempre a partir do que está salvo (`renderV7()` em `V7Render.kt`).
  As seções antigas do `activity_main.xml` continuam no layout, escondidas (tag `legacy`), e guardam as regras de sempre:
  a chave nova (`V7Switch`) espelha a chave antiga e chama `performClick()` nela; o número digitado no teclado
  (`v7Keypad`) vai para o campo antigo e salva com `saveConfigFromUi`. Validação, avisos e salvamento são os mesmos.
- **Peças:** `V7Kit.kt` (cores, textos, cartões, linhas, botões, selos, segmentos, folha de baixo `V7Sheet` e aviso
  `V7Toast` com "Desfazer"), `V7Sheets.kt` (teclado, confirmar, veículo, editor de proposta, regiões, ruas, cores,
  corrida), `V7MapViews.kt` (radar e mapa das zonas) e `V7Switch.kt`.
- **Cores:** `values/colors_v7.xml` e `values-night/colors_v7.xml` (tokens `v7_*`, com os nomes do CSS do protótipo).
  Azul principal #2563EB de dia e #60A5FA à noite.
- **Fonte (30/11/2026, pedido do dono):** Comfortaa, a fonte redonda das imagens de referência, em todos os textos
  (tema, estilos, `UiPolish.Fonts` e `V7.font`). Números (R$, km, %, horas, teclado) na Inter: no kit V7 é o
  `tnum = true` (`V7.numFont`), igual à classe `.tnum` do protótipo; nas páginas internas, os seletores de número.
  O card flutuante continua na Inter (`OverlayManager`). Os pesos vão até 700 (o máximo da Comfortaa), e o protótipo
  segue a mesma regra. A Comfortaa é um arquivo variável e os pesos funcionam pelos `comfortaa_*.xml` (medido: o 700
  pinta 25% mais que o 400). Ela só engrossa menos que a Inter, então, para conferir o negrito, amplie a captura.
- **Acentos das maiúsculas:** na Comfortaa, Á/É/Ã/Ô sobem até 1,06 da altura da letra, e a fonte reserva só 0,88.
  Com `includeFontPadding = false` o Android corta o acento ("ÁREA" vira "AREA"). O texto do kit (`V7Text`) põe
  sozinho a folga que falta em cima quando há uma dessas letras. Texto novo com `includeFontPadding = false` precisa
  do mesmo cuidado.
- **Ícones:** `res/drawable/v7_ic_*.xml`, gerados dos caminhos SVG do protótipo.
- **Barra de abas:** fixa embaixo (`navDock`), ícone + nome; a aba aberta em azul sobre fundo claro (`SectionTabsLayout`).
- **Perfil:** a tela "Meu perfil" (`AccountActivity`, tela ACCOUNT) está no mesmo visual, com os avisos da conta
  (licença renovando com "Tentar novamente", teste já usado, recado do servidor). Entrar, planos, atualização e a
  apresentação inicial não estão no protótipo e ficaram como estavam.
- **Regra que mudou junto (escolha do dono, 30/11/2026):** Aceitar sozinho, Recusar sozinho, Área de risco (99) e
  Endereço incerto valem para todas as propostas (Ajustes > Motor e Zonas > Segurança). Trocar de proposta não mexe
  nelas (`ModePreset.applyTo`/`syncFrom`; teste `DriverPresetsTest.trocarDePropostaNaoMexeNasChavesGeraisDoMotor`).
- **Card flutuante e botão flutuante:** não mudaram.

## Polimento de 28/11/2026 (telas do app)

Nas telas principais, este visual foi trocado pelo V7 (acima). Continua valendo para o que o V7 não redesenhou.

Mesmo conceito das telas de referência que o dono mandou: leve, claro e com fonte redonda.
O card flutuante em cima da 99/Uber e o botão flutuante **não mudaram** (seção "Leitura em menos de 1 segundo", abaixo).

- **Fonte:** Comfortaa (Google Fonts, licença OFL) em todos os textos: `res/font/comfortaa_variable.ttf` com as famílias
  `comfortaa`, `comfortaa_medium`, `comfortaa_semibold` e `comfortaa_bold`. Números digitados e valores (R$, km) seguem na
  Inter (`@font/inter_semibold`), que tem algarismos de largura fixa. Por código: `UiPolish.Fonts`.
- **Peso da fonte em XML:** negrito com `android:textStyle="bold"`; peso médio com `android:fontFamily="@font/comfortaa_medium"`
  no estilo da própria view. Não use `android:textFontWeight` num TextAppearance: o AppCompat descarta e ainda apaga o negrito.
- **Cores** (`values/colors.xml` e `values-night/colors.xml`): tons do azul da logo calculados por luminosidade, como no
  Material 3. Fundo #F8FAFF, cartão #F2F4FD (um tom abaixo), barra de abas #ECEEF8, item escolhido #DAE2FC.
  Botão principal e chave ligada no azul-marinho #2A4A7F. Verde, amarelo e vermelho só para estado.
- **Seções do painel:** `[ícone + título]` fora do cartão (`Widget.Filtro.SectionHeader`), e dentro do cartão
  (`Widget.Filtro.Card`, cantos de 24dp, sem contorno, sombra leve) uma frase curta (`Widget.Filtro.CardIntro`) e as opções.
- **Topo:** nome da aba em letra grande (`TextAppearance.Filtro.PageTitle`), selo do estado do filtro e botão de perfil.
- **Barra de abas:** pílula flutuante; a aba aberta mostra ícone + nome (`item_nav_tab.xml`, montada pelo
  `SectionTabsLayout`). A `BottomNavigationView` continua no layout, escondida, e guarda a aba escolhida.
- **Cartão do estado do filtro:** fundo claro na cor do estado (verde, amarelo, laranja, vermelho), botão redondo
  cheio na cor forte e Ligado / Pausa / Desligado em pílulas (`UiPolish.heroColors`).
- **Botões:** todos em pílula. Grupos de escolha (Pequeno / Médio / Grande) com `Widget.Filtro.Button.Segment`.
- **Textos:** curtos e focados no que fazer. Ajuda "?" = o que a opção resolve + uma "Dica" com o passo ou exemplo.
- **Páginas web** (Ganhos, mapa, favoritos): a fonte vem de `https://font.local/comfortaa.ttf`, servida pelo app
  (`UiPolish.webFont` e `EarningsActivity`).
- **Logo (3.37):** pino de localização inclinado para a frente com três rastros de velocidade em rosa, sobre
  azul-marinho; o nome "ligeirinho" na Comfortaa Bold com os pingos dos "i" em rosa (`WordmarkView`).
  Tudo sai de `tools/icone/logo_v3.py`: ícone do app (fundo, frente e temático), emblema `logo_ligeirinho`,
  pino do botão flutuante `ic_logo_mark` e as imagens da Play em `dist/play-store/3.37/`.
  Os desenhos antigos (`logo_nome`, `icone_v2.py`, `marca_nome.py`) ficaram no projeto, sem uso.

## Leitura em menos de 1 segundo (card flutuante)

Prancha com os mockups: https://claude.ai/artifact/LqUmQBqCSPJ1diqRacEGeV

## Princípio
Ordem de leitura fixa em todos os cards: **símbolo + cor da decisão → valor e R$/h → o que está errado**. O olho aprende o lugar de cada coisa e não precisa procurar.

## 1. Cores de decisão (`overlay/CardPalette.kt`)
- A cor escolhida vira o **matiz** do card, não a cor literal.
- **Fundo:** sempre escuro e pouco saturado (luminância travada). Nunca ofusca à noite, e o texto claro fica sempre acima de 12,9:1 de contraste, mesmo se a escolha for "Laranja" (antes 3,8:1) ou "Amarelo puro" (antes 1,2:1).
- **Acento** (barra lateral, símbolo, R$/h, pílula): o mesmo matiz, clareado até passar 4,5:1 sobre o fundo.
- **Cor neutra** (preto, branco, cinza): o fundo fica neutro, mas o acento usa a cor da decisão (vermelho na recusa etc.).
- **À noite** (tema escuro do sistema ou das 19h às 6h): fundo ~20% mais escuro e texto #ECE9E2 em vez de branco puro, o que tira o "halo" das letras.
- **Forma, além da cor:** cada decisão tem um símbolo (✓ ✕ ⇄ ↩ ?). Funciona com daltonismo e com sol batendo na tela.
- **Garantia:** testes em `CoreFeaturesTest` checam o contraste de todas as cores pré-definidas, em todas as decisões, de dia e de noite.

## 2. Números e tipografia
- Valores em sans-serif medium com algarismos de largura fixa (`tnum`): o número não "pula" quando chega outra oferta.
- "R$" e "/h líq." em metade do tamanho e cor discreta, para o número dominar.
- R$/h na cor de acento, à direita. Valor da corrida em branco, à esquerda.
- No painel, títulos em serifa (Noto Serif, já presente no Android) e controles em Roboto: aparência editorial e calma no app, leitura rápida no card.

## 3. Card flutuante: nível de informação, não só tamanho
| Tamanho | Mostra |
|---|---|
| Compacto | símbolo, título, status, valores e **uma** linha com o motivo principal |
| Normal | + métricas, combustível/lucro, só as falhas do checklist (os acertos viram "4 ok") e as duas ruas |
| Grande | tudo, letras 18% maiores, cada item do checklist, endereços em até 2 linhas |

## 4. Organização do card
- O checklist ordena por gravidade: trava em corrida → falha → atenção → entre zonas → info → ok.
- Linhas "Embarque:"/"Destino:" com o rótulo discreto e o endereço em destaque. Uma falha fica em vermelho-claro.
- Combustível e lucro numa linha só, sem emoji: o valor colorido, o resto discreto.
- A barra de tempo ganhou trilho, então dá para ver quanto falta.

## 5. Abas e rolagem (`SectionTabsLayout.kt`)
- Cada aba lembra onde você parou.
- Tocar de novo na aba ativa volta ao topo.
- Abas com 3 ou mais seções ganham atalhos no topo (Início, Filtros, Zonas). Os nomes vêm do título de cada card, então um card novo entra sozinho.
- Botões do histórico com 48 dp de altura.

## 6. Tema escuro e botão flutuante
- Grafite **quente** (#1C1B19) em vez de azul-marinho. Não é preto puro, para evitar halo.
- O verde neon #00E676 virou #72CC97 à noite e #1F7A4E de dia.
- De dia, marfim (#F6F5F0) com cards quase brancos.
- **Botão arrastável com anel duplo:** escuro por fora (aparece em mapa claro) e claro por dentro (aparece em mapa escuro).
- O botão tem 44 dp de altura, e o estado desligado agora aparece como "PAUSA" (antes "OFF").
- Os cards do histórico seguem o tema (antes eram sempre pretos, até no tema claro).

## Como aplicar e desfazer
1. Rode `aplicar_melhorias_area.bat`. Ele copia `CardPalette.kt`, `OverlayManager.kt`, `SectionTabsLayout.kt` e `MainActivity.kt`. As cores, estilos e o layout já foram gravados direto em `app\src\main\res`.
2. Rode `instalar_no_celular.bat`.
3. Para voltar ao visual anterior **sem perder a demarcação de área**, copie o conteúdo de `_backup_antes_design\`:
   - `main\...` vai para `app\src\main\java\com\ruan\uberareafilter\...`
   - `res\...` vai para `app\src\main\res\...`
   - `overlay\CardPalette.kt` pode ficar: sem os outros arquivos ele não é usado e não atrapalha.

Antes de entregar, revisei o código contra a versão que já compila no seu PC. Corrigi um erro que quebraria o build (`orEmpty()` usado em texto formatado) e um ajuste de layout: os botões do histórico quebravam o rótulo em duas linhas. A compilação desta parte de design ainda não foi feita. Se der erro, o `build_log.txt` mostra a linha.
