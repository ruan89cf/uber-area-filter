# Raw APK Study — Delivery Platforms (iFood Entregador & Keeta Entregador)

> **Scope & Safety:** Read-only UI resource/layout/metadata inspection for AccessibilityService & OCR compatibility. All APKs/XAPKs/extracted binaries remain strictly under `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\delivery\`. Zero production code modified (especially the 24 frozen Moto files). Zero CAPTCHA/Cloudflare bypass performed. Zero competitor brand names added to `app/src/`.

---

## 1. Download Provenance, Hashes & Badging

| Field | iFood Entregador | Keeta Entregador |
|---|---|---|
| **Package (`aapt`)** | `br.com.ifood.driver.app` | `com.sankuai.sailor.courier` |
| **App Label** | `iFood para Entregadores` | `Keeta Rider` |
| **versionName / versionCode** | `3.138.0` / `10148000` | `2.33.201` / `200330201` |
| **min / target / compileSdk** | `32` / `36` / `37` (Android 17) | `24` / `36` / `36` (Android 16) |
| **Clean Mirror (no CAPTCHA)** | `https://d.apkpure.net/b/XAPK/br.com.ifood.driver.app?version=latest` (HTTP 302 → `data.winudf.com`; `d.apkpure.com` returned HTTP 403 and was abandoned immediately) | `https://d.apkpure.net/b/XAPK/com.sankuai.sailor.courier?version=latest` (HTTP 302 → `data.winudf.com`, `Accept-Ranges: bytes`, HTTP 206 resume; `d.apkpure.com` returned HTTP 403 and was abandoned immediately) |
| **XAPK Path (outside repo)** | `...\delivery\ifood_3.138.0.xapk` (`103,625,063` B) | `...\delivery\keeta_2.33.201.xapk` (`266,813,186` B) |
| **XAPK SHA-256** | `146A5F86F30D12253720F56E0BF0D03AFA2AAA2B68D14DADDE5D349722E58B12` | `54025F77BB0B56805D87FD5AC50C60387002BFC2A0C601B466772A58F4D7CFA2` |
| **Base APK SHA-256** | `br.com.ifood.driver.app.apk` (`64,745,323` B): `53A3A2F7F3EB791D06500079799DFEAC1CC1475E8F159895823BAEBED002A0CF` | `com.sankuai.sailor.courier.apk` (`164,508,150` B): `D6C9B0ABDC073B6AD3355F39BC7A767674C8CB19808FC3B77A4365A0717EF4CD` |
| **Other Splits (SHA-256)** | `config.arm64_v8a.apk` (`38,766,367` B): `BFABE8095C5C10F83B831EB59E7DA1716B28CA969664A9A7B53C24F86157504E`<br>`config.mdpi.apk` (`104,220` B): `8F25B9D9E54940A52095EE96F67EC027ABFAC38982CE6850ADE17915A3C5D4CD` | `config.arm64_v8a.apk` (`101,966,796` B): `4ECEE2E5D7F313A9EA48B358229065C8A89693EB6592F6A97EB200468D227F67`<br>`config.en.apk` (`139,673` B): `008DE31F753290A56E3706D9FE053EEB1AE74B02BF161239E6DEFAACC7A566A0`<br>`config.mdpi.apk` (`189,616` B): `A7870229AB8EABF7A087E6B7A0685AB1BFEC740CE19498B794F03081E78351AF` |
| **Launcher Activity** | `br.com.ifood.driver.app.hDiqFswdylkya` (DexProtector-obfuscated) | `com.sankuai.sailor.shell.SplashActivity` |
| **Total Permissions** | `43` | `122` |
| **Overlay / Capture / Security Permissions** | `SYSTEM_ALERT_WINDOW`, `ACTION_MANAGE_OVERLAY_PERMISSION`, `USE_FULL_SCREEN_INTENT`, `DETECT_SCREEN_CAPTURE`, `RECORD_AUDIO`, `REQUEST_DELETE_PACKAGES` (**no** `HIDE_OVERLAY_WINDOWS`, **no** `DETECT_SCREEN_RECORDING`) | `SYSTEM_ALERT_WINDOW`, `SYSTEM_OVERLAY_WINDOW`, `DETECT_SCREEN_CAPTURE`, `RECORD_AUDIO`, `com.hihonor.security.permission.ACCESS_THREAT_DETECTION` (**no** `HIDE_OVERLAY_WINDOWS`, **no** `DETECT_SCREEN_RECORDING`) |
| **Archive Scale (base)** | `3,330` ZIP entries, `7` DEX files, `1,191` `res/layout*` XMLs, `702` `assets/` (`653` `composeResources/`), `3,664` `id/`, `1,938` `string/` | `3,604` ZIP entries, `8` DEX files, `584` `res/layout*` XMLs, `402` `assets/` (`150` `mach/`), `4,362` `id/` |
| **Local Workdirs** | `...\delivery\ifood_extracted\`, `...\delivery\ifood_analysis\` | `...\delivery\keeta_extracted\`, `...\delivery\keeta_analysis\` |

> **Security / Policy Note (descriptive only):** iFood bundles DexProtector (`libdexprotector.so`) plus `activity_deny_listed_apps_block.xml` (`"Restrição"`) and `REQUEST_DELETE_PACKAGES` (manifest-level restriction flow). Ligeirinho operates strictly in read-only observation mode (`allowAutoActions = false`) with no auto-clicker, no spoofing, and no bypass.

---

## 2. iFood Entregador (`br.com.ifood.driver.app` 3.138.0)

### 2.1 UI Stack
- **Jetpack Compose + Compose Multiplatform (`assets/composeResources/`)** — `653` resource files across feature modules (`br.com.ifood.rider.delivery.offer.resources`, `routepool`, `route.journey`, `routeclosure.*`, `finance`, `home`, `inactivehome`, `availability`, `bottomnavbar`, `delivery.offlinepayment.money`, etc.).
- **684** Compose metadata/resource entries (`androidx.compose.foundation`, `material3`, `ui`, `runtime`).
- **No Flutter, no React Native.** Classic XML is used only for host shells (`activity_route_offer.xml`, `activity_core.xml`), education/policy pages, Glance widgets (`column_child_*`/`row_child_*`), and third-party SDKs (Braze, FaceTec, Places, Mapbox).
- **Accessibility / OCR implication:** Live delivery offer cards have **zero per-field native Android XML View IDs** (`price`, `distance`, `duration`, `pickup`, `dropoff`, `accept`, `reject` are all rendered inside Compose). OCR + text/spatial heuristics remain mandatory.

### 2.2 Confirmed Host Layouts & View IDs (`br.com.ifood.driver.app:id/...`)
- `res/layout/activity_route_offer.xml` — full-screen host for live offer screen:
  - `0x7f0b058e` `id/routeOfferFragmentContainer` (`FragmentContainerView` hosting `br.com.ifood.rider.delivery.offer.presentation.view.fragment.RouteOfferFragment`) — **only true live-offer `triggerViewIds` candidate** (requires on-device check since DexProtector obfuscates manifest component names).
- `res/layout/activity_core.xml` — main shell hosting 3 `ComposeView` layers + `NavHostFragment`:
  - `0x7f0b020a` `id/core_nav_fragment` (`NavHostFragment`)
  - `0x7f0b00e2` `id/bottomNavOverlay` (`ComposeView`, non-focusable overlay)
  - `0x7f0b00e1` `id/bottomNavBar` (`ComposeView`, `wrap_content` bottom bar)
  - `0x7f0b0608` `id/splashAnimationComposeContainer` (`ComposeView`)
- `res/layout/activity_auto_rejection_education.xml`:
  - `0x7f0b0001` `id/AutoRejectEducationToolbar`, `0x7f0b0591` `id/routeRejectionPageTitle` (`"Saiba mais sobre rejeites e evite bloqueios"`), `0x7f0b0590` `id/routeRejectionPageDesc` (**confirms reject can be clicking `X`!**), `0x7f0b058f` `id/routeRejectionPageButton` (`"Ok, entendi"`).
- **Verified non-delivery false positives (ruled out!):**
  - `res/layout/fragment_leasing_offer.xml` (`id/leasing_offer_title` = `"O iFood pode te emprestar uma maquininha de cartão!"`)
  - `res/layout/fragment_refuse_offer.xml` (`id/refuse_offer_title` = `"Quer mesmo recusar a maquininha?"`)
  - `res/layout/overlay_offline.xml` (`sm_no_connection_title` = `"You're offline"`, SurveyMonkey SDK!)

### 2.3 Responsiveness Rules
- `res/layout-sw600dp-v13/` contains **only** `design_layout_snackbar.xml` and `mtrl_layout_snackbar.xml`.
- `res/layout-land/` contains **only** Braze HTML and Material clock/timepicker/date header layouts.
- **Zero tablet/landscape XML overrides** exist for `activity_route_offer.xml` or `activity_core.xml`.

### 2.4 Exact PT-BR Strings (decoded from `assets/composeResources/.../strings.commonMain.cvr`)
**NBSP check:** `0` hits of `\u00a0` across all decoded `.cvr` strings.

#### A. Live Single Offer (`br.com.ifood.rider.delivery.offer.resources/values/strings.commonMain.cvr`)
- **Accept / Reject / Header / Confirmation:**
  - `route_offer_accept_offer`: `"Aceitar"`
  - `route_offer_accept_confirmation_title`: `"Aceitar a rota?"` | `route_offer_accept_confirmation_accept_button`: `"Aceito"` | `route_offer_confirmation_back_button`: `"Voltar"`
  - `route_offer_refuse_offer`: `"Rejeitar"` | `route_offer_reject_confirmation_title`: `"Rejeitar a rota?"` | `route_offer_reject_confirmation_refuse_with_number_button`: `"Rejeitar (%1$s/%2$s)"`
  - `route_offer_reject_confirmation_and_lost_proportional_per_period_title`: `"Rejeitar a rota e perder o fixo?"` | button: `"Rejeitar e perder o fixo"`
  - `route_offer_topbar_title`: `"Próxima rota"`
  - `route_offer_warning_provider_title`: `"Confira nova rota"` | subtitle: `"Chegou uma nova rota pra você"`
  - `route_rejection_screen_description` (`resources.arsc`): *"...Quando você rejeita a rota clicando em X..."*
- **Fare / Bonus / Tip / Extra / Period Earnings (CRITICAL multi-R$ trap!):**
  - `route_offer_value_standard_label`: `"Valor da rota"` | `_with_extras`: `"Valor da rota + Extras"`
  - `route_offer_value_tag_promotion_label`: `"Promo %1$s"`
  - `route_offer_value_tag_tip_label`: `"Gorjeta %1$s"` | `route_offer_route_summary_service_tip_label`: `"Gorjeta"`
  - `route_offer_value_modification_current_route_label`: `"Rota em andamento: %1$s"`
  - **Booking / `+Entregas` period earnings shown alongside route offer:**
    - `booking_route_offer_route_gains_title`: `"Ganhos do horário"` | `booking_route_offer_shift_value`: `"Ganhos do horário após essa rota"`
    - `booking_route_offer_period_gains`: `"Total do período"` | `booking_route_offer_period_lost_gains`: `"Total do período vai pra"`
    - `booking_route_offer_finish_route_schedule_gains`: `"Ao finalizar, seu ganho será de"`
    - `booking_route_offer_reject_earnings_in_period`: `"Rejeitando, seu total do período escolhido será"`
    - `booking_route_offer_reject_lose_proportional_warning`: `"Ao rejeitar mais de %1$s rotas no +Entregas você pode perder o seu fixo de"`
    - `route_offer_value_booking_period_gains_label*`: `"Seu ganho no período (fixo + rotas + extras)"` (and `<s>fixo</s>` variant)
- **Distance / Duration:**
  - `route_offer_route_summary_headline_standard`: `"%1$s total em %2$s"`
  - `route_offer_route_summary_headline_modification`: `"Total: %1$s em %2$s"`
  - `route_offer_total_distance_title`: `"Distância total"` | `_suffix`: `" total"`
  - `route_offer_metrics_distance_label`: `"Distância"` | `_additional_distance_label`: `"Distância adicional"`
  - `route_offer_metrics_duration_label`: `"Tempo"` | `_additional_duration_label`: `"Tempo adicional"`
  - `route_offer_estimated_duration_title`: `"Tempo aproximado de rota"`
  - `booking_route_offer_average_distance_per_order`: `"Distância por pedido"`
- **Stops / Stacked / Modification (In-flight add-on) / Origin Types / Payment:**
  - `route_offer_cluster_label`: `"%1$s Paradas"` | `route_offer_confirmation_stops_label` plural: `"%1$d parada"` / `"%1$d paradas"`
  - `route_offer_loading_label`: `"Coleta %1$s"` | `route_offer_unloading_label`: `"Entrega %1$s"` | `route_offer_returning_label`: `"Devolução %1$s"`
  - `route_offer_modification_education_title`: `"Adicionar novo pedido à rota?"` | `route_offer_modification_confirmation_accept_title`: `"Aceitar adição de pedido?"` | `route_offer_modification_confirmation_reject_title`: `"Rejeitar adição de pedido?"`
  - `route_offer_modification_loading_label`: `"Coleta %1$s (Adicional)"` | `unloading_label`: `"Entrega %1$s (Adicional)"` | `returning_label`: `"Devolução %1$s (Adicional)"`
  - `route_offer_and_route_destination_card_label`: `"Rota Destino"` | `route_offer_argument_route_rescue_message`: `"Rota Resgate: ajude outro entregador"`
  - Origin types: `"Restaurante"`, `"Farmácia"`, `"Mercado"`, `"Pet Shop"`
  - Payment: `"Maquininha"`, `"Pag. com cartão"`, `"Dinheiro"`

#### B. Multi-Offer List Surface — Route Pool (`br.com.ifood.rider.features.delivery.routepool.impl.generated.resources`)
- **Important architectural finding:** iFood ALSO has a multi-offer list screen (`"ROTAS DISPONÍVEIS"`), not only `SINGLE_CARD`:
  - `delivery_route_list_pool_header_title`: `"ROTAS DISPONÍVEIS"` | `delivery_route_pool_take_route_button_txt`: `"Pegar rota"` | `delivery_route_details_pool_button_txt`: `"Gerar Rota"`
  - `delivery_route_pool_distance_duration_label`: `"%1$s em %2$s"` *(no `"total"` word!)*
  - `delivery_route_pool_value_label`: `"Valor da Rota"` | `_with_extras`: `"Valor da Rota + Extras"`
  - `delivery_route_pool_promotion_tag_label`: `"Promo %1$s"` | `_tip_tag_label`: `"Gorjeta %1$s"`
  - `delivery_route_pool_high_effort_label`: `"Rota com esforço"`
  - `delivery_route_pool_payment_card_badge`: `"Pag. com cartão"` | `_money_badge`: `"Pag. em dinheiro"`
  - `delivery_route_pool_timeline_stops_label` plural: `"%1$d parada:"` / `"%1$d paradas:"`
  - `delivery_route_pool_timer`: `"As rotas serão atualizadas em %1$s"`
  - Empty / error: `"Não há rotas disponíveis \npara você no momento"`, `"Essa rota não está mais disponível"`

#### C. Active Route / Idle / Finance / Negative Markers
- `route.journey`: `"Cheguei no local"`, `"Sair do local"`, `"Coletar pedido"`, `"Sim, coletar pedido"`, `"Entregar Pedido"`, `"Devolver pedido"`, `"Coleta (%1$d)"`, `"Entrega (%1$d)"`, `"Devolução (%1$d)"`, `"SUAS ROTAS"`, `"Próxima rota"` (also used when viewing accepted future route!), `"Rota em Andamento"`, `"Confirme que você saiu da entrega"`, `"Pedido Box"`.
- `routeclosure.routecompleted`: `"Rota finalizada"`, `"Oba, mais uma rota concluída!"`, `"Rota finalizada com sucesso!"`.
- `delivery.deliveryjourney`: `"JORNADA DE ENTREGA"`, `"JORNADA DE DEVOLUÇÃO"`.
- `finance`: `"Extrato"`, `"Ganhos do período"`, `"Ganhos da semana"`, `"Repasses"`, `"Repasse semanal"`, `"Repasse antecipado"`, `"Sem repasse"`, `"Detalhes do repasse"`, `"Outros ganhos"`, `"Seu saldo fechou negativo em %1$s"`.
- `bottomnavbar`: `"Rota em andamento..."`, `"Sem pausa disponível"`, `"Não é possível ficar Disponível agora"`.
- `availability` / `inactivehome`: `"Vai fazer uma pausa?"`, `"Iniciar pausa"`, `"Ficar Disponível"`, `"Indisponível"`, `"Conta desativada"`.

---

## 3. Keeta Entregador (`com.sankuai.sailor.courier` 2.33.201)

### 3.1 UI Stack (Triple Stack — NO Compose, NO Flutter)
1. **Native Android XML (`584` layouts)** — includes the real dark-background live offer card **`res/layout/layout_new_waybill_container.xml`**, stacked order prompt `dialog_group_order_prompt.xml`, fee change modal `layout_change_income.xml`, and home/billboard shells.
2. **Meituan Mach Pro SDUI (`libmach-pro.so`, `150` bundled templates under `assets/mach/template/prod/`)** — each zip contains QuickJS bytecode (`bundle.qbc`), JSON flexbox CSS (`bundle.css.json`, `dp` units, `font-size: 12dp..36dp`), and assets. Key templates:
   - `mach_pro_sailor_d_waybill_newWaybill@0.0.92.zip` (`bundle.qbc` 1.42 MB, `bundle.css.json` 242 rules)
   - `mach_pro_sailor_d_new_delivery_task@0.0.50.zip` & `mach_pro_sailor_d_new_delivery_task_plus@0.0.4.zip`
   - `mach_pro_sailor_d_waybill_billboardList@0.0.63.zip` & `mach_pro_sailor_d_waybill_billboard_map@0.0.54.zip` (multi-order Grab pool!)
   - `mach_pro_sailor_d_waybill_waybillList_v2_new@0.0.8.zip`, `waybillDetail@0.0.105.zip`, `Income@0.0.5.zip`, `home_operation_area@0.0.37.zip`, `balance_journal@0.0.28.zip`
3. **React Native / MRN** (`libreactnative.so`, `libhermes-executor-release.so`, `libquickjs-executor-release.so`, `libyoga.so`).
- **24 localized `assets/*/pt-BR/string.json` bundles** (`7,623` strings; note many carry `Keeta_B_*` merchant strings alongside shared SDK/onboarding/wallet strings, while rider `Keeta_D_*` offer strings are compiled directly into the Mach Pro `bundle.qbc` files!).

### 3.2 Confirmed Native XML Layouts & View IDs (`com.sankuai.sailor.courier:id/...`)

#### A. Live Single Offer Card — `res/layout/layout_new_waybill_container.xml` (**dark `#000000` CardView!**)
- Card root: `0x7f0b0124` `id/card_view` (`CardView`, `#000000`, `cardCornerRadius=16dp`, `cardElevation=8dp`, `margin=16dp`, horizontal padding `20dp`)
- Hero price row (`height=92dp`):
  - `0x7f0b04fa` `id/price_container` (`ConstraintLayout`)
  - **`0x7f0b0749` `id/tv_price`** (`TextView`, `32sp` bold `#FFFFFF`, `maxLines=1`)
  - **`0x7f0b06ab` `id/tv_add_on_price`** (`TextView`, `32sp` bold, `visibility=gone`, wraps next to `tv_price` via `Flow`)
  - `0x7f0b04fb` `id/price_flow` (`Flow`, `constraint_referenced_ids="tv_price,tv_add_on_price"`, `flow_wrapMode=1`)
  - `0x7f0b031d` `id/iv_brand` (`52dp × 52dp` merchant/brand logo)
- Divider: `0x7f0b07e4` `id/view_separator` (`1dp`, `#FFFFFF` alpha `0.3`)
- Distance pill (`bg_distance_tag`):
  - `0x7f0b0326` `id/iv_distance` (`14dp × 14dp`)
  - **`0x7f0b06f0` `id/tv_distance`** (`14sp` bold `#1A1A1A`, **raw sample `"1,7km total"`**!)
- Stops/addresses: `0x7f0b037e` `id/ll_address_container` (dynamic `LinearLayout`)
- Primary CTA: **`0x7f0b06aa` `id/tv_action_button`** (`48dp` tall, `18sp` bold `#1A1A1A`, **raw sample `"Grab (30)"`**!)
- Loading spinner: `0x7f0b0345` `id/iv_progress` (`visibility=gone`)

#### B. Stacked / Fee Change / Home / Billboard Native IDs
- `res/layout/dialog_group_order_prompt.xml`: `0x7f0b026b` `id/group_order_content_layout`, `0x7f0b0701` `id/tv_group_order_prompt_title`, `0x7f0b0700` `id/tv_group_order_prompt_content`, `0x7f0b00eb` `id/btn_group_order_prompt_confirm` (`52dp`), `0x7f0b00ea` `id/btn_group_order_prompt_close`.
- `res/layout/layout_change_income.xml` (EN raw `"Pay attention fee changes"` / `"Please confirm whether to continue accepting orders"`): `0x7f0b039b` `id/ll_income_details`, `0x7f0b077b` `id/tv_title`, `0x7f0b06d7`, `0x7f0b00da` / `0x7f0b00dd` (48dp dual buttons).
- `res/layout/activity_map_view.xml` / `activity_billboard_guide.xml`: `0x7f0b0569` `id/rl_billboard` (also `id/rl_billboard_content`, `id/iv_billboard`, `id/lottie_billboard`).
- `res/layout/view_home_bottom.xml` / `view_home_slide.xml`: `0x7f0b0233` `id/fl_online_button` (also `id/tv_go_online`).
- `res/layout/view_online_select_layout.xml`: `0x7f0b0770` `id/tv_single_task` (raw `"单单"`), `0x7f0b0702` `id/tv_group_task` (raw `"合包单"`).
- `res/layout/fragment_courier_manage.xml`: `0x7f0b075b` `id/tv_refresh_newtask`.
- **Verified non-offer false positives (ruled out!):**
  - `id/btn_accept` (`0x7f0b00d4`), `id/btn_float_accept` (`0x7f0b00e6`), `id/img_reject` (`0x7f0b02ec`), `id/ll_reject` (`0x7f0b03b7`), `id/tv_reject` (`0x7f0b075d`) — **all belong to `callkit_*` VOIP incoming call UI!**
  - `id/refuse_tv` (`0x7f0b0541`) — belongs to `activity_permission_guard.xml`!

### 3.3 Responsiveness Rules
- `res/layout-sw600dp-v13/` contains **only** Material snackbars (`design_layout_snackbar.xml`, `mtrl_layout_snackbar.xml`).
- `res/layout-land/` contains **only** Material clock/timepicker layouts.
- Offer cards use `match_parent` width + `wrap_content` height, `ConstraintLayout` `Flow` (`flow_wrapMode=1`) for wrapping `tv_price` + `tv_add_on_price`, and Mach Pro CSS `font-size: 12dp..36dp`, `width: 100%`.

### 3.4 Exact PT-BR Strings (from Mach Pro `bundle.qbc` + `layout_new_waybill_container.xml`)
**NBSP check:** `0` bytes of `\xc2\xa0` in `newWaybill/bundle.qbc`.

- **Accept / Grab / Reject:** `"Aceitar"`, `"Pegar"`, `"Quero esse"`, raw XML `"Grab (30)"`, `"Recusar"`, `"Recusar pedido?"`, `"Repassar"`, `"Cancelar o repasse do pedido"`, `"Desistir do pedido"`.
- **Fare / Bonus / Extra / Tip / Wait Fee:**
  - `"Valor (est.) {number}"`, `"Ganhos (est.)"`, `"Total de ganhos"`, `"Ganhos nessa entrega"`
  - `"extra de entrega caprichada"`, `"Inclui extra de entrega caprichada"`, `"Entregue até {time} para ganhar um extra de entrega caprichada de {money}"`, `"Outros extras"`, `"+{amount2} mais entrega antes de {amount1}"`
  - `"Taxa de Espera"` (`"ganhar {bonus_rate} de taxa de espera"`), `"A taxa de entrega mudou"`
  - `R$` format examples in QBC: `"R$ 1,00 a mais cada ..."`, `"R$ 2,00 a mais além ..."`
  - Internal QBC field/i18n hints: `Keeta_D_Income_projected_XlDl`, `Keeta_D_Total_income_SYEe`, `new_order_delivery_fee_title`, `new_order_subsidy_3pl`, `new_order_subsidy_freelancer`, `BONUS_INCOME_TYPE`, `Large_order_new_order_subsidy_*`
- **Distance / Duration:** Raw XML `"1,7km total"` *(no space before `km`!)*, `"Entrega: {distance}"`, `"Chegue na entrega até às {experimental_evaluated_time}"`, `"Pedido pronto"`, `"Coleta sem demora"`, internal `incrementalDistanceText`, `onTimeAwardPlusTime`.
- **Stacked / Add-on Orders & Multi-order Billboard:**
  - `"entrega combinada"`, `"Este é um pedido com várias entregas"`, `"Pedido adicional"` (`stack_orders_new_feature_*`, `accept_stacked_orders*`, `comb_line_arrow_ida9wp.png`)
  - Billboard/Grab pool (`mach_pro_sailor_d_waybill_billboardList`, `order_billboard_*`): `"Esses são todos os pedidos disponíveis. Escolha o melhor pra você."`
- **Active / Idle / Wallet / Negative Markers:**
  - `"Cheguei na loja"`, `"Cheguei na entrega"`, `"Confirmar coleta?"`, `"Confirmar entrega no KeetaBox"`, `"Código de entrega"`, `"Foto da entrega"`
  - `"Saldo"`, `"Extrato do saldo"`, `"Ganhos de hoje (est.)"`, `"Ganhos hoje"`, `"Ganhos mensais (est.)"`, `"Ganhos garantidos"`, `"Ganhos totais"`, `"Gorjetas"`
  - `"Ficar online"`, `"Ficar offline"`, `"Ficar offline agora?"`, `"Procurando outro entregador: {time}"`, `"Processando"`.

---

## 4. Cross-Check Against Ligeirinho (Read-Only)

Files inspected: `DeliverySingleCardExtractor.kt` (612 lines), `PlatformProfiles.kt` (374 lines), `PlatformTextParsing.kt` (277 lines).

| Area | Current Ligeirinho State | Real APK Finding & Impact |
|---|---|---|
| **`triggerViewIds`** (`PlatformProfiles.kt:19,206,270`) | Empty (`emptyList()`) for both `IFOOD_PROFILE` and `KEETA_PROFILE`. | **iFood:** `br.com.ifood.driver.app:id/routeOfferFragmentContainer` (host only; Compose has no per-field IDs). **Keeta:** `com.sankuai.sailor.courier:id/{card_view,tv_price,tv_add_on_price,tv_distance,tv_action_button,group_order_content_layout,rl_billboard}` (exclude `callkit_*` `btn_accept`/`img_reject`!). |
| **Offer CTA markers** (`DeliverySingleCardExtractor.kt:556`, `PlatformProfiles.kt:206,270`) | `"aceitar"`, `"aceitar rota"`, `"aceitar entrega"`, `"aceitar pedido"`, `"recusar"`, `"rejeitar"`, `"deslize para aceitar"`. | **Missing:** Keeta `"pegar"`, `"quero esse"`, `"grab"`; iFood `"aceito"`, `"pegar rota"`, `"gerar rota"`; iFood reject can also be an `X` icon (`route_rejection_screen_description`). |
| **Offer header markers** (`DeliverySingleCardExtractor.kt:560`) | `"nova entrega"`, `"nova rota"`, `"novo pedido"`, `"oferta de entrega"`, `"rota disponivel"`, `"rota agrupada"`, `"entrega dupla"`, `"2/3 entregas"`, `"2 pedidos"`. | **Missing:** iFood `"confira nova rota"`, `"chegou uma nova rota"`, `"valor da rota"`, `"aceitar adicao de pedido"`, `"adicionar novo pedido"`, `"rotas disponiveis"`; Keeta `"valor (est.)"`, `"ganhos (est.)"`, `"pedido adicional"`, `"entrega combinada"`. |
| **Multi-R$ / Period balance trap** (`DeliverySingleCardExtractor.kt:249-268,583`) | `BALANCE_LINE_MARKERS` only skips `"saldo"`, `"carteira"`, `"ganhos hoje"`, `"ganhos do dia"`, `"meus ganhos"`, `"hoje:"`. | **High risk:** iFood `+Entregas` cards show `"Total do período"`, `"Ganhos do horário"`, `"Seu ganho no período"`, `"perder o seu fixo de"`, and `"Rota em andamento: %1$s"`. Keeta uses `"Ganhos de hoje (est.)"` (with `"de"`!) and `"Ganhos mensais (est.)"`. Unfiltered values trigger `CONFLICTING` or pick the wrong larger figure. |
| **Add-on / bonus keywords** (`DeliverySingleCardExtractor.kt:586-588`) | `BONUS_MARKERS` has `"promocao"` (not `"promo"`), no `"subsidio"`. `TIP_MARKERS` has `"gorjeta"`. `EXTRA_FEE_MARKERS` has `"extra"`, `"espera"`. | **High risk:** iFood `"Promo R$ 3,00"` is NOT matched by `"promocao"`, so it becomes a competing main-fare candidate → `CONFLICTING`! Keeta `"subsidio"` also absent (`"extra de entrega caprichada"` & `"taxa de espera"` are already covered by `"extra"` / `"espera"`). |
| **Stacked / multi-stop markers** (`DeliverySingleCardExtractor.kt:604-609`) | `STACKED_COUNT_REGEX` matches `(entregas|pedidos|coletas)`. `STACKED_KEYWORD_MARKERS` lacks `"combinada"` / `"combinado"`. | **Missing:** iFood **`"%1$s Paradas"` / `"%1$d parada(s)"`** (and `"Devolução"`); Keeta **`"entrega combinada"`**, **`"várias entregas"`**, **`"pedido adicional"`**. |
| **Distance / duration headline** (`PlatformTextParsing.kt:27,157,180`) | `KM_REGEX` allows `\s*km` (handles Keeta `"1,7km total"`). `totalTime` matches `"total"`. | Works for `"%1$s total em %2$s"` and `"Total: %1$s em %2$s"`, **BUT** iFood Route Pool `"%1$s em %2$s"` lacks `"total"` on a combined km+min line, so `offerDuration()` returns `MISSING` (`hourlyRateReais = null`). |
| **Negative / active-route markers** (`DeliverySingleCardExtractor.kt:564-582`) | Checks `"cheguei na coleta"`, `"confirmar coleta"`, `"confirmar entrega"`, `"procurando pedidos"`. | **Missing real app strings:** iFood `"cheguei no local"`, `"sair do local"`, `"coletar pedido"`, `"entregar pedido"`, `"devolver pedido"`, `"jornada de entrega"`, `"jornada de devolucao"`, `"suas rotas"`, `"rota em andamento"`, `"rota finalizada"`, `"repasse semanal"`, `"conta desativada"`; Keeta `"cheguei na loja"`, `"cheguei na entrega"`, `"keetabox"`, `"extrato do saldo"`, `"ganhos garantidos"`, `"ficar online"`, `"ficar offline"`, `"procurando outro entregador"`. |
| **Secondary multi-offer surface** (`PlatformProfiles.kt:195,258`) | Both profiles model `OfferSurface.SINGLE_CARD` only. | **Both apps ALSO ship a multi-offer list surface:** iFood **`"ROTAS DISPONÍVEIS"`** (`routepool`) and Keeta **Billboard / Grab pool** (`billboardList`). Future expansion should account for this without breaking single-card reads. |
| **Dark offer card contrast** | No assumption documented in `DeliverySingleCardExtractor.kt`. | Keeta's native `layout_new_waybill_container.xml` renders on pure black **`#000000`** with `#FFFFFF` price — do not assume light/white card edge detection. |
| **Origin / pickup markers** (`DeliverySingleCardExtractor.kt:597`) | `"coleta"`, `"retirada"`, `"restaurante"`, `"loja"`, `"mercado"`, `"farmacia"`. | **Missing:** `"pet shop"` (iFood `route_offer_pet_origin_type`) and `"devolucao"` (reverse route stop). |

---

## 5. Items Requiring Real-Device Validation
1. **iFood (`br.com.ifood.driver.app`):** Whether `AccessibilityNodeInfo` exposes Compose semantics/text (`Aceitar`, `Rejeitar`, `Valor da rota`, `X`) or `routeOfferFragmentContainer` under DexProtector on Android 12–16, and exact live visual order/hierarchy of `+Entregas` period earnings vs `"Valor da rota"`.
2. **Keeta (`com.sankuai.sailor.courier`):** Whether live Brazil offers render via native `layout_new_waybill_container.xml` (exposing `tv_price`/`tv_add_on_price`/`tv_distance`/`tv_action_button`) or via Mach Pro `newWaybill` (SDUI canvas/view hierarchy), and exact PT-BR text of `tv_action_button` (`"Pegar (30)"` vs `"Aceitar (30)"`).
3. **Both apps:** Confirm whether `DETECT_SCREEN_CAPTURE` triggers any UI warning or blocks nothing on `AccessibilityService.takeScreenshot()` (separate API from `MediaProjection`/user screenshot).
