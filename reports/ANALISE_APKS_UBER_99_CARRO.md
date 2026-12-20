# Análise Consolidada dos APKs — Uber Driver e 99/DiDi (Foco: Carro)

> **Escopo & Integridade:** Auditoria estática somente leitura de recursos, layouts XML, templates SDUI, metadados e código compilado de UI para compatibilidade de `AccessibilityService` e OCR no modo **Carro** do Ligeirinho. Zero código de produção alterado. Zero APK/XAPK/binário de estudo dentro do repositório. Zero tentativa de bypass de CAPTCHA/Cloudflare.

---

## 1. Artefatos Verificados Independentemente (`aapt.exe` + SHA-256)

Todos os arquivos permanecem exclusivamente em `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\`.

| App | Pacote verificado | Versão (`versionCode`) | SDK (`min/target/compile`) | Arquivo | Tamanho (B) | SHA-256 verificado |
|---|---|---|---:|---|---:|---|
| **Uber Driver** (oficial) | `com.ubercab.driver` | `4.610.10001` (`330716`) | `29 / 36 / 36` | `uber\uber_driver_4.610.10001.xapk` | `270.446.545` | `81920E8D7B89CBC8C745669C5C7AB7A9DB04622E823462FF02EAF9E91745FA47` |
| **Uber Driver** (base) | `com.ubercab.driver` | `4.610.10001` (`330716`) | `29 / 36 / 36` | `uber\xapk_extracted\com.ubercab.driver.apk` | `219.020.862` | `EAD9F0AE1130BBFD06C05016F66C51A84A15E5B23C6E281EF24DDC19CD1B7E16` |
| **99 / DiDi Global** (irmão exato) | `com.didiglobal.driver` | `7.10.78` (`1307107827`) | `23 / 36 / 36` | `99\com.didiglobal.driver_7.10.78.xapk` | `275.599.993` | `DCB90ABE35C529C869EA927C49872326BA204E9B536CBA53C0508B144D29CAAB` |
| **99 / DiDi Global** (base) | `com.didiglobal.driver` | `7.10.78` (`1307107827`) | `23 / 36 / 36` | `99\extracted_xapk\com.didiglobal.driver.apk` | `136.532.806` | `EFAD0EA548175AB99046EDFE69302EEF45D8851BB3220EB9B693071A38959134` |
| **99 / DiDi Global** (split arm64) | `com.didiglobal.driver` | `7.10.78` | — | `99\extracted_xapk\config.arm64_v8a.apk` | `137.875.993` | `BAE1470B75793D45AC466B9652A768EC3783E008B407623390E472DF46EFD449` |
| **99 / DiDi Global** (split xxhdpi) | `com.didiglobal.driver` | `7.10.78` | — | `99\extracted_xapk\config.xxhdpi.apk` | `1.185.896` | `7454C38AC31B43BC1DB90427735ED12BDD269C0C37BBA625462968C73AAF354E` |

- **Splits Uber verificados em `uber\xapk_extracted\`:** `com.ubercab.driver.apk`, `config.arm64_v8a.apk`, `config.xxhdpi.apk`, `BarcodeScanner.apk`, `BarcodeScanner.config.arm64_v8a.apk`, `LiteRT.apk`, `LiteRT.config.arm64_v8a.apk`, `icon.png`, `manifest.json`.
- **Nota sobre `com.app99.driver`:** não foi encontrado sem CAPTCHA/Cloudflare em espelhos públicos limpos nem havia celular conectado via `adb`. O pacote irmão oficial **`com.didiglobal.driver` 7.10.78** (`1307107827`) compartilha o código unificado DiDi/99 BR (confirmado no próprio binário: `global_app_name_pt="99 Motorista"`, literais `"R$"` e `"30,89"` em `dialog_bargain_input_amount_v2.xml`, `"Recusar"` e `brazil_taxi_reject_handler.dart` em `libapp.so`, `dti_entrega_order_card_view.dart`, `99Pay`, `com.app99.driver.permission.ACCESS_SHARE_PROVIDER`).
- **Espelhos limpos validados (reutilizáveis na Wave 2, sem desafio anti-bot):**
  - Uber: `https://d.apkpure.com/b/XAPK/com.ubercab.driver?version=latest`
  - DiDi/99 irmão: `https://d.apkpure.net/b/XAPK/com.didiglobal.driver?version=latest` (e `/b/APK/...`)
- **Higiene do repositório verificada:** `git status --short` lista apenas relatórios Markdown em `reports/` (`APK_UBER_CARRO_RAW.md`, `APK_99_CARRO_RAW.md`, e este consolidado). `git diff --stat` vazio (zero alteração em produção). Varredura fora de `build/`/`.gradle/` confirmou zero APKs/XAPKs/DEX de estudo no repo (apenas builds pré-existentes do próprio Ligeirinho em `dist/` e `apk_para_enviar/`).
- **Relatórios brutos de origem:** [APK_UBER_CARRO_RAW.md](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/reports/APK_UBER_CARRO_RAW.md) e [APK_99_CARRO_RAW.md](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/reports/APK_99_CARRO_RAW.md).

---

## 2. Confirmado no APK (Evidências Diretas Verificadas)

### 2.1 Permissões sensíveis a captura e overlay (`aapt.exe dump badging`)
- **`com.ubercab.driver` (`4.610.10001`):** `SYSTEM_ALERT_WINDOW`, `HIDE_OVERLAY_WINDOWS`, `DETECT_SCREEN_CAPTURE`, `DETECT_SCREEN_RECORDING`. Inclui locale `pt-BR`.
- **`com.didiglobal.driver` (`7.10.78`):** `SYSTEM_ALERT_WINDOW`, `SYSTEM_OVERLAY_WINDOW`, `HIDE_OVERLAY_WINDOWS`, `DETECT_SCREEN_CAPTURE` (não declara `DETECT_SCREEN_RECORDING`). Locales do APK global: `ar/en/es/ja/ru/uk` (sem tabela `pt-rBR` empacotada).

### 2.2 Uber Driver (`com.ubercab.driver` 4.610.10001)
- **Pilha híbrida de UI:** XML Carbon (`com.ubercab.ui.core.*`) + **`event_card_v2` programático** (`CardJobOfferViewV2`) + SDUI/SDF (`DriverOfferItem$DriverOfferSduiItem`) + **Jetpack Compose** pontual (`BaseTag` em `driver_job_board_offers_entry_pill.xml`).
- **Ausência de IDs estáticos por campo no card ao vivo:** ofertas exclusivas e Trip Radar **não têm** View IDs XML para preço, `/km`, categoria, nota, embarque, destino ou paradas. Logo, **OCR + heurística espacial continuam obrigatórios**.
- **IDs e layouts verificados diretamente via `aapt.exe`:**
  - `res/layout/dispatch_rib.xml` (`DispatchView`): `0x7f0a0438 container`, `0x7f0a0efd primary_touch_area`, `0x7f0a0f37 pulse_view`, `0x7f0a10b3 secondary_touch_area`, `0x7f0a04a9 decline_button_container`, `0x7f0a051d dispatch_decline_button`.
  - `res/layout/ub__offer_button.xml`: `0x7f0a0cb5 offer_button` (`BaseMaterialButton`).
  - `res/layout/driver_job_board_offers_entry_pill.xml`: `0x7f0a1886 ub__driver_job_offers_pill_tag` (`com.uber.ui_compose_view.core.tag.BaseTag`).
  - Outros IDs confirmados em `resources.arsc`: `0x7f0a0cb6 offer_release_button`, `0x7f0a0ac9 loading_content_overlay`, `0x7f0a0b79 message_content_overlay`, `0x7f0a143d trip_event_card_container`, `0x7f0a055c driver_offers_job_board_recycler_view`, `0x7f0a055d driver_offers_job_board_side_bar_container`, `0x7f0a055e driver_offers_job_board_toolbar`, `0x7f0a0fb8 refresh_fab`, `0x7f0a03bd clear_expired_offers_button`, `0x7f0a231b ub_driver_offers_overlay_offer_pill_view`, `0x7f0a238f uda_details_accept_button` (Reserva fullscreen, não dispatch ao vivo), `0x7f0a23f8 upfront_offer_configurable_details_accept_button`, `0x7f0a21fe ub__upfront_offer_sdf_container`.
  - **Falso positivo descartado:** `res/layout/overlay_container.xml` (`0x7f0a0d56`, `0x7f0a0be1..0x7f0a0be8`) é HUD de debug (`mobilestudio_overlay_*`), não card de oferta.
- **Dimensões responsivas verificadas (`resources.arsc`):**
  - `driver_offers_browse_loading_focus_card_height = 300dp` (`0x7f070165`)
  - `driver_offers_browse_stack_primary_card_height = 200dp` (`0x7f070168`)
  - `driver_offers_job_board_toolbar_height = 100dp` (`0x7f07016a`)
  - `trip_radar_side_bar_min_width = 72dp` (`0x7f070705`), `max_width = 88dp` (`0x7f070704`)
  - `ui__bottom_sheet_collapsed = 88dp` (`0x7f070af7`), `expanded = 128dp` (`0x7f070af8`)
  - `ui__spacing_unit_3x = 24dp` (`0x7f070b7d`, tamanho do `dispatch_decline_button`)
- **Strings PT-BR verificadas (`resources.arsc`, destaque para NBSP `\u00a0`):**
  - `0x7f130059`: `"Disponível para UberX e Uber\u00a0Comfort"` (**contém `\u00a0`!**)
  - `0x7f13040e`: `"Radar\u00a0de\u00a0viagens encontrado"` (**contém `\u00a0`!**)
  - `0x7f131366`: `"Tudo pronto para sua primeira viagem do Uber\u00a0Moto com um usuário de verdade?"` (**contém `\u00a0`!**)
  - `0x7f130410`: `"Radar de viagens"`, `0x7f13040f`: `"Solicitação vencida"`, `0x7f130a20`: `"Novas solicitações"`, `0x7f130a24`: `"Ver todas as solicitações"`, `0x7f130a25`: `"Esta solicitação não está mais disponível"`, `0x7f130be9`: `"Procurando…"`, `0x7f13110f`: `"Usuário cancelou"`, `0x7f1300f1`: `"Viagem cancelada"`, `0x7f132eba`: `"Partida"`, `0x7f132eb8`: `"Destino"`, `0x7f132df0`: `"Recusar"`.
- **Carro vs Moto (Uber):** **zero layout XML, View ID ou subclasse `CardJobOfferView` separados** para Moto vs Carro (`UberX`/`Comfort`/`Black`/`Flash`/`Direct`). Toda diferença visual entre cards de Carro e Moto é **100% server-driven** em `event_card_v2` / SDUI.

### 2.3 99 / DiDi Global (`com.didiglobal.driver` 7.10.78)
- **Pilha tripla de UI (sem Compose e sem React Native):**
  1. **SDUI XML Flexbox customizado** (`assets/broad_order_card_ui2.xml`, 12.247 B; `assets/broad_order_card_ui3.xml`, 8.852 B).
  2. **Flutter** (`lib/arm64-v8a/libflutter.so` + `libapp.so`), confirmados dentro do binário: `brazil_taxi_reject_handler.dart`, `dti_entrega_order_card_view.dart`, `safety_risk_remind_card_view.dart`, chaves `biz_type`, `car_level`, `vehicle_type`, e literal `"Recusar"`.
  3. **XML nativo Android** para containers, fallback e modais de Negocia / Trip Picker.
- **Zero variantes `sw600dp`/`sw720dp`/`layout-land`** para `broadorder_*` ou `trip_picker_*` (verificado diretamente no ZIP).
- **Verificação direta dos templates SDUI (`ui2` e `ui3`):**
  - `broad_order_card_ui2.xml` (preço upfront): contém `driver_income`, `product_info.title`, `way_points_info`, `flex-wrap="wrap"`, `tips_panel` e `margin-bottom="-10"`.
  - `broad_order_card_ui3.xml` (sem preço upfront, foco em `starting.eta`/`eda` 44sp): contém `starting.eta`, `way_points_info`, fundo **`#353535`**, `tips_panel` com `margin-bottom="-10"`. *(Detalhe verificado: a ocorrência de `driver_income` em `ui3` é apenas `driver_income_tip_icon`, não preço numérico.)*
- **IDs e layouts verificados diretamente via `aapt.exe`:**
  - `broadorder_ordershow_info_card_v2.xml`: `0x7f0b2432/2431/2433` (voz), `0x7f0b0c52 info_card_container`, `0x7f0b1b0e strive_order_button`, `0x7f0b016d bargain_container`, `0x7f0b016e bargain_divide_title`, `0x7f0b016f bargain_options`.
  - `layout_strive_bargain.xml`: `0x7f0b1b0f strive_parent`, `0x7f0b1b0d strive_btn` (48dp), `0x7f0b19a3 single_other` (51×48dp, botão de lápis/oferta livre), `0x7f0b19a2 single_iv` (20×20dp), `0x7f0b016d bargain_container`.
  - `dialog_bargain_input_amount_v2.xml`: `0x7f0b165c price_decrease` (raw **`"-2"`**, 62×36dp), `0x7f0b1658 price_add` (raw **`"+2"`**, 62×36dp), `0x7f0b1662 price_symbol` (raw **`"R$"`**), `0x7f0b165d price_edit` (`AmountDecimalEditText`, raw **`"30,89"`**), `0x7f0b1660 price_ipk` (R$/km).
  - `layout_trip_picker_item_order_new.xml`: `0x7f0b165b` (`price_currency`), `0x7f0b165f` (`NumberRollTextview`), `0x7f0b0589` (raw `"Fare"`), `0x7f0b14a7` (raw `"New"`), `0x7f0b1d6c trip_picker_item_t3_addr` (parada/3º endereço).
  - Outros IDs verificados: `0x7f0b1707 refuse_order`, `0x7f150e65 global_app_name_pt = "99 Motorista"`.
- **Carro vs Moto (99/DiDi):** **zero XML separado** de oferta para Moto vs Carro; seleção dinâmica em runtime (`biz_type`, `product_id`, `car_level`, `vehicle_type`). Em Carro/Negocia, o card pode crescer verticalmente por `flex-wrap="wrap"` em `labels[]`/`product_info.title`, `tips_panel` (`margin-bottom="-10"`), `way_points_info` / `t3_addr` e `bargain_container` + `single_other`.

---

## 3. Confirmado no Código do Ligeirinho (Cruzamento Arquivo/Linha)

| Arquivo e linha | Comportamento atual confirmado | Impacto frente aos APKs analisados |
|---|---|---|
| [CarroReaders.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/vehicle/CarroReaders.kt#L12-L36) | `CarroUberLayout` e `CarroNineNineLayout` apenas retornam `original` (sem lógica própria de Carro). | Nenhuma proteção/calibração específica de Carro está ativa em produção hoje; tudo cai nos parsers compartilhados (Moto). |
| [UberCaptureModule.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/driver/UberCaptureModule.kt#L333-L335) e [L416-L422](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/driver/UberCaptureModule.kt#L416-L422) | Descarta qualquer linha com `box.top < 0.24f * H` e aplica `topClipBoundary` em `0.28f` (com `headerBadgeBox`) ou `0.33f`. | Cards mais altos no modo Carro (com `CardClusterView`, múltiplas pílulas, paradas ou `Radar de viagens`) que comecem acima de 24–28% perdem cabeçalho/preço — consistente com o que [CarLayoutReplayTest.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/test/java/com/ligeirinho/filtrocorridas/lab/CarLayoutReplayTest.kt#L80-L97) já expõe. |
| [UberCaptureModule.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/driver/UberCaptureModule.kt#L346-L357) | `headerBadgeBox` reconhece `uberx`, `comfort`, `uber comfort`, `black`, `uber black`, `flash`, `uber flash`, `bag`, `uber bag`, `exclusivo`, `moto` dentro de `0.26f..0.72f`. | Não reconhece `uber direct` / `direct`, `prioridade` / `uber prioridade` / `uberx prioridade`, `uber pet`, `uber xl`. |
| [UberCaptureModule.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/driver/UberCaptureModule.kt#L877-L891) | `isMetadataOrActionLine` filtra `moto`, `endsWith(" moto")`, `exclusivo`, `verificado`, mas **não** `uberx`, `comfort`, `black`, `flash`, `bag`. | Se um selo de categoria de Carro aparecer após/próximo de um cabeçalho de trecho, pode ser confundido com linha de endereço (hoje mitigado só por estar acima do 1º trecho). |
| [UberCaptureModule.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/driver/UberCaptureModule.kt#L582-L592) e [L648-L750](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/driver/UberCaptureModule.kt#L648-L750) | Procura topo de card **branco** (`r,g,b > 244`) e `[ X ]` escuro em `X=82%..93%` (`fallback 87.05%`, `cardTop + 3.8%`). | Compatível com `dispatch_decline_button` (`24dp` no `secondary_touch_area` de `dispatch_rib.xml`), mas vulnerável a modo escuro da Uber (não coberto por `rowWhiteFraction`). |
| [NineNineCaptureModule.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/driver/NineNineCaptureModule.kt#L41-L58) | Delega 100% para `RideOfferParser.parseFromOrderedLines(...)` e repassa `isRideOffer`, `isContinuePrompt`, `isRatingScreen`, `isCounterOfferEditor`. | Toda melhoria de Carro/Negocia precisa ocorrer via `CarroNineNineLayout` ou pós-processamento isolado, mantendo os 24 arquivos Moto congelados. |
| [RideOfferParser.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/engine/RideOfferParser.kt#L529-L586) | Corta `box.top < 0.30f`; só resgata o topo (`isTopNineNineOffer`) quando há `taxa99`/`taxa 99`/`tarifa base dinamica` em `topTexts` e botão `Aceitar` entre `0.45f..0.68f`. | Cards altos de Carro com `tips_panel` + `labels[]` em wrap + paradas (`way_points_info`) começando acima de 30% perdem preço se `Aceitar` ficar abaixo de 68%. |
| [RideOfferParser.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/engine/RideOfferParser.kt#L658-L677) e [L1132-L1151](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/engine/RideOfferParser.kt#L1132-L1151) | `isNegotiable` checa `startsWith("aceitar por")` ou `startsWith("moto negocia")`; `PENCIL_X_FRACTION = 0.877f`; `editorStepPlusRegex = ^\+\s*[0oO]\s*[,.]\s*5$`. | Não detecta `"99 negocia"` sem `"aceitar por"`; `editorStepPlusRegex` não casa `"+2"`/`"-2"` vistos em `dialog_bargain_input_amount_v2.xml` (embora `price_ipk` de R$/km já exista no modal e não seja lido como métrica auxiliar). |
| [RideOfferParser.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/engine/RideOfferParser.kt#L957) | `findDarkButtonCentroid` busca `#22252A` (`r 20..58, g 20..60, b 24..66`). | Próximo ao fundo `#353535` (`53,53,53`) de `broad_order_card_ui2/ui3.xml`, o que exige atenção em telas de Carro com `tips_panel` acima do card. |
| [RideOfferParser.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/engine/RideOfferParser.kt#L1336-L1339) | `cardCategoryAnchorRegex` cobre `moto|pop|comfort|plus|entrega|negocia|taxi|uber\s*x|uberx|flash`. | Não inclui `black` / `expresso` / `electric`. |
| [DriverModalityFallback.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/DriverModalityFallback.kt#L35-L38) e [L125](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/DriverModalityFallback.kt#L125) | `passengerHeader` bloqueia fallback quando vê `uberx`, `uber moto`, `comfort`, `uber black`, `moto flash`, `99pop`, `99moto`, `99negocia`. | Não lista `99\s*plus`, `99\s*comfort`, `uber\s*bag`, `uber\s*flash` em `passengerHeader`. |
| [TextNormalizer.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/engine/TextNormalizer.kt#L11) e [PlatformTextParsing.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/PlatformTextParsing.kt#L13) | Ambos normalizam espaços com `Regex("\\s+")` (sem `\p{Z}` nem normalização explícita de `\u00a0`). | **Risco confirmado em strings Uber (`\u00a0`):** em regex Java padrão sem flag Unicode, `\s` não casa NBSP (`\u00a0`), podendo quebrar matching exato de `"uber comfort"`, `"uber moto"` ou `"radar de viagens"` caso o texto venha de AccessibilityNode ou OCR preservando `\u00a0`. |
| [CarLayoutReplayTest.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/test/java/com/ligeirinho/filtrocorridas/lab/CarLayoutReplayTest.kt#L14-L102) | Replay sintético para `UberX`, `Comfort`, `Black`, `99Pop`, `99Plus`, `99 Negocia` em `720×1280`, `1080×2400`, `1220×2712`, com `start` em `140..460`. | Já reproduz perda de preço quando `start < 340` (exceto `99 Negocia`), alinhada aos cortes `0.24f`/`0.28f`/`0.33f`/`0.30f` acima. |

---

## 4. Hipótese / Ainda Requer Validação Real no Aparelho

1. **Árvore `AccessibilityNodeInfo` ao vivo:**
   - Na **Uber** (`CardJobOfferViewV2` / SDUI / `ComposeView`): confirmar se o texto de preço, nota, paradas e `dispatch_decline_button` (`0x7f0a051d`) chega completo via AccessibilityNode ou se `HIDE_OVERLAY_WINDOWS` / flags de proteção / `DETECT_SCREEN_CAPTURE` afetam a leitura/overlay em aparelhos Android 14–16.
   - Na **99** (`OrderShowFlutterFrameLayout` / Flutter): confirmar quais nós semânticos reais são expostos no `com.app99.driver` brasileiro (em especial Trip Picker / `99 Negocia` e cards `Entrega`/`99Food`).
2. **Strings PT-BR exatas do `com.app99.driver` (Brasil):** validar em aparelho real (ou APK oficial brasileiro quando disponível sem anti-bot) os textos literais de `99Pop`, `99Plus`, `99Comfort`, `99Moto`, `99 Negocia`, `Taxa99`, `Opções de Corridas`, `99Food` e `Área de risco` — ausentes no `resources.arsc` global do `com.didiglobal.driver`.
3. **Passo do botão na tela "Sua oferta" (99 Negocia BR):** confirmar se no Brasil o botão de incremento exibe `"+0,5"` (como em `RideOfferParser.kt:677`), `"+2"` (como no raw de `dialog_bargain_input_amount_v2.xml`), ou passo dinâmico conforme o valor da corrida.
4. **Tema escuro / contraste na Uber e altura real de cards Carro:** validar em prints reais (UberX/Comfort/Black com múltiplas paradas e `Radar de viagens`, 99Pop/99Plus/99 Negocia com `tips_panel` e 2–3 linhas de endereço) se o corte `0.24f`/`0.30f` e a detecção de borda branca (`rowWhiteFraction > 244`) falham em casos reais de produção.
5. **Comportamento real de `\u00a0` (NBSP):** confirmar se ML Kit OCR emite espaço ASCII ou `\u00a0`, e testar no runtime Android/ART se `Regex("\\s+")` normaliza `\u00a0` (substituir por `[\s\u00a0\p{Z}]+` somente em helpers de Carro/normalização futura quando autorizado).
