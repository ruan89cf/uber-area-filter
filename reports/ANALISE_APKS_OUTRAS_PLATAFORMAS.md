# Análise Consolidada dos APKs — Outras Plataformas (Wave 2)

> **Escopo & Integridade:** Auditoria estática somente leitura de recursos, layouts XML, templates SDUI/Compose/WebView, permissões e strings PT-BR dos 7 pacotes-alvo da Wave 2, cruzada diretamente contra o código do Ligeirinho (`DeliverySingleCardExtractor.kt`, `MultiCardListExtractor.kt` / `WhiteLabelRideExtractor`, `PlatformProfiles.kt`, `PlatformTextParsing.kt`). Zero código de produção alterado. Zero APK/XAPK/binário de estudo no repositório. Zero tentativa de bypass de CAPTCHA/Cloudflare.

---

## 1. Matriz de Artefatos Verificados Independentemente (`aapt.exe` / `aapt2.exe` + SHA-256)

Todos os arquivos permanecem exclusivamente em `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\{delivery,rides}\`.

| Plataforma | Pacote (`aapt`) | Status | Versão (`versionCode`) | SDK (`min/target/compile`) | Pilha de UI | `SYSTEM_ALERT_WINDOW` / `HIDE_OVERLAY_WINDOWS` / `DETECT_SCREEN_CAPTURE` | SHA-256 base APK (verificado) |
|---|---|---|---:|---:|---|---|---|
| **iFood Entregador** | `br.com.ifood.driver.app` | Baixado (XAPK) | `3.138.0` (`10148000`) | `32 / 36 / 37` | **Jetpack Compose + Compose Multiplatform** (653 `composeResources/`) + DexProtector | `SAW` ✅ · `HOW` ❌ · `DSC` ✅ *(+ `REQUEST_DELETE_PACKAGES`)* | `53A3A2F7F3EB791D06500079799DFEAC1CC1475E8F159895823BAEBED002A0CF` |
| **Keeta Entregador** | `com.sankuai.sailor.courier` | Baixado (XAPK) | `2.33.201` (`200330201`) | `24 / 36 / 36` | **Tripla:** XML nativo + **Mach Pro SDUI** (150 templates QuickJS) + MRN/Hermes | `SAW` ✅ · `HOW` ❌ · `DSC` ✅ *(+ `ACCESS_THREAT_DETECTION`)* | `D6C9B0ABDC073B6AD3355F39BC7A767674C8CB19808FC3B77A4365A0717EF4CD` |
| **inDrive** | `sinet.startup.inDriver` *(case-sensitive!)* | Baixado (XAPK) | `5.197.0` (`2096`) | `32 / 36 / 37` | **Tripla:** XML nativo (`layout-land/`) + Compose + Flutter (1.346 assets) | `SAW` ✅ · **`HOW` ✅** *(estático; 0 hits `setHideOverlayWindows`)* · **`DSC` ✅** *(`registerScreenCaptureCallback`)* | `5FB16D26EFB218282A96B1EEB5C755A9EFFC9BB5B4AB2452F62BE018D310E32D` |
| **Urbano Norte** | `br.com.urbanonorte.taxi.drivermachine` | Baixado (XAPK) | `25.17` (`5166`) | `24 / 36 / 36` | **XML nativo puro** (**Gaudium Machine**; `br/com/gaudium`, `https://machine.global`, 0 `.so`) | `SAW` ✅ · `HOW` ❌ · `DSC` ❌ | `0A1299A399E7726C8C15B5E6671A36093BED4857CF833BC1CDAE3D1FA36F63C3` |
| **Lady Driver** | `br.com.ladydriver.driver` | Baixado (APK) | `6.8.84` (`60884003`) | `27 / 35 / 35` | **XML nativo independente** (`res/` ofuscado + `libsqlcipher.so`) | `SAW` ✅ · `HOW` ❌ · `DSC` ❌ | `2FF228EF3C43C32EB9075DC6EE6B872703A26503BE8820C51B21AF8EDB6A623B` |
| **Machine** | `machine.global.drivers` | **404 (não indexado)** | N/A | N/A | **Mesmo framework de Urbano Norte** (Gaudium Machine publica pacotes por cliente) | N/A | N/A |
| **Fábrica 704** | `br.com.fabrica704.fabrica704.driver` | Baixado (APK) | `1.58.7` (`15807`) | `22 / 32 / 32` | **Apache Cordova WebView** (`assets/www/`, sem IDs XML de oferta) | `SAW` ✅ · `HOW` ❌ · `DSC` ❌ | `74DA2195511F32FC7CC2C627A7CF445BCCD8922AEB70833B652892F447C338C5` |

- **SHA-256 dos XAPKs originais verificados:**
  - `delivery\ifood_3.138.0.xapk` (`103.625.063` B): `146A5F86F30D12253720F56E0BF0D03AFA2AAA2B68D14DADDE5D349722E58B12`
  - `delivery\keeta_2.33.201.xapk` (`266.813.186` B): `54025F77BB0B56805D87FD5AC50C60387002BFC2A0C601B466772A58F4D7CFA2`
  - `rides\indrive.xapk` (`231.982.206` B): `DDE385E1720325E8E1D810C2DF3BDC28461BC6043011A3A68AE66D571F385FB5`
  - `rides\urbano_norte.xapk` (`28.414.662` B): `85CC2E8C1B81CD8DF8F3409127CBAA56136DB3905C9DFB69EFDC033176F8F62E`
- **Espelho limpo validado:** `https://d.apkpure.net/b/XAPK/<pkg>?version=latest` (`d.apkpure.com` retornou HTTP 403 e foi abandonado imediatamente em todos os casos).
- **Relatórios brutos de origem:** [APK_DELIVERY_RAW.md](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/reports/APK_DELIVERY_RAW.md) e [APK_RIDES_RAW.md](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/reports/APK_RIDES_RAW.md).

---

## 2. Confirmado no APK (Spot-Check Independente)

### 2.1 Descobertas Estruturais Transversais
1. **White-labels NÃO compartilham um único framework:**
   - **Urbano Norte = Gaudium Machine** (`br/com/gaudium` e `https://machine.global` confirmados em `classes.dex`, 0 `.so`).
   - **Lady Driver** = XML nativo independente com `libsqlcipher.so` e sem negociação.
   - **Fábrica 704** = **Apache Cordova WebView** (`assets/www/cordova.js` + `call.html` + `offer/index.html` + `i18n/pt_br.json`), sem View IDs nativos de oferta.
2. **Superfícies secundárias multi-oferta em apps modelados como `SINGLE_CARD`:**
   - **iFood:** Route Pool (`"ROTAS DISPONÍVEIS"`, `delivery_route_list_pool_header_title`, `"Pegar rota"`, `"%1$s em %2$s"`).
   - **Keeta:** Billboard / Grab pool (`mach_pro_sailor_d_waybill_billboardList`, `id/rl_billboard`).
   - **Fábrica 704:** lista de lances `#listTripBidOffer` (`"Valor de referência:"` + `"Valor do Lance:"`).
   - **Lady Driver:** lista de **pacotes agendados** (`item_offer` -> `valueOffer` `"R$160,00"` + `scheduleCount` `"3 viagens"` — **bundle multi-corrida**, não corrida única!).
3. **Falsos positivos de ID descartados (verificados diretamente):**
   - **iFood:** `leasing_offer_title` / `refuse_offer_title` são oferta de **maquininha**, não entrega.
   - **Keeta:** `id/btn_accept` (`0x7f0b00d4`) e `id/img_reject` (`0x7f0b02ec`) pertencem a **`callkit_*` VOIP** (`callkit_activity_call_kit.xml` etc.).
4. **Higiene de NBSP (`\u00a0`):**
   - Diferente da Uber (`\u00a0` confirmado em PT-BR), **iFood** (`.cvr` de oferta: `0` hits) e **Keeta** (`newWaybill/bundle.qbc`: `0` bytes `\xc2\xa0`) não apresentaram NBSP nos recursos verificados.
5. **Layout paisagem / tablet:** apenas **inDrive** traz variantes explícitas `res/layout-land/driver_order_container*.xml`. Nenhum dos outros 5 APKs baixados traz overrides `sw600dp`/`layout-land` para cards de oferta.

### 2.2 View IDs Candidatos (`triggerViewIds`) e Strings Chave Confirmadas
- **iFood (`br.com.ifood.driver.app`):**
  - Único ID host real de oferta ao vivo: `0x7f0b058e id/routeOfferFragmentContainer` (campos internos ficam em Compose, **OCR obrigatório**).
  - `.cvr` verificados (base64): `route_offer_accept_offer="Aceitar"`, `route_offer_refuse_offer="Rejeitar"`, `route_offer_value_tag_promotion_label="Promo %1$s"`, `route_offer_cluster_label="%1$s Paradas"`, `booking_route_offer_period_gains="Total do período"`, `route_offer_value_modification_current_route_label="Rota em andamento: %1$s"`, `delivery_route_list_pool_header_title="ROTAS DISPONÍVEIS"`, `delivery_route_pool_take_route_button_txt="Pegar rota"`, `delivery_route_pool_distance_duration_label="%1$s em %2$s"`.
  - Contém `res/layout/activity_deny_listed_apps_block.xml` + DexProtector (descritivo apenas; Ligeirinho segue 100% read-only).
- **Keeta (`com.sankuai.sailor.courier`):**
  - Card nativo **preto `#000000`** (`res/layout/layout_new_waybill_container.xml`): `0x7f0b0124 id/card_view`, `0x7f0b0749 id/tv_price`, `0x7f0b06ab id/tv_add_on_price`, `0x7f0b06f0 id/tv_distance` (sample `"1,7km total"`), `0x7f0b06aa id/tv_action_button` (sample `"Grab (30)"`). Outros: `0x7f0b026b id/group_order_content_layout`, `0x7f0b0569 id/rl_billboard`.
  - QBC verificado (`newWaybill`): `"Quero esse"`, `"Pegar"`, `"extra de entrega caprichada"`, `"entrega combinada"`, `"Cheguei na loja"`, `"KeetaBox"`, `"Valor (est.)"`.
  - QBC verificado (`Income@0.0.5.zip`, `account_main@0.0.53.zip` etc.): **`"Ganhos de hoje (est.)"`**.
- **inDrive (`sinet.startup.inDriver`):**
  - IDs verificados (`aapt2`): `0x7f0a0eea orders_main_recyclerview_orders`, `0x7f0a0ae5 item_order_container`, `0x7f0a0e43 order_info_textview_price`, `0x7f0a0e44 order_info_textview_price_per_km`, `0x7f0a0d7b order_button_accept_price_stage_0`, `0x7f0a0d89 order_button_offer_your_fare_stage_0`, `0x7f0a10cf rebid_scrollablerebidbuttonsview_price_buttons`.
  - `registerScreenCaptureCallback` confirmado em `classes4.dex` e `classes9.dex`; zero hits de `setHideOverlayWindows`.
  - PT-BR verificados: `"Ofereça sua tarifa"`, `"Sugira sua tarifa"`, `"Procurando pedidos…"`, `"Você ofereceu %1$s, por favor, aguarde"`, `"Estou aqui"`.
- **Urbano Norte (`br.com.urbanonorte.taxi.drivermachine`):**
  - IDs verificados: `0x7f0a0885 txtValorGanho`, `0x7f0a0886 txtValorKm`, `0x7f0a0887 txtValorKmAceitarCorrida`, `0x7f0a00db btnAceitar`, `0x7f0a05ea seekAceite`, `0x7f0a0113 btnNegociacaoAceitar`.
  - String crítica verificada: `0x7f110783 string/valor_km` → **`(pt) "%1$s por km"`** (sem `/`). Também confirmados `"Arraste para aceitar"`, `"Nenhuma corrida no momento..."`, `"Ganho por km"`.
- **Lady Driver (`br.com.ladydriver.driver`):**
  - IDs verificados: `0x7f0a0479 tvRideValue`, `0x7f0a007a btAccept`, `0x7f0a03df tvCountdown`, `0x7f0a0434 tvLadyNamica`, `0x7f0a02af offerCardView`, `0x7f0a0505 valueOffer`, `0x7f0d0030 layout/activity_ride_request`, `0x7f0d00af layout/item_offer`.
- **Fábrica 704 (`br.com.fabrica704.fabrica704.driver`):**
  - DOM `call.html` verificado: `#priceTrip`, `#btn-accept-trip`, `#estimatedStartTrip`, `#estimatedEndTrip`, `#bonusTrip`, `#haveReturn`.
  - DOM `offer/index.html` verificado: `#listTripBidOffer`.
  - `i18n/pt_br.json` verificado: `"Valor de referência:"`, `"Valor do Lance:"`, `"Estimativa (Cliente):"`, `"Estimativa (Viagem):"`.

---

## 3. Confirmado no Código do Ligeirinho (Bugs/Lacunas Priorizados — Somente Leitura)

| Prioridade | Arquivo e linha | Estado atual confirmado | Impacto real revelado pelos APKs |
|---|---|---|---|
| **P0 (bug real de preço)** | [PlatformTextParsing.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/PlatformTextParsing.kt#L22-L25) | `UNIT_RATE_REGEX` só exclui `R$ X,XX / (km\|h\|hora\|min)`. | Em **Urbano Norte / Machine** (`valor_km = "%1$s por km"`), `"R$ 2,10 por km"` **bypassa** `UNIT_RATE_REGEX` e entra em `CURRENCY_REGEX` como candidato de tarifa! |
| **P0 (multi-R$ em entrega)** | [DeliverySingleCardExtractor.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/DeliverySingleCardExtractor.kt#L583-L588) | `BALANCE_LINE_MARKERS` não tem `"total do periodo"`, `"ganhos do horario"`, `"ganhos de hoje"`, `"ganhos mensais"`, `"rota em andamento"`. `BONUS_MARKERS` tem `"promocao"`, **não** `"promo"` nem `"subsidio"`. | Em **iFood** (`+Entregas` / `"Promo %1$s"`) e **Keeta** (`"Ganhos de hoje (est.)"`), valores de período/promo competem com o valor principal e geram `CONFLICTING` ou valor errado. |
| **P1 (duração ausente)** | [PlatformTextParsing.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/PlatformTextParsing.kt#L157-L185) | `offerDuration()` só casa `timeOnly` isolado ou com keyword de `totalTime` (`total`, `eta`, etc.). | Formatos combinados **`"12km/25min"`**, **`"12km / 25min"`** (**Fábrica 704**) e **`"%1$s em %2$s"`** (**iFood Route Pool**) retornam `DurationSource.NOT_PROVIDED` → `hourlyRateReais = null`. |
| **P1 (negociação inDrive)** | [MultiCardListExtractor.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/MultiCardListExtractor.kt#L285-L288), [L490](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/MultiCardListExtractor.kt#L490), [L770-L777](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/MultiCardListExtractor.kt#L770-L777) | Usa `"oferecer sua tarifa"` (infinitivo); faltam `"procurando pedidos"`, `"estou aqui"`, `"comecar a viagem"`, `"viagem concluida"`, `"oferta enviada"`, `"voce ofereceu"`. | Textos reais PT-BR do **inDrive** são **`"Ofereça sua tarifa"`** e **`"Sugira sua tarifa"`**; `"Você ofereceu R$ X"` pode ser mal lido como nova oferta. |
| **P1 (CTAs / stacked entrega)** | [DeliverySingleCardExtractor.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/DeliverySingleCardExtractor.kt#L556-L563), [L597](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/DeliverySingleCardExtractor.kt#L597), [L604-L609](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/DeliverySingleCardExtractor.kt#L604-L609) | Faltam CTAs (`"pegar"`, `"quero esse"`, `"grab"`, `"aceito"`, `"pegar rota"`, `"gerar rota"`), headers (`"confira nova rota"`, `"valor da rota"`, `"rotas disponiveis"`, `"valor (est.)"`, `"pedido adicional"`), stacked (`"parada(s)"`, `"entrega combinada"`, `"varias entregas"`), origem `"pet shop"` e negativos reais (`"cheguei no local"`, `"cheguei na loja"`, `"keetabox"`, `"repasse semanal"`, `"ficar online"`/`"ficar offline"`). | Reduz recall em ofertas reais de iFood/Keeta e aumenta risco de falso positivo em telas ativas/financeiras. |
| **P2 (white-label multi-card)** | [MultiCardListExtractor.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/MultiCardListExtractor.kt#L590-L596), [L794-L808](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/MultiCardListExtractor.kt#L794-L808) | `WhiteLabelRideExtractor` força `.take(1)` + `SINGLE_CARD`. `parseCardDistance` não reconhece `"estimativa (cliente)"` / `"estimativa (viagem)"`. | **Fábrica 704** (`#listTripBidOffer` com `"Valor de referência:"` + `"Valor do Lance:"`) e **Lady Driver** (`item_offer` bundle `"3 viagens"`) não são tratados como lista / pacote multi-corrida. |
| **P2 (`triggerViewIds` / superfícies)** | [PlatformProfiles.kt](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/PlatformProfiles.kt#L19), [L186-L360](file:///c:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter/app/src/main/java/com/ligeirinho/filtrocorridas/platforms/PlatformProfiles.kt#L186-L360) | `triggerViewIds = emptyList()` em todos os 7 perfis. `IFOOD_PROFILE` (`:195`) e `KEETA_PROFILE` (`:258`) modelados só como `SINGLE_CARD`. | Os IDs verificados na Seção 2.2 podem acelerar gatilho em XML nativo (inDrive, Urbano Norte/Machine, Lady Driver, Keeta fallback), mantendo OCR obrigatório em Compose/WebView/Mach Pro. |

---

## 4. Hipótese / Ainda Requer Validação Real no Aparelho

1. **Árvore `AccessibilityNodeInfo` ao vivo:**
   - **iFood** (Compose + DexProtector): validar se `routeOfferFragmentContainer` e os textos semânticos (`Aceitar`, `Rejeitar`, `Valor da rota`, `X`) são expostos via `AccessibilityNodeInfo` em Android 12–16.
   - **Keeta** (nativo vs Mach Pro): validar se as ofertas reais no Brasil renderizam via `layout_new_waybill_container.xml` (preto `#000000`, expondo `tv_price`/`tv_distance`/`tv_action_button`) ou via Mach Pro `newWaybill`, e qual texto exato aparece em `tv_action_button` (`"Pegar (30)"` vs `"Aceitar (30)"` vs `"Quero esse"`).
   - **inDrive** (`DETECT_SCREEN_CAPTURE` + `HIDE_OVERLAY_WINDOWS`): confirmar se `registerScreenCaptureCallback` reage ao `AccessibilityService.takeScreenshot()` e se há uso futuro de `setHideOverlayWindows`.
   - **Fábrica 704** (Cordova WebView): confirmar se o WebView expõe nós de texto acessíveis ou depende 100% de OCR.
2. **Hierarquia visual real em cards com múltiplos `R$`:**
   - **iFood `+Entregas`:** altura relativa da fonte entre `"Valor da rota"` e `"Total do período"` / `"Ganhos do horário"`.
   - **Fábrica 704 `#listTripBidOffer`:** confirmar visualmente que `"Valor do Lance:"` (`h3`) vs `"Valor de referência:"` (`h4`) respeita a razão de altura `>= 1.25x`.
   - **Lady Driver `item_offer`:** confirmar se o pacote `"3 viagens"` mostra duração/distância individual ou agregada.
3. **Machine (`machine.global.drivers`):** caso algum motorista use um app white-label específico da Gaudium Machine diferente de Urbano Norte, coletar o nome exato do pacote no aparelho (`adb shell pm list packages`).
