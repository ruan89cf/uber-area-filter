# Design visual

## Polimento de 28/11/2026 (telas do app)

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
