# Raw APK Study — Passenger & White-Label Ride Platforms (Wave 2)

> **Scope:** Raw, verified inspection of the 5 Wave 2 passenger/white-label ride targets against Ligeirinho's read-only extractors (`MultiCardListExtractor.kt` — `InDriveExtractor` & `WhiteLabelRideExtractor`, `PlatformProfiles.kt`, `PlatformTextParsing.kt`). Zero production code edited; zero APKs/binaries inside the git repo.

## 0. Summary Matrix

| # | App | Exact `package=` | Status | Version (`code`) | SDK (`min / target / compile`) | UI Stack | `SYSTEM_ALERT_WINDOW` | `HIDE_OVERLAY_WINDOWS` / `DETECT_SCREEN_CAPTURE` |
|---|---|---|---|---|---|---|---|---|
| 1 | **inDrive** | `sinet.startup.inDriver` *(case-sensitive!)* | **Downloaded (XAPK)** | `5.197.0` (`2096`) | `32 / 36 / 37` | **Triple Stack:** Native XML (1,590 layouts, incl. `layout-land/driver_order_container*.xml`) + **Jetpack Compose** + **Flutter** (1,346 assets) | Yes | **BOTH declared in Manifest!** (`DETECT_SCREEN_CAPTURE` + `registerScreenCaptureCallback` in `classes4/9.dex`; `HIDE_OVERLAY_WINDOWS` static manifest decl, 0 `setHideOverlayWindows` DEX hits) |
| 2 | **Urbano Norte** | `br.com.urbanonorte.taxi.drivermachine` | **Downloaded (XAPK)** | `25.17` (`5166`) | `24 / 36 / 36` | **Pure Native Android XML** (`br.com.gaudium` / **Machine** framework; 0 `.so`, 0 Compose/Flutter/RN) | Yes | Neither (`FLAG_SECURE` only in AndroidX string table) |
| 3 | **Lady Driver** | `br.com.ladydriver.driver` | **Downloaded (standalone APK)** | `6.8.84` (`60884003`) | `27 / 35 / 35` | **Native Android XML** (obfuscated `res/*.xml` paths mapped via `aapt2`, `libsqlcipher.so`; 0 Compose/Flutter/RN) | Yes | Neither (`FLAG_SECURE` only in AndroidX string table) |
| 4 | **Machine** | `machine.global.drivers` | **404 Not Found (unindexed)** | N/A | N/A | **Proven same framework as Urbano Norte** — Gaudium Machine ships per-client packages (e.g., `br.com.urbanonorte.taxi.drivermachine`), with `https://machine.global` hardcoded in Urbano Norte's `classes.dex` | N/A | N/A |
| 5 | **Fábrica 704** | `br.com.fabrica704.fabrica704.driver` | **Downloaded (standalone APK)** | `1.58.7` (`15807`) | `22 / 32 / 32` | **Apache Cordova WebView** (`assets/www/index.html`, HTML/CSS/JS templates + `i18n/pt_br.json`, 72 native layouts incl. 60dp `overlay_layout.xml`) | Yes | Neither (`FLAG_SECURE` only in AndroidX string table) |

> **CRITICAL ARCHITECTURAL FINDING — White-label frameworks are NOT unified across all 4 regional apps:**
> - **Urbano Norte** = **Gaudium Machine** (`br/com/gaudium`, `https://machine.global`, pure native XML with full in-app + floating overlay acceptance + negotiation!).
> - **Lady Driver** = **Independent native Android XML** (`br.com.ladydriver.driver`, obfuscated resource paths, `libsqlcipher.so`, no negotiation/counter-offer).
> - **Fábrica 704** = **Apache Cordova WebView** (`assets/www/`, HTML/JS offer card + multi-offer bid list, **zero native XML offer View IDs**!).
> - Therefore `Urbano Norte` and `Machine` share layouts/IDs; `Lady Driver` and `Fábrica 704` each have completely distinct stacks and layouts.

---

## 1. Download Provenance & Integrity (All Outside Repo)

Root directory: `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\rides\`

| Target | Mirror Used | Local File(s) | Bytes | SHA-256 |
|---|---|---|---|---|
| **inDrive** | `https://d.apkpure.net/b/XAPK/sinet.startup.inDriver?version=latest` (`d.apkpure.com` -> HTTP 403, abandoned) | `indrive.xapk` | `231,982,206` | `DDE385E1720325E8E1D810C2DF3BDC28461BC6043011A3A68AE66D571F385FB5` |
| └ base APK | extracted `indrive_ext\` | `sinet.startup.inDriver.apk` | `159,556,169` | `5FB16D26EFB218282A96B1EEB5C755A9EFFC9BB5B4AB2452F62BE018D310E32D` |
| └ split ABI | extracted `indrive_ext\` | `config.arm64_v8a.apk` | `64,849,701` | `3FF5B56D57AE736F14EDCF279E04C366ED06E1331283BAA94435F96171EF86C6` |
| └ split density | extracted `indrive_ext\` | `config.xxhdpi.apk` | `7,541,957` | `24F978E66E04F2ECCA77183D4523A8938F08921B9935511F33E324E18CD6DEAC` |
| **Urbano Norte** | `https://d.apkpure.net/b/XAPK/br.com.urbanonorte.taxi.drivermachine?version=latest` (`d.apkpure.com` -> 403) | `urbano_norte.xapk` | `28,414,662` | `85CC2E8C1B81CD8DF8F3409127CBAA56136DB3905C9DFB69EFDC033176F8F62E` |
| └ base APK | extracted `urbano_norte_ext\` | `br.com.urbanonorte.taxi.drivermachine.apk` | `26,789,889` | `0A1299A399E7726C8C15B5E6671A36093BED4857CF833BC1CDAE3D1FA36F63C3` |
| └ split density | extracted `urbano_norte_ext\` | `config.xhdpi.apk` | `1,434,649` | `DBDA24C5FD1681BB3022F39083767782E05D8C6115E797E2296833873FFF0C72` |
| **Lady Driver** | `https://d.apkpure.net/b/XAPK/br.com.ladydriver.driver?version=latest` *(served standalone APK; renamed `.xapk` -> `.apk`)* | `lady_driver.apk` | `25,140,871` | `2FF228EF3C43C32EB9075DC6EE6B872703A26503BE8820C51B21AF8EDB6A623B` |
| **Fábrica 704** | `https://d.apkpure.net/b/XAPK/br.com.fabrica704.fabrica704.driver?version=latest` *(served standalone APK; renamed `.xapk` -> `.apk`)* | `fabrica_704.apk` | `17,201,662` | `74DA2195511F32FC7CC2C627A7CF445BCCD8922AEB70833B652892F447C338C5` |
| **Machine** | `d.apkpure.net/b/{XAPK,APK}/machine.global.drivers?version=latest` -> **404**; `d.apkpure.com` -> **403** (abandoned); Aptoide API -> **404** | N/A | N/A | Not published as universal APK |

> **Case-sensitivity check for inDrive:** Aptoide API returned **404** for lowercase `sinet.startup.indriver` and **200** (older `3.42.0 / 423`) for exact-case `sinet.startup.inDriver`. The downloaded XAPK's `aapt.exe dump badging` confirms exact `package='sinet.startup.inDriver'`.

> **No-CAPTCHA / No-Bypass compliance:** `d.apkpure.com` returned HTTP 403 and was abandoned immediately without retries or bypasses.

---

## 2. inDrive (`sinet.startup.inDriver` v5.197.0 / `2096`)

### 2.1 Badging, Permissions & Stack
- `package`: `sinet.startup.inDriver` | `versionName`: `5.197.0` | `versionCode`: `2096`
- `minSdkVersion`: `32` | `targetSdkVersion`: `36` | `compileSdkVersion`: `37` (`platformBuildVersionName='17'`)
- `launchable-activity`: `sinet.startup.inDriver.ui.splash.SplashActivity`
- `application-label-pt-BR`: `inDrive`
- Scale: `9,116` ZIP entries, `14` DEX files (`classes.dex`..`classes14.dex`), `1,590` `res/layout*.xml` (`1,533` base + `57` qualified), `1,901` `assets/` (`1,346` `flutter_assets/`), `5,961` IDs, `6,698` PT-BR strings.
- **PT locales present:** `pt`, `pt-night`, `pt-rBR`, `pt-rPT`, `pt-sw412dp`, `pt-sw720dp`.
- **Notable permissions (58 total):**
  - `android.permission.SYSTEM_ALERT_WINDOW`
  - `android.permission.DETECT_SCREEN_CAPTURE` *(also `registerScreenCaptureCallback` in `classes4.dex`, `classes9.dex`; string `"DETECT_SCREEN_CAPTURE permission is not granted"` in `classes9.dex`)*
  - `android.permission.HIDE_OVERLAY_WINDOWS` *(declared in `AndroidManifest.xml`; **zero** `setHideOverlayWindows` string hits across all 14 DEX files)*
  - `FLAG_SECURE` in `classes9.dex`: `"BaseSRScreenshotLogCapture: screen is FLAG_SECURE, skipping bitmap capture."` (Instabug/Sentry/Sumsub session replay check, libs present in `classes9.dex`).
  - `POST_NOTIFICATIONS`, `POST_PROMOTED_NOTIFICATIONS`, `FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_SPECIAL_USE`, `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_PHONE_CALL`, `FOREGROUND_SERVICE_MICROPHONE`, `ACCESS_BACKGROUND_LOCATION`.
- **UI Stack:** Triple stack:
  1. **Native Android XML** (primary city driver feed, order cards, actions, rebid bar) — **explicit landscape variants exist:** `res/layout-land/driver_order_container.xml`, `_done.xml`, `_error.xml`, `_load.xml`.
  2. **Jetpack Compose** (`androidx/compose/` in 11 DEX files; e.g., `widgets_compose_view` inside `driver_feed_fragment.xml` and `driver_payment_method_settings_item_compose.xml`).
  3. **Flutter** (`io/flutter/` in 8 DEX files; `1,346` `flutter_assets/`, `oymyakon_atoms` design system icons incl. `autobid_driver`, `quickbid`, `surge_up`, `surge_down`, `order_placed`, `order_canceled`).

### 2.2 Offer-List & Offer-Card XML Layouts / Exact View IDs (`sinet.startup.inDriver:id/...`)
- **Feed Container (`res/layout/driver_feed_fragment.xml` + `driver_feed_main.xml`):**
  - `widgets_compose_view`, `orders_fragment_container`, `feed_swipe_refresh`
  - `orders_main_radar_loader`, `orders_main_swiperefreshlayout`, **`orders_main_recyclerview_orders`**, `multibid_widget_content`, `orders_main_container_button_show_new_orders`, `rebid_view`, `demand_map_banner_content`, `secret_request_button`
- **Multi-Offer List Card (`res/layout/driver_orders_item_order.xml`):**
  - `item_order_container`, `multibid_animation_background`, `item_order_textview_header`, `item_order_userinfoview`, `item_order_textview_posted_time_ago`, `item_order_container_info`, `item_order_imageview_dots`, `item_order_options`, `multibid_button_container`, `item_order_create_bid_progress_button`
- **List Card Info (`res/layout/driver_orders_item_order_info.xml`):**
  - `order_info_first_bid_label`, `item_order_surge_header_container`, `couriers_order_distance_info`
  - `order_info_textview_from_address`, `order_info_textview_to_addresses`
  - **`order_info_textview_price`**, **`order_info_textview_price_per_km`**, **`order_info_textview_distance`**
  - `order_info_flexbox_description`, `order_info_textview_description`
- **List Card Options (`res/layout/driver_orders_item_order_options.xml`):**
  - `item_order_options_container_hide` (`"Ocultar"`), `item_order_options_container_complain`, `item_order_options_container_map`
- **Expanded Single Offer / Negotiation Card (`res/layout/driver_order_container_done.xml`, `driver_order_info.xml`, `driver_common_order_info.xml`, `driver_common_order_info_stage1_header.xml`):**
  - `driver_order_warning_info_banner`, `order_container_info`, `order_progressbar`, `multibid_button_container`, `driver_order_actions_stub_0`, `driver_order_actions_stub_1`
  - `info_bids_offer_content`, `item_order_surge_header_container`, **`info_textview_pickup`**, **`info_recyclerview_extra_stops`** (`driver_common_item_extra_stop_address.xml` -> `address_textview_point`), **`info_textview_destination`**
  - **`info_textview_price`**, **`order_info_textview_price_per_km`**, **`order_info_textview_distance`**, **`info_label_toll`**, **`info_textview_toll`**, `info_textview_description`
  - Stage 1 Header: `info_bids_count`, `offer_sent_badge_container`, `info_textview_stage_price_per_km`, `order_info_stage_textview_distance`, `info_textview_stage_price_view`, **`surge_container`**, **`info_textview_surge_ratio`**, `lock_blocked_icon`, `order_info_header_tags`
- **Negotiation / Action Buttons (`driver_order_actions_stub_content_stage_{0,1}.xml`):**
  - Stage 0: `driver_order_textview_expired_bid_offer_stage_0`, **`order_button_accept_price_stage_0`**, **`order_button_offer_your_fare_stage_0`**, `order_textview_offer_price`, **`order_container_prices`** *(quick-bid row)*, `order_button_close_stage_0`
  - Stage 1: `driver_order_textview_expired_bid_offer_stage_1`, `order_accepted_flipper`, **`order_button_accept_price_stage_1`**, `order_button_show_bids`, `order_container_prices`, `order_button_close_stage_1`
- **Rebid Bar (`res/layout/driver_feed_rebid.xml` + `driver_feed_rebid_button.xml`):**
  - `rebid_progressbar`, `rebid_button_close`, `rebid_textview_title`, `rebid_textview_subtitle`, **`rebid_scrollablerebidbuttonsview_price_buttons`**, **`button_button_rebid`**, `button_badgeview_liked`
- **Passenger Row (`res/layout/driver_common_item_user.xml`):**
  - `driver_common_textview_name` (`maxLines=1`), `driver_common_textview_rank` (`maxLines=1`), `driver_common_container_rating`, **`driver_common_textview_rating`**, `driver_common_textview_rating_rides_done` (`maxLines=1`)
- **Searching / Radar (`res/layout/driver_feed_searching_ride.xml`):**
  - `searching_ride_text`, `driver_radar_view`

### 2.3 Exact PT-BR Strings (`sinet.startup.inDriver`)
- **Actions / Bid:** `city_common_accept = "Aceitar"`, `city_common_decline = "Recusar"`, `city_common_hide = "Ocultar"`, `city_contractor_order_accept_for_price = "Aceitar por {price}"`, **`city_common_offer_your_fare = "Ofereça sua tarifa"`**, **`city_contractor_offer_tittle = "Sugira sua tarifa"`**, `city_contractor_offer_button_tittle = "Oferecer"`, `city_contractor_order_you_offered_price = "Você ofereceu {price}"`, `city_contractor_multibid_offer_sent = "Oferta enviada"`, `city_contractor_multibid_bids_count = "Ofertas enviadas: %1$s"`, `city_contractor_offer_min_fare_field_validation = "Tarifa mínima: %1s"`, `city_contractor_offer_max_fare_field_validation = "Tarifa máxima: %1s"`
- **Stops / Bonus / Surge / Toll / Per-km:** `city_common_extra_stop = "Parada extra"`, `city_contractor_orders_bonuses_header = "Valor adicional"`, `city_contractor_payment_taximeter_price_plus_tip = "Você receberá: {price} + gorjeta de {tip}"`, `city_contractor_toll_fee_description = "Pedágio:"`, `city_contractor_toll_road_dialog_sum_description = "A tarifa inclui o pedágio"`, `city_contractor_surge_marketplace_price = "Preço de mercado"`, `intercity_merge_driver_order_card_price_per_kilometer = "%1$s/km"`, `city_contractor_order_bids_offers_no = "Nenhuma oferta ainda"`, `city_contractor_order_bids_offers_less = "em %d ofertas"`
- **Loading / Idle / Negative:** **`city_contractor_orders_searching_orders = "Procurando pedidos…"`**, **`city_contractor_orders_no_orders = "Carregando pedidos de viagem…"`**, `city_contractor_location_order_search = "Carregando pedidos de viagem…"`, `city_contractor_page_tab_earnings = "Meus ganhos"`, `city_contractor_page_wallet = "Carteira"`, `city_contractor_feed_widget_balance = "Saldo"`, `city_contractor_history_list_title = "Histórico de pedidos"`, **`city_contractor_ride_contractor_arrived = "Estou aqui"`**, `city_contractor_ride_finish_ride = "Viagem concluída"`, `intercity_driver_order_start_ride = "Começar a viagem"`, `city_contractor_common_online = "Online"`, `city_contractor_common_offline = "Offline"`, `city_contractor_ts_banner_empty_balance_title = "Seu saldo está vazio"`, `city_contractor_ts_banner_low_balance_title = "Seu saldo está baixo"`, `city_contractor_online_verification_entry_point_passmode = "Ir para o modo passageiro"`

---

## 3. Urbano Norte (`br.com.urbanonorte.taxi.drivermachine` v25.17 / `5166`) — **Gaudium Machine White-Label**

### 3.1 Badging, Permissions & Stack
- `package`: `br.com.urbanonorte.taxi.drivermachine` | `versionName`: `25.17` | `versionCode`: `5166`
- `minSdkVersion`: `24` | `targetSdkVersion`: `36` | `compileSdkVersion`: `36`
- `application-label-pt-BR`: `Urbano Norte - Motorista`
- Scale: `3,622` ZIP entries, `4` DEX files, `380` `res/layout*.xml` (`366` base + `14` qualified — zero `sw600dp`/`layout-land` offer overrides), `545` `assets/`, `0` `.so` libraries, `2,307` IDs, `1,836` PT strings (`pt`, `pt-rBR`, `pt-rPT`).
- **Framework proof:** `br/com/gaudium` in `classes.dex` & `classes2.dex`, plus literal **`https://machine.global`** in `classes.dex`!
- **Permissions (30 total):** `SYSTEM_ALERT_WINDOW`, `POST_NOTIFICATIONS`, `ACCESS_BACKGROUND_LOCATION`, `FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_DATA_SYNC`. Zero `HIDE_OVERLAY_WINDOWS` / `DETECT_SCREEN_CAPTURE`.
- **UI Stack:** 100% Pure Native Android XML (mixed `dp` and `sp` font sizes: e.g. `txtNovaSolicitacaoLabel` `25dp`, `btnAceitar` `18dp`, `txtTemporizadorArrastavel` `18dp`).

### 3.2 Offer Layouts & Exact View IDs (`br.com.urbanonorte.taxi.drivermachine:id/...`)
- **Primary In-App Offer Card (`res/layout/aceite_reduzido.xml`):**
  - `txtNumeroOS` (`12sp`), `btnRecusar` (`18sp`), `txtSolicitacaoAgendada` (`20sp`), `txtSolicitacaoReservada` (`20sp`), `txtNovaSolicitacaoLabel` (`25dp`)
  - **`txtValorGanho` (`32sp`)**, **`txtValorKmAceitarCorrida` (`16sp` — native R$/km!)**, **`txtTaxaDeslocamento` (`20sp`)**
  - **`txtBonusDeslocamento` (`16sp`)**, **`txtEstimativaKmPassageiro` (`16sp`)**, **`txtAvaliacaoMedia` (`16sp`)**, **`txtFatorDinamica` (`16sp`)**, **`txtEstimativaKm` (`16sp`)**, **`txtParadas` (`16sp`)**, `txtPriorizandoDestino` (`16sp`), `rvRota`, `rvTags`, `txtObservacao` (`16sp`, `maxLines=2`)
  - Two accept modes: swipe (`seekAceite`, `laySeekAceitar`, `laySeekRejeitar`, `txtTemporizadorArrastavel` `16sp`) OR click (`btnAceitar` `18dp`) + `incNegociacaoAceite`
- **Floating Overlay Offer Card (`res/layout/aceite_service.xml`):**
  - Same metric family at larger overlay sizing: **`txtValorGanho` (`40sp`)**, **`txtValorKm` (`25sp`)**, `txtTaxaDeslocamento` (`20sp`), `txtBonusDeslocamento`/`txtEstimativaKmPassageiro`/`txtAvaliacaoMedia`/`txtFatorDinamica`/`txtEstimativaKm`/`txtParadas` (all `22sp`!), `txtObservacao` (`18sp`, `maxLines=2`), `btnAceitar` (`25sp`), `btnRejeitar`, `seekAceite`, `incNegociacaoFlutuante`
- **Legacy/Full Offer Card (`res/layout/aceitar_corrida.xml`) & Fragment (`aceite_fragment.xml`):**
  - `txtPagamento` (`16sp`), `txtValorGanho` (`32sp`), `txtValorKmAceitarCorrida` (`16sp`), `txtTaxaDeslocamento` (`16sp`), `rvRota`, `btnAceitar` (`18sp`), `btnRecusar` (`18sp`), `btnReservar` (`18sp`)
- **Route Stop Rows (`list_rota_floating_aceite_row.xml`, `list_rota_row.xml`):**
  - `txtTitulo`, `txtDistancia`, `txtTempo`, `txtEndereco` (`18sp`/`19sp`), `txtNumPedido` *(supports delivery mode too!)*
- **Inline Negotiation / Counter-Offer (`negociacao_botoes_oferta.xml` + `dialog_negociacao_oferta_customizada.xml`):**
  - **`btnNegociacaoAceitar` (`18dp`)**, **`btnNegociacaoOpcao1/2/3`** *(3 quick-bid buttons!)*, `btnNegociacaoCustomizada`, `txtNegociacaoAguardando`, `btnNegociacaoIndisponivel`, `btnNegociacaoNovaOferta`
  - Custom offer dialog: `txtOfertaTitulo`, `txtOfertaMinima`, `btnOfertaMenos`, `txtOfertaMoeda`, `edtOfertaValor` (hint `"00,00"`), `btnOfertaMais`, `btnOfertaConfirmar`, `btnOfertaCancelar`

### 3.3 Exact PT-BR Strings (Urbano Norte / Machine)
- **Offer / Actions:** `nova_solicitacao = "Nova Solicitação"`, `aceitar = "Accept"` *(default EN)* / **`"Aceitar"`** *(pt)*, `aceitar_corrida = "Aceitar corrida"`, `aceitar_corrida_tempo = "Aceitar corrida (%1$s)"`, **`arrasteAceitar = "Arraste para aceitar"`**, **`arrasteRejeitar = "Arraste para rejeitar"`**, `recusar = "Recusar"`, `rejeitar = "Rejeitar"`, `entrega_aceitar_corrida = "Aceitar entrega"`
- **Negotiation:** **`negociacao_aceitar_por = "Aceitar por %1$s"`**, `negociacao_aceitar_oferta = "Aceitar oferta"`, `negociacao_sua_oferta = "Faça sua oferta"`, `negociacao_confirmar_oferta = "Confirmar oferta"`, `negociacao_oferta_minima = "A oferta mínima é %1$s"`, `negociacao_oferta_maxima = "A oferta máxima é %1$s"`, `negociacao_decremento = "- %1$s"`, `negociacao_incremento = "+ %1$s"`, `negociacao_aguardando_confirmacao = "Aguardando confirmação do passageiro…"`, `negociacao_nova_oferta = "Fazer outra oferta"`
- **Metrics:** `valor_km = "%1$s por km"`, `ganho_km = "Ganho por km"`, `ganho_pelo_deslocamento = "+%1$s de deslocamento"`, `rubrica_bonus_deslocamento = "Bônus pelo deslocamento"`, `tag_bonus_deslocamento = "%1$s incluído"`, `tarifa_dinamica = "Tarifa dinâmica"`, `tarifa_dinamica_valor = "Tarifa dinâmica: %1$sx"`, `dinamica_observacao = "Dinâmica: %1$sx"`, `estimativa_km_valor = "Estimativa KM: %1$s km"`, `parada = "+%1$d parada"`, `paradas = "+%1$d paradas"`, `dinheiro = "Dinheiro"`, `cartaoApp = "Cartão no app"`, `cartaoCredito = "Cartão de crédito"`, `pix = "Pix"`, `sem_avaliacao = "Sem avaliação"`
- **Idle / Negative:** `nenhumaCorridaNoMomento = "Nenhuma corrida no momento..."`, `mudeStatusLivre = "Para ser notificado de corridas, mude seu status para livre"`, `ocupado = "Ocupado"`, `livre = "Livre"`, `carregando_aceite = "Aceitando corrida..."`, `carregando_estimativa_corrida = "Calculando estimativa..."`, `saldo = "Saldo"`, `ganhos = "Ganhos"`, `historicoCorridas = "Histórico de corridas"`, `extrato = "Extrato"`, `corrida_em_andamento = "Em andamento"`, `motorista_a_caminho = "Você está indo até o passageiro?"`, `finalizarCorrida = "Finalizar corrida"`, `solicitacao_indisponivel_titulo = "Solicitação indisponível"`, `negociacao_indisponivel_aviso = "A solicitação não está mais disponível"`

---

## 4. Lady Driver (`br.com.ladydriver.driver` v6.8.84 / `60884003`)

### 4.1 Badging, Permissions & Stack
- `package`: `br.com.ladydriver.driver` | `versionName`: `6.8.84` | `versionCode`: `60884003`
- `minSdkVersion`: `27` | `targetSdkVersion`: `35` | `compileSdkVersion`: `35`
- `launchable-activity`: `br.com.ladydriver.driver.presentation.ui.splash.SplashActivity`
- `application-label-pt-BR`: `Lady Motorista`
- Scale: `1,565` ZIP entries, `3` DEX files, `289` layouts (obfuscated ZIP filenames like `res/C2.xml`, cleanly mapped via `aapt2 dump resources`), `2` assets, `4` `.so` (`libsqlcipher.so` per ABI).
- **Permissions (47 total):** `SYSTEM_ALERT_WINDOW`, `POST_NOTIFICATIONS`, `ACCESS_BACKGROUND_LOCATION`, `FOREGROUND_SERVICE_LOCATION`. Zero `HIDE_OVERLAY_WINDOWS` / `DETECT_SCREEN_CAPTURE`.
- **UI Stack:** Native Android XML + SQLCipher. **No negotiation/counter-offer.**

### 4.2 Offer Layouts & Exact View IDs (`br.com.ladydriver.driver:id/...`)
- **Single Offer Card (`activity_ride_request` -> `res/C2.xml`):**
  - `tvTitle` (`"Solicitação de corrida"`), `ivBack` *(no dedicated decline button!)*, `tvPassengerName`, `tvRating`
  - **`tvRideValue` (`30dp` — fixed dp, ignores font scaling!)**
  - `tvOriginTitle` (`"Origem"`), `tvOrigin`, `tvRidePaxSummary`, `tvRideSummary`
  - `tvDestinationTitle` (`"Destino"`), `tvDestination`
  - **`tvLadyNamica` (`"Dinâmico"`)**, `cvMultiplier`, **`tvMultiplier`**
  - **`btAccept` (`"Aceitar"`)**, `tvCountdown`
- **Non-Upfront Fallback Card (`activity_serverless_ride_request` -> `res/KI.xml`):**
  - Same IDs **WITHOUT `tvRideValue`, `tvRidePaxSummary`, `tvRideSummary`**!
- **Scheduled Offers Bundle List (`fragment_offer_driver` -> `res/QJ.xml` + `item_offer` -> `res/Xf.xml`):**
  - `winUpTextView` (`"Ganhe até R$200,00"`), `winUpValueTextView` (`50sp`), `schedulingAvailableTextView` (`"Confira os agendamento disponíveis"`)
  - Item: `offerCardView`, `day` (`"20 jan"`), `origin` (`12sp`), `hours` (`"16:20"`), `destination` (`12sp`), **`valueOffer` (`40sp`, hardcoded sample `"R$160,00"` — no space after `R$`!)**, **`scheduleCount` (`"3 viagens"` — BUNDLE, not single ride!)**, **`multiplierCount` (`15sp`, `"1.4X"`)**, `driverCount` (`10sp`, `"3 motoristas estão visualizando"`)
- **Idle Map (`fragment_map` -> `res/3a.xml`):** `rgStatus`, `rbOffline` (`"Offline"`), `rbOnline` (`"Online"`), `schedulingAvailableFragment`, `btnPendencies`, `txtApprovalProcess`
- **Overlay Icon (`layout_overlay_icon` -> `res/RN.xml`):** `ivOverlayIcon` only (floating launcher bubble).

### 4.3 Exact PT-BR Strings (Lady Driver)
- `lbl_ride_request = "Solicitação de corrida"`, `lbl_accept = "Aceitar"`, `call_notification_decline_action = "Recusar"`, `lbl_origin = "Origem"`, `lbl_destination = "Destino"`, `lbl_distance = "Distância"`, `lbl_distance_to_passenger = "Deslocamento até o embarque"`, `lbl_ride_charging_multiplier_title = "Dinâmico"`, `lbl_kilometers = "%.2f km"`, `lbl_enqueued_ride_requested = "Esta corrida vai iniciar automaticamente quando a corrida atual finalizar."`
- Idle / Negative: `lbl_online = "Online"`, `lbl_offline = "Offline"`, `lbl_account_balance = "Saldo da conta"`, `lbl_available_balance = "Saldo Disponível"`, `lbl_earning = "Ganhos"`, `lbl_earning_history = "Ganhos de Viagens"`, `msg_no_ride_in_history = "Nenhuma corrida no histórico"`, `dialog_finish_ride_title = "Finalizar corrida"`, `dialog_cancel_ride_message = "Deseja cancelar a corrida?"`, `error_accept_ride_title = "Esta corrida está indisponivel"`, `msg_new_offer = "Olá lady, chegaram novas ofertas de agendamento."`

---

## 5. Fábrica 704 (`br.com.fabrica704.fabrica704.driver` v1.58.7 / `15807`)

### 5.1 Badging, Permissions & Stack
- `package`: `br.com.fabrica704.fabrica704.driver` | `versionName`: `1.58.7` | `versionCode`: `15807`
- `minSdkVersion`: `22` | `targetSdkVersion`: `32` | `compileSdkVersion`: `32`
- `launchable-activity`: `br.com.fabrica704.fabrica704.driver.MainActivity`
- `application-label-pt-BR`: `Fábrica704 - Motorista`
- Scale: `1,319` ZIP entries, `2` DEX files, `72` native layouts (`63` base + `9` qualified; zero `layout-land`/`sw600dp` offer overrides), `702` `assets/`, `7` `.so` (`libtbxml.so`).
- **Permissions (40 total):** `SYSTEM_ALERT_WINDOW`, `POST_NOTIFICATIONS`, `ACCESS_BACKGROUND_LOCATION`, `FOREGROUND_SERVICE`. Zero `HIDE_OVERLAY_WINDOWS` / `DETECT_SCREEN_CAPTURE`.
- **UI Stack:** **Apache Cordova WebView** (`assets/www/index.html`, `cordova.js`, `assets/www/i18n/pt_br.json`, HTML/CSS/JS modules). Native `res/layout/overlay_layout.xml` is only a `60dp x 60dp` floating `CircleImageView` launcher bubble (zero native XML offer View IDs — **OCR is mandatory**!).

### 5.2 Exact WebView Offer Templates & DOM IDs (Extracted Directly from `assets/www/`)
- **Single Offer Card (`assets/www/views/driver/call.html` + `tripQuestion.js` + `call.css`):**
  - Full-screen flex overlay (`.container-hush.active`, `height: 100%; width: 100%`, responsive `vw` labels)
  - `#clientName`, `#ratingCustomer` (`" -- "` when hidden!), `#tripType`, `#closeContainerHush` (`close`)
  - **`#priceTrip`**, **`#bonusTrip`** (`"+ R$ X,XX (Bônus)"`), `#formPayment`, **`#haveReturn`** (`"Viagem com Retorno"`)
  - `#addressOrigin`, `#riskAreaOrigin`, **`#estimatedStartTrip`** (`"<dist> / <time>"`)
  - `#tripWayPoints`, `#numberOfWayPoints` (`"+ N paradas"`, **hidden when `tripWayPoints.length === 1`!**)
  - `#addressDestination` (`"Sem informação de destino"` when hidden!), `#riskAreaDestination`, **`#estimatedEndTrip`** (`"${distance}km / ${estimatedTripTime}min"`)
  - `#toll` (`"Pedágio: N"`), `#multiplierValueDynamic` (`"${multiplierDynamic}x"`), `#tripPriceDynamic`
  - **`.progress-time-to-accept`**, **`#btn-accept-trip` (`"ACEITAR"`)**
- **Multi-Offer Bid List (`assets/www/views/offer/index.html` + `modulos/offer/index.js`):**
  - **`#listTripBidOffer`** (`li.item-trip-bid-offer`):
    - **TWO prices vertically when `oldPrice` exists:** `"Valor de referência:"` (`h4`, `oldPrice`) + **`"Valor do Lance:"`** (`h3`, `trip.price`)!
    - `"Nome:"`, `star` + `rating`
    - **`"Estimativa (Cliente):"`** (`${dist}km/${dur}min` — **NO spaces!**)
    - **`"Estimativa (Viagem):"`** (`${dist}km/${dur}min` — **NO spaces!**)
    - `"Tipo:"`, `"Inicio:"` (`"Imediato"` or date/time), `"Pagamento:"`
    - Buttons: `"Recusar"` (`.cancel-trip-bid-value`), **`"Dar lance"`** (`.offer-trip-bid-value`), **`"Aceitar"`** (`.accept-trip-bid-value`)
  - Bid modal (`.price-offer-modal`): `#decreaseOfferValue` (`-`), `#priceOfferTrip`, `#increaseOfferValue` (`+`), `#suggestedValues` (**+10% / +20% / +30% rendered WITHOUT `R$`**!), `#btnConfirmValueOffer` (`"Confirmar"`).

### 5.3 Exact PT-BR Strings (`assets/www/i18n/pt_br.json`)
- `call.trip-title = "ACEITAR"`, `call.stopping-point = "parada"`, `call.stopping-points = "paradas"`, `call.toll = "Pedágio"`, `call.confirm-trip = "Confirmando corrida..."`, `call.no-destination-info = "Sem informação de destino"`, `call.have-return-trip = "Viagem com Retorno"`
- `trip-bid.title = "Ofertas"`, `trip-bid.button-accept = "Aceitar"`, `trip-bid.button-bid = "Dar lance"`, `trip-bid.cancel-bid = "Recusar"`, `trip-bid.button-confirm = "Confirmar"`, `trip-bid.p-request-bid = "Oferta enviada"`, `trip-bid.label-distance-to-customer = "Estimativa (Cliente):"`, `trip-bid.label-distance-to-destination = "Estimativa (Viagem):"`, `trip-bid.reference-value = "Valor de referência:"`, `trip-bid.bid-value = "Valor do Lance:"`, `trip-bid.start-now = "Imediato"`
- Idle / Negative: `home.text-trip-toggle-online = "Você está online."`, `home.text-trip-toggle-offline = "Você está offline."`, `home.li-calls = "CHAMADAS: "`, `home.li-rejected = "REJEITADAS: "`, `home.li-canceled = "CANCELADAS: "`, `trip.message-status-trip-boarding = "Iniciar corrida"`, `trip.message-status-trip-in-progress = "Finalizar corrida"`, `trip.success-finish-trip = "Corrida finalizada"`, `trip.message-cancel-trip = "Viagem cancelada"`, `trip.text-info-refused-trip = "Voce recusou a viagem"`

---

## 6. Comparison vs Ligeirinho (`MultiCardListExtractor.kt`, `PlatformProfiles.kt`, `PlatformTextParsing.kt`)

### High-Priority Gaps Found (Read-Only Assessment — Zero Code Modified)
1. **inDrive `HIDE_OVERLAY_WINDOWS` + `DETECT_SCREEN_CAPTURE` (NEW in v5.197.0):**
   - Ligeirinho does not currently document or monitor these permissions on `sinet.startup.inDriver`. Even though `HIDE_OVERLAY_WINDOWS` has no `setHideOverlayWindows` DEX call yet, `DETECT_SCREEN_CAPTURE` + `registerScreenCaptureCallback` ARE active (`classes4/9.dex`), and inDrive can hide non-system overlays if it opts in later.
2. **inDrive Portuguese Imperative & Loading Markers (`MultiCardListExtractor.kt`):**
   - `NEGOTIATION_HEADER_MARKERS` checks `"oferecer sua tarifa"` (infinitive), **missing inDrive's actual PT-BR strings `"ofereca sua tarifa"` (`"Ofereça sua tarifa"`) and `"sugira sua tarifa"` (`"Sugira sua tarifa"`)**!
   - `INDRIVE_LOADING_MARKERS` misses **`"procurando pedidos"`** (`city_contractor_orders_searching_orders = "Procurando pedidos…"`).
   - `INDRIVE_HARD_NEGATIVE_MARKERS` checks `"cheguei ao local"` / `"iniciar corrida"` / `"finalizar corrida"`, missing `"estou aqui"` / `"comecar a viagem"` / `"viagem concluida"` / `"oferta enviada"` / `"voce ofereceu"` (note `"voce ofereceu R$ X"` could be misread as a new passenger offer!).
3. **inDrive Native `order_info_textview_price_per_km` & `PlatformProfiles.kt` `triggerViewIds`:**
   - All 5 profiles in `PlatformProfiles.kt` currently have `triggerViewIds = emptyList()`.
   - Strong verified candidates:
     - **inDrive:** `orders_main_recyclerview_orders`, `item_order_container`, `order_info_textview_price`, `order_button_accept_price_stage_0`, `order_button_offer_your_fare_stage_0`, `driver_feed_rebid`
     - **Urbano Norte / Machine:** `aceite_reduzido` IDs (`txtValorGanho`, `btnAceitar`, `seekAceite`, `btnNegociacaoAceitar`) & `aceite_service` floating overlay IDs (`txtValorGanho`, `txtValorKm`, `btnAceitar`)
     - **Lady Driver:** `tvRideValue`, `btAccept`, `tvCountdown`, `offerCardView`, `valueOffer`
     - **Fábrica 704:** Cordova WebView — **no native offer View IDs** (`overlay_layout.xml` is only a 60dp bubble).
4. **Fábrica 704 & `PlatformTextParsing.kt` Distance/Duration Format Gap:**
   - Fábrica 704 renders **`"12km/25min"`** (bid list) and **`"12km / 25min"`** (`call.html`), and labels legs as **`"Estimativa (Cliente):"`** / **`"Estimativa (Viagem):"`**.
   - `PlatformTextParsing.offerDuration` only matches `timeOnly` when alone on a line or accompanied by `totalTime` keywords (`"total"`, `"eta"`, etc.), so **`"12km / 25min"` and `"12km/25min"` return `DurationSource.NOT_PROVIDED`**!
   - `InDriveExtractor.parseCardDistance` does not match `"estimativa (cliente)"` as pickup leg.
5. **Fábrica 704 Dual-Price Bid Card & `WhiteLabelRideExtractor` Single-Card Truncation:**
   - `WhiteLabelRideExtractor` always takes `.take(1)` and forces `SINGLE_CARD`. Both **Fábrica 704** (`#listTripBidOffer`) and **Lady Driver** (`fragment_offer_driver` -> `item_offer` scheduled bundles!) can display **multi-card lists**.
   - On **Lady Driver's `item_offer`**, `"R$160,00"` + `"3 viagens"` represents a **multi-ride scheduled bundle**, NOT a single ride!
   - On **Fábrica 704's bid card**, `"Valor de referência:"` (`oldPrice`) and `"Valor do Lance:"` (`trip.price`) appear together, and suggested quick-bid buttons (`+10%/+20%/+30%`) omit `"R$"`.
6. **Urbano Norte (Machine) Rich Native Metrics & Negotiation:**
   - `WhiteLabelRideExtractor` delegates to `InDriveExtractor` — good for negotiation! However, `INDRIVE_HARD_NEGATIVE_MARKERS` / `positiveMarkers` should be aware of `"arraste para aceitar"`, `"arraste para rejeitar"`, `"faca sua oferta"`, `"bonus pelo deslocamento"`, `"n/a"` / `"sem avaliacao"`, `"nenhuma corrida no momento"`, and `"mude seu status para livre"`.
   - `PlatformTextParsing.CURRENCY_REGEX` correctly excludes `R$ X,XX/km`, so Urbano Norte's native `txtValorKmAceitarCorrida` (`"R$ 2,10 por km"` — note **`"por km"`** without `/`!) needs checking! **WHOA — catch:** `UNIT_RATE_REGEX` only checks `/\s*(?:km|h|hora|min)\b`, NOT **`\bpor\s+km\b`**, so Urbano Norte's `"R$ 2,10 por km"` (`valor_km = "%1$s por km"`) **WOULD match `CURRENCY_REGEX` as a price candidate**!
7. **Landscape Layout Note:**
   - Only **inDrive** has explicit `res/layout-land/driver_order_container*.xml` overrides. Urbano Norte, Lady Driver, and Fábrica 704 have zero `sw600dp`/`layout-land` offer layouts.

## 7. Notes for `apk-verifier`
- Raw helper scripts & extracted dumps live exclusively in `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\rides\analysis\{indrive,urbano_norte,lady_driver,fabrica_704}\`.
- Zero edits to `app/src/`; only `reports/APK_RIDES_RAW.md` was written in the repo.
