# Raw APK Study — 99 Motorista / DiDi Global Driver (`com.didiglobal.driver` 7.10.78)

> **Important package note:** Official Brazil package `com.app99.driver` (99 Motorista e Entregador, also v7.10.78) was not downloadable without CAPTCHA/Cloudflare or not indexed on clean public mirrors (details below). We downloaded and inspected the **exact same-version sister APK `com.didiglobal.driver` v7.10.78 (`1307107827`)**, which **directly embeds Brazil/99 code, assets, permissions, and layouts** (including `global_app_name_pt = "99 Motorista"`, hardcoded `R$` / `"30,89"` in `dialog_bargain_input_amount_v2.xml`, `brazil_taxi_reject_handler.dart`, `dti_entrega_order_card_view.dart`, `entrega_info_view_*.dart`, `driver_income_br_shift_arrow`, `99Pay`, and `com.app99.driver.permission.ACCESS_SHARE_PROVIDER`).

## 1. Download Provenance & Integrity

- **Working clean mirror (no CAPTCHA / no Cloudflare challenge):**
  `https://d.apkpure.net/b/XAPK/com.didiglobal.driver?version=latest` (HTTP 302 -> `data.winudf.com`)
  *(Also clean for standalone base APK: `https://d.apkpure.net/b/APK/com.didiglobal.driver?version=latest` -> 136,532,806 bytes; Aptoide API `ws75.aptoide.com/api/7/app/getMeta?package_name=com.didiglobal.driver` had older `7.5.80 (851)`.)*
- **Local storage (outside repo):** `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\99\`
  - XAPK: `com.didiglobal.driver_7.10.78.xapk` — `275,599,993` bytes — SHA-256: `DCB90ABE35C529C869EA927C49872326BA204E9B536CBA53C0508B144D29CAAB`
  - Extracted under `extracted_xapk\`:
    - `com.didiglobal.driver.apk` (base, `136,532,806` B) — SHA-256: `EFAD0EA548175AB99046EDFE69302EEF45D8851BB3220EB9B693071A38959134`
    - `config.arm64_v8a.apk` (`137,875,993` B) — SHA-256: `BAE1470B75793D45AC466B9652A768EC3783E008B407623390E472DF46EFD449`
    - `config.xxhdpi.apk` (`1,185,896` B) — SHA-256: `7454C38AC31B43BC1DB90427735ED12BDD269C0C37BBA625462968C73AAF354E`
- **Badging (`aapt.exe dump badging`):**
  - `packageName`: `com.didiglobal.driver`
  - `versionName`: `7.10.78`
  - `versionCode`: `1307107827`
  - `minSdkVersion`: `23` | `targetSdkVersion`: `36` | `compileSdkVersion`: `36`
  - `launchable-activity`: `com.didiglobal.driver.core.gsui.main.StartActivity`
  - `application-label`: `DiDi Conductor`
  - **String locales present in `resources.arsc`:** `['', 'ar', 'ar-rEG', 'en', 'en-rUS', 'es', 'es-r419', 'es-rAR', 'es-rCO', 'es-rMX', 'ja', 'ja-rJP', 'ru', 'ru-rRU', 'uk', 'uk-rUA']` (`pt-rBR` resource table is stripped in the global package; PT-BR strings for `99Pop`/`99Plus`/`99Comfort`/`99Moto`/`99 Negocia`/`Taxa99`/`99Food`/`Opções de Corridas`/`Área de risco` are server-delivered or only in `com.app99.driver`'s `pt-rBR` table).
  - **Scale:** `13,972` ZIP entries, `11` DEX files (`classes.dex`..`classes11.dex`), `2,668` `res/layout/*.xml`, `3,002` `assets/`, `38,007` resources (`9,474` IDs, `35,345` strings).

### Mirrors Checked for `com.app99.driver`
- **404 (not indexed):** Aptoide API (`com.app99.driver`, `com.taxis99.driver`, `com.xiaojukeji.didi.brazil.driver`), `d.apkpure.net/b/{APK,XAPK}/com.app99.driver?version=latest`, `d.apkfab.com`, `apktada.com`, `apk20.com`, `apk.gold`, `uptodown.com` (`99-motorista`, `99-driver`, `99-motorista-e-entregador`, `99-para-motoristas`), `malavida.com`.
- **CF Challenge / 403 (abandoned immediately, zero bypass attempted):** `apkpure.com`, `apkpure.net` HTML pages, `d.apkpure.com`, `apkfab.com`, `apkmirror.com`, `androidapksfree.com`, `appbrain.com`, `aptoide.com` web HTML.
- **Other:** `apkcombo.com` (HTTP 410), `99app.com/motorista/` (HTTP 429).
- **Connected ADB phone:** none (`adb devices` empty).

## 2. UI Stack Architecture (Triple Stack)

1. **Custom XML Flexbox SDUI Engine (Primary Broadcast Offer Cards):**
   - `assets/broad_order_card_ui2.xml` (12,247 B) — upfront fare card (`driver_income` 44sp hero).
   - `assets/broad_order_card_ui3.xml` (8,852 B) — non-upfront / distance-first card (`starting.eta`/`eda` 44sp hero).
   - Declarative tags: `<card>`, `<view>`, `<image>`, `<label>`, `x-if`, `x-for`, `{{.tips_panel.*}}`, `{{.order_detail.*}}`, `{{.map_detail.*}}`.
   - Fonts: `Barlow-Medium`, `DiDiSans-boldItalic`, `DiDiSans-Medium`, `DiDiSans-Bold`, `DiDiSans-semi_bold`.
   - Note: `xpanel` drawables also carry `_99_` variants (`_99_global_xpanel_new_button.xml`, `_99_global_xpanel_route_campaign_tag.xml`).
2. **Flutter (`libflutter.so` + `libapp.so` 48.5 MB, 1,132 `assets/flutter_assets/` entries):**
   - Used for modern offer board, Trip Picker / Negocia lobby, earnings, delivery preferences, and risk cards.
   - Hosted natively via `res/layout/fragment_broad_order_flutter.xml` (`OrderShowFlutterFrameLayout`, `id/main_flutter_flutter_root`) and `res/layout/component_flutter_trip_picker_detail_fragment_layout.xml` (`TripPickerDetailFlutterFrameLayout`, `id/flutter_deal_gesture_container`).
   - Key Dart modules confirmed in `libapp.so`:
     - `package:driver_main/src/listen_order_board/component/listen_order_board_component/manager/brazil_taxi_reject_handler.dart`
     - `package:driver_main/src/listen_order_board/component/listen_order_board_component/view/flex/{flex_rebargain_view,listen_bargain_button}.dart`
     - `package:driver_main/src/listen_order_board/model/drv_pull_order_card_{model,map_area_model,delivery_info_area}.dart`
     - `package:driver_main/src/trip_picker/component/page_component/view/{tp_order_card_view,tp_bargain_button,entrega_info_view_list,entrega_info_view_detail,trip_picker_bargain_input_view,trip_picker_bargain_textfield_view,trip_picker_filter_view}.dart`
     - `package:driver_main/src/serving/page/trip_detail/view/dti_entrega_order_card_view.dart`
     - `package:driver_main/src/serving/component/top_card_component/view/card/safety_risk_remind_card_view.dart`
     - `package:driver_main/src/serving/component/passenger_info_component/view/product_name_info_view.dart`
     - `package:driver_main/src/listen_settings/delivery_preference_settings_component/view/delivery_preference_settings_view.dart`
     - Literal PT-BR string `"Recusar"` confirmed inside `libapp.so`; Brazil assets confirmed (`ic_trip_picker_price_up_brazil_light.png`, `ic_trip_picker_retry_brazil.png`, `99_passenger.png`, `placeholder_99.png`, `icon_topup_method_selected_99.webp`, `_99_button_loading_main.json`, `driver_income_br_shift_arrow`).
3. **Native Android XML (Containers, Fallback Cards, Trip Picker Legacy/New & Bargain Modals):**
   - **No Jetpack Compose, no React Native.** Only `com.didiglobal.ui.*` views, `ConstraintLayout`/`RelativeLayout`/`LinearLayout`, plus 1 legacy Hummer screen (`activity_gdhummer.xml`).
   - **Responsiveness:** Zero `sw600dp`/`sw720dp`/`layout-land` overrides exist for any `broadorder_*` or `trip_picker_*` layout (those qualified dirs only hold 3DS/snackbar/camera screens). All offer cards use `match_parent` width (`-1`) + `wrap_content` height (`-2`), fixed `dp`/`sp` sizes, `maxLines="2"`/`"3"` + `ellipsize="end"`, and SDUI `flex-wrap="wrap"` + `flex-shrink="0/1"`. **Accessibility implication:** on Flutter offer screens, Android `AccessibilityNodeInfo` may expose limited/semantic-only trees vs native XML IDs, making OCR + layout-agnostic parsing essential (consistent with Ligeirinho's ML Kit pipeline).

## 3. Confirmed View IDs & Layout Structure (`com.didiglobal.driver:id/...`)

### A. Single Broadcast Offer Card (`broadorder_ordershow_*`)
- `broadorder_ordershow_layout.xml`, `broadorder_ordershow_view_layout.xml`, `broadorder_ordershow_view_layout_v2.xml`:
  - `id/refuse_holder` (`0x7f0b1700`), `id/refuse_order` (`0x7f0b1707`, 48dp tall), `id/refuse_order_c1` (`0x7f0b1708`, 48x48dp icon-only), `id/refuse_order_c2` (`0x7f0b1709`, icon+text), `id/refuse_order_text` (`0x7f0b170a`, 18sp, `@string/borad_order_close` -> EN `"No thanks"`, ES `"No, gracias"`)
  - `id/bottom_view_container` (`0x7f0b01fb`), `id/mask` (`0x7f0b11ec`)
- `broadorder_ordershow_info_card_v2.xml`:
  - `id/voice_icon_ly` (`0x7f0b2432`), `id/voice_icon` (`0x7f0b2431`), `id/voice_icons_text` (`0x7f0b2433`, 14sp)
  - `id/info_card_container` (`0x7f0b0c52` — hosts SDUI `broad_order_card_ui2/ui3.xml`)
  - `id/strive_order_button` (`0x7f0b1b0e`, `StriveOrderButton`, 60dp tall, `marginHorizontal=21dp`)
  - `id/bargain_container` (`0x7f0b016d`), `id/bargain_divide_title` (`0x7f0b016e`, 14sp), `id/bargain_options` (`0x7f0b016f`, inside `HorizontalScrollView` — quick-bid pills)
- `broadorder_ordershow_info_card_v2_default.xml` (fallback native XML card):
  - `id/warning` (`0x7f0b248c`), `id/warning_icon` (`0x7f0b2490`), `id/warning_text` (`0x7f0b2492`, 16sp, maxLines=2)
  - `id/info_card` (`0x7f0b0c51`), `id/avatar` (`0x7f0b0139`, 24dp)
  - `id/pax_info_container` (`0x7f0b14fd`), `id/rate` (`0x7f0b16c1`, 16sp), `id/star_icon` (`0x7f0b1a96`, 12dp), `id/frequency` (`0x7f0b0887`, 16sp), `id/order_type` (`0x7f0b14aa`, 16sp — category label!)
  - `id/javis_info_view` (`0x7f0b0eb4`), `id/javis_info_view_v2` (`0x7f0b0eb5`)
  - `id/pay_type_container` (`0x7f0b1556`), `id/pay_type_icon` (`0x7f0b1557`), `id/pay_type_text` (`0x7f0b1558`, 16sp)
  - `id/destination_info_container` (`0x7f0b05b6`), `id/eda_num` (`0x7f0b06c4`, 44sp), `id/eda_unit` (`0x7f0b06c5`, 16sp), `id/eta_num` (`0x7f0b076d`, 44sp), `id/eta_unit` (`0x7f0b076e`, 16sp)
  - `id/extra_info_container` (`0x7f0b0799`)
- `broadorder_ordershow_strive_order_button.xml`:
  - `id/text` (`0x7f0b1baa`, 20sp, maxLines=1), `id/desc` (`0x7f0b05a5`, 14sp, maxLines=1), `id/loading` (`0x7f0b10c7`), `id/countdown` (`0x7f0b0518`, 44x44dp, 16sp)

### B. 99 Negocia / Counter-Offer (`bargain*` & `layout_strive_bargain.xml`)
- `layout_strive_bargain.xml` (inline accept + pencil + quick-bid strip):
  - `id/strive_parent` (`0x7f0b1b0f`), `id/strive_btn` (`0x7f0b1b0d`, 48dp tall, 18sp)
  - `id/single_other` (`0x7f0b19a3`, 51x48dp custom bid / pencil button), `id/single_iv` (`0x7f0b19a2`, 20x20dp)
  - `id/bargain_container` (`0x7f0b016d`)
- `dialog_bargain_input_amount.xml` (v1):
  - `id/ll_free_bargain` (`0x7f0b101f`), `id/tv_bargain_input_amount_prefix` (`0x7f0b1e60`, 24sp bold), `id/et_bargain_input_amount` (`0x7f0b0727`, `AmountDecimalEditText`, 24sp bold), `id/et_bargain_input_amount_line` (`0x7f0b0728`)
- `dialog_bargain_input_amount_v2.xml` (v2 — **hardcoded Brazilian `R$` and `"30,89"`**!):
  - `id/price_decrease` (`0x7f0b165c`, 62x36dp, raw `"-2"`), `id/price_add` (`0x7f0b1658`, 62x36dp, raw `"+2"`)
  - `id/price_symbol` (`0x7f0b1662`, 26sp bold, raw `"R$"`), `id/price_edit` (`0x7f0b165d`, `AmountDecimalEditText`, 26sp bold, raw `"30,89"`)
  - `id/price_ipk` (`0x7f0b1660`, 15sp — **income per km / R$/km** right below input!)
- `broadorder_ordershow_bargain_wait.xml` / `_new.xml`:
  - `id/countdown` (`0x7f0b0518`), `id/autobid_icon` (`0x7f0b0131`), `id/autobid_text` (`0x7f0b0132`), `id/bargain_waiting_title` (`0x7f0b0171`), `id/bargain_waiting_subtitle` (`0x7f0b0170`)

### C. Trip Picker / Negocia List (`layout_trip_picker_item_order*.xml`)
- **Legacy (`layout_trip_picker_item_order.xml`):** 3-column metrics (`id/trip_picker_item_price` 32sp + `id/trip_picker_item_start_distance` 24sp + `id/trip_picker_item_estimate_time` 24sp), **2 addresses** (`id/trip_picker_item_t1_addr`, `id/trip_picker_item_t2_addr`, 12sp maxLines=2), side-by-side 54dp buttons (`id/trip_picker_item_bargain` `"Bargain"`/`"Proponer"`, `id/trip_picker_item_accept` `"Claim"`/`"Aceptar"`).
- **New (`layout_trip_picker_item_order_new.xml`):** Single hero price (`id/price_currency` + `id/price_info` `NumberRollTextview` 28sp bold), `id/order_tag` (13sp category), `id/declare_text` (raw `"Fare"`), **3 addresses** (`id/trip_picker_item_t1_addr`, `id/trip_picker_item_t2_addr`, `id/trip_picker_item_t3_addr`, **16sp, maxLines=3, ellipsize=end** — handles pickup + stop + dropoff!), `id/passenger_tag` (`PassengerFlowLayout`), `id/strive_bargain` (`StriveBargainView`).
- **List container (`activity_trip_picker.xml`):** `id/trip_center_title` (`"Trip Lobby"` / `"Centro de viajes"`), `id/trip_picker_recycler`, `id/trip_picker_new_orders_tip_tv`, `id/trip_picker_item_filter` (`layout_trip_picker_operate_item.xml`).

## 4. SDUI Card Fields (`broad_order_card_ui2.xml` vs `ui3.xml`) & Car-vs-Moto Implications

| Field | `broad_order_card_ui2.xml` (upfront fare) | `broad_order_card_ui3.xml` (non-upfront) |
|---|---|---|
| Top alert banner | `tips_panel.{bg_color, icon_url, title (18sp boldItalic), font_color}` | Same (`18sp semi_bold`) |
| Rider + Category header | `passenger_info.{star_level, travel_frequency, title}` + divider + **`product_info.title` (16sp)** | Same |
| Rider badges | `passenger_info.labels[]` (`bg_color`, `icon_url`, `title` 12sp) | Same |
| Payment | `passenger_info.payment_view.{icon_url, title (16sp bold)}` | Same |
| Hero 44sp row | **`income_info.{driver_income_symbol (22sp), driver_income (44sp)}`** + optional `dynamic_price`, `income_fast_card`, `driver_new_price.{new_price_percents, top_title, new_price_title}` | **`map_detail.starting.{eta, eda}` (44sp + 22sp units)** — NO fare |
| Bonus / Tip row | `order_detail.reward_info[]`, `order_detail.short_tips` (maxLines=3) | Same |
| Pickup | `map_detail.starting.{eta, eda, title (maxLines=2)}` | `map_detail.starting.title` only (eta/eda already in hero) |
| Stops / Waypoints | **`map_detail.way_points_info.{icon_url, title (16sp bold)}`** | Same |
| Dropoff | `map_detail.destination.{eta, eda, title (maxLines=2)}` | Same |

- **Car vs Moto structural finding:** There are **zero separate `broadorder` or `trip_picker` XML layouts for Moto vs Car** (`99Pop`/`99Plus`/`99Comfort`/`99Moto`). Instead, the unified codebase switches dynamically via payload fields (`biz_type`, `product_id`, `car_level`, `car_level_list`, `vehicle_type` confirmed in `libapp.so`), rendering the category inside `product_info.title` (SDUI) / `id/order_type` (fallback XML) / `id/order_tag` (Trip Picker New) / `id/trip_picker_item_order_type` (Trip Picker Legacy).
- **Important practical differences for Car (`99Pop`/`99Plus`/`99 Negocia`):**
  1. Car `product_info.title` carries more text variants + rider `labels[]` can wrap (`flex-wrap="wrap"`), shifting the 44sp fare row vertically compared to concise Moto cards.
  2. `99 Negocia` adds `bargain_container` (horizontal quick-bid strip) + 51x48dp pencil button (`single_other`) + `dialog_bargain_input_amount_v2` (with `price_decrease`/`price_add`, comma-decimal `AmountDecimalEditText` `"30,89"`, and **`price_ipk` R$/km**!).
  3. Multi-stop rides insert `map_detail.way_points_info` (SDUI) or `trip_picker_item_t2_addr` + `trip_picker_item_t3_addr` (Trip Picker New, each up to 3 lines!).
  4. `tips_panel` / `id/warning` shifts the card top down with `margin-bottom="-10dp"`, and `driver_new_price` adds a right-aligned % badge over the 66dp fare row.
  5. Delivery (`Entrega` / `99Food`) uses `drv_pull_order_card_delivery_info_area` / `entrega_info_view_{list,detail}` / `dti_entrega_order_card_view` inside Flutter (extra delivery metadata area absent from ride offers).

## 5. Key Confirmed Strings (EN / ES / PT-BR fragments)

- `0x7f150e65` `global_app_name_pt`: `"99 Motorista"`
- `0x7f150999` `Global_Rider_0414_99Vamos_fastregistration_Machine_ElDf`: `"99 Driver"`
- `0x7f150b44` `borad_order_close`: EN `"No thanks"` | ES `"No, gracias"` *(PT `"Recusar"` confirmed in `libapp.so`)*
- `0x7f150683` `GDriver_car_Grab_orders_Byed`: EN `"Claim"` | ES `"Aceptar"`
- `0x7f15074f` `GDriver_pax_Premium_QfGL`: EN `"Bargain"` | ES `"Proponer"`
- `0x7f150684` `GDriver_car_List_Hall_LDam`: EN `"Trip Lobby"` | ES `"Centro de viajes"`
- `0x7f1506b3` `GDriver_drv_PEkf_DDst`: EN `"Try selecting multiple trips to get matched faster"` | ES `"Elige más de un viaje para conseguir uno más rápido."`
- `0x7f150d76` `driver_identity_fast_car`: EN `"DiDi Express"` | ES `"Express"`
- `0x7f1506e6` / `0x7f1506eb`: ES `"Zona de riesgo vial"`
- `0x7f151803` / `0x7f151804`: ES `"Llegaste a la %s parada"` / `"Llegaste a la parada"`
- Raw XML literals in `dialog_bargain_input_amount_v2.xml`: `"R$"`, `"30,89"`, `"-2"`, `"+2"`.
- Raw XML literals in `layout_trip_picker_item_order_new.xml`: `"Fare"`, `"New"`.

## 6. Still Requires Validation on Real Brazil `com.app99.driver` APK / Device

- Exact `pt-rBR` localized text for `99Pop`, `99Plus`, `99Comfort`, `99Moto`, `99 Negocia`, `Taxa99`, `Opções de Corridas`, `99Food`, and `Área de risco` (not present in `com.didiglobal.driver`'s `resources.arsc`; delivered via `com.app99.driver`'s `pt-rBR` table or server SDUI payload).
- Live `AccessibilityNodeInfo` tree exposure on Flutter-rendered offer cards (`OrderShowFlutterFrameLayout`) vs SDUI XML cards (`broad_order_card_ui2.xml`).
