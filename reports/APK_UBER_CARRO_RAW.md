# Uber Driver APK Raw Inspection (`com.ubercab.driver`)

> **Scope & Safety:** Read-only UI resource/layout/metadata inspection for AccessibilityService & OCR compatibility. All APKs/splits remain strictly under `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\uber\`. Zero production code modified. Zero CAPTCHA/Cloudflare bypass performed.

## 1. Artifact Provenance & Verification

- **Source / Clean Mirror (reusable for Wave 2):** `https://d.apkpure.com/b/XAPK/com.ubercab.driver?version=latest`
  - Redirected cleanly (HTTP 200, zero Cloudflare/CAPTCHA) to `data.winudf.com` (`tencent-cos`, `application/octet-stream`, 46.96s)
- **Mirrors Tried & Outcome:**
  - `adb devices -l`: no device connected
  - `https://ws75.aptoide.com/api/7/app/get/package_name=com.ubercab.driver`: HTTP 200, **stale** (`3.98.1`, `2016080101`, added `2018-04-03`) — skipped
  - `https://d.apkpure.com/b/XAPK/com.ubercab.driver?version=latest`: **HTTP 200, WORKING** (`4.610.10001` / `330716`)
  - `https://d.apkpure.com/b/APK/com.ubercab.driver?version=latest`: HTTP 200 (also serves XAPK)
  - `https://uber-driver.en.uptodown.com/android/download`: HTTP 404
  - `https://uber-driver.br.uptodown.com/android/download`: HTTP 404
  - `https://apkfab.com/uber-driver/com.ubercab.driver`: HTTP 403 (`cf-mitigated=challenge`) — abandoned immediately
  - `https://apkcombo.com/uber/com.ubercab.driver/download/apk`: HTTP 200 HTML (Cloudflare) — abandoned immediately
- **Downloaded File:** `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\uber\uber_driver_4.610.10001.xapk`
  - Size: `270,446,545` bytes
  - XAPK SHA-256: `81920E8D7B89CBC8C745669C5C7AB7A9DB04622E823462FF02EAF9E91745FA47`
- **Extracted Directory:** `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\uber\xapk_extracted\`
  - Base APK: `com.ubercab.driver.apk` (`219,020,862` bytes)
  - Base APK SHA-256: `EAD9F0AE1130BBFD06C05016F66C51A84A15E5B23C6E281EF24DDC19CD1B7E16`
  - Splits: `BarcodeScanner.apk`, `BarcodeScanner.config.arm64_v8a.apk`, `LiteRT.apk`, `LiteRT.config.arm64_v8a.apk`, `config.arm64_v8a.apk`, `config.xxhdpi.apk`
- **`aapt.exe dump badging`:**
  - `package`: `com.ubercab.driver`
  - `versionName`: `4.610.10001`
  - `versionCode`: `330716`
  - `minSdkVersion`: `29`, `targetSdkVersion`: `36`, `compileSdkVersion`: `36`
  - Relevant permissions in manifest: `SYSTEM_ALERT_WINDOW`, `HIDE_OVERLAY_WINDOWS`, `DETECT_SCREEN_CAPTURE`, `DETECT_SCREEN_RECORDING`
  - Includes `pt` / `pt-rBR` strings (`locales_name` contains `pt-BR`)
- **Archive Profile:**
  - `11,224` entries in base APK; **20 DEX files** (`classes.dex` .. `classes20.dex`)
  - **2,702** layout XMLs (`res/layout/*`), **non-obfuscated** resource names
  - **9,422** resource IDs in `resources.arsc`
  - Analysis outputs saved under `C:\Users\RuanF\AppData\Local\Temp\ligeirinho_apk_study\uber\analysis\`

## 2. UI Stack (Hybrid: XML Carbon + Programmatic EventCard V2 + SDUI/SDF + Jetpack Compose)

1. **Classic XML / Uber Carbon Views (`com.ubercab.ui.core.*`)**: Used for containers, toolbars, Reserve (`uda_*`) details screen, dispatch wrapper, job board shells, and `BaseMaterialButton` CTAs.
2. **Programmatic Server-Driven Card Engine (`com.ubercab.event_card_v2.*`)**: Live ride offer cards (Exclusive Dispatch & Trip Radar job items) are **NOT** static XML layouts with per-field IDs (`price`, `rating`, `pickup`, `dropoff`, `category`). Instead, `CardJobOfferViewV2` builds the card dynamically from server-driven element trees using reusable view classes:
   - `CardJobOfferViewV2` (root live offer card)
   - `CardClusterView` (grouped card sections)
   - `CardCoreInfoView` (primary fare/metric block)
   - `CardHorizontalElementListView` (horizontal badges/pills/metrics rows)
   - `CardVerticalElementListWithDividerView` (vertical rows with dividers)
   - `connected_element_list/CardConnectedElementListView` & `v2/CardConnectedElementListV2View` / `CardConnectedElementItemV2View` (pickup → stop(s) → dropoff connected timeline)
   - `CardPillView` (category/badge pills such as `UberX`, `Comfort`, `Black`, `Uber Moto`, `Exclusivo`, `Flash`, `Direct`)
   - `CardTextLabelView` (text labels for price, `/km`, rating, ETA, distance, addresses)
   - `CardIllustrationView` / `CardIllustrationV2View`
   - `CardOverlayView` (`res/layout/card_overlay_view.xml`)
   - `CardPulseView`
3. **SDUI / SDF (`DriverOfferItem$DriverOfferSduiItem`, `ub__upfront_offer_sdf_content_view.xml`)**: Trip Radar (`driveroffersjobboard`) supports both legacy EventCard items (`DriverOfferJobItem`) and server-driven SDF/SDUI items (`DriverOfferSduiItem`), with plugin points `DriverOffersJobBoardActionElementResolverPluginPoint` and `DriverOffersJobBoardDataBindingElementResolverPluginPoint`.
4. **Jetpack Compose (selective / growing)**: `META-INF/androidx.compose.*` present (foundation, material3, ui, constraintlayout-compose, lifecycle-runtime-compose). 12 XML layouts embed `ComposeView` (including `ub__upfront_offer_time_picker_view.xml`), and `driver_job_board_offers_entry_pill.xml` directly uses `com.uber.ui_compose_view.core.tag.BaseTag` (`@id/ub__driver_job_offers_pill_tag`).

> **Key Implication for Ligeirinho:** Because live Exclusive & Trip Radar offer cards use programmatic `event_card_v2` / SDUI elements without dedicated per-field resource IDs (`price`, `category`, `rating`, `pickup`, `dropoff`, `stops`), **OCR + spatial/text heuristics remain essential** and cannot be replaced by hardcoded View IDs for card inner fields.

## 3. Confirmed Layouts & View IDs (`com.ubercab.driver:id/...`)

### A. Live Dispatch Wrapper & Offer Actions
- `res/layout/dispatch_rib.xml` (`com.ubercab.dispatch.DispatchView`)
  - `0x7f0a0438` `com.ubercab.driver:id/container` (`match_parent` × `match_parent`)
  - `0x7f0a0efd` `com.ubercab.driver:id/primary_touch_area` (`ULinearLayout`, vertical, `match_parent` × `wrap_content`) — hosts dynamic offer card
  - `0x7f0a0f37` `com.ubercab.driver:id/pulse_view` (`PulseView`, `match_parent` × `match_parent`)
  - `0x7f0a10b3` `com.ubercab.driver:id/secondary_touch_area` (`ULinearLayout`, horizontal, `visibility=gone`, `wrap_content` × `wrap_content`)
  - `0x7f0a04a9` `com.ubercab.driver:id/decline_button_container` (`ULinearLayout`, `wrap_content` × `wrap_content`)
  - `0x7f0a051d` `com.ubercab.driver:id/dispatch_decline_button` (`UImageView`, `24dp` × `24dp`, `@dimen/ui__spacing_unit_3x`)
- `res/layout/dispatch_rib_card.xml` (`com.ubercab.carbon.core.dispatch.BasicDispatchView`) — same `container`, `primary_touch_area`, `pulse_view` (no `decline_button_container`)
- `res/layout/ub__offer_button.xml` (`merge`) → `0x7f0a0cb5` `com.ubercab.driver:id/offer_button` (`BaseMaterialButton`, `match_parent` × `wrap_content`)
- `res/layout/event_card_secondary_action_view.xml` (`BaseMaterialButton`, `wrap_content` × `wrap_content`, no ID)
- `res/layout/card_overlay_view.xml` (`com.ubercab.event_card_v2.CardOverlayView`)
  - `0x7f0a0ac9` `loading_content_overlay`, `0x7f0a0aca` `loading_indicator`, `0x7f0a0acd` `loading_message_text`, `0x7f0a0ace` `loading_message_text_switcher`
  - `0x7f0a0cb6` `offer_release_button` (`BaseMaterialButton`, `visibility=gone`)
  - `0x7f0a0b79` `message_content_overlay`
- `res/layout/card_interruption_offer.xml` (`CardInterruptionOfferView`)
  - `interruption_offer_image_container` (`64dp` × `64dp`), `interruption_offer_image`, `interruption_offer_title_container`/`text`, `interruption_offer_subtitle_container`/`text`, `interruption_offer_extrainfo_container`/`text`
- `res/layout/trip_alerts.xml` (`com.ubercab.trip_alerts.TripAlertsView`)
  - `0x7f0a143d` `trip_event_card_container` (`ULinearLayout`, `gravity=bottom`, `layout_alignParentBottom=true`, `match_parent` × `wrap_content`)
- `res/layout/dispatch_notification_expanded.xml`
  - `0x7f0a0520` `dispatch_notification_image` (`ImageView` — server/rendered image notification), `0x7f0a051f` `dispatch_notification_action_container`

### B. Trip Radar / Job Board (`driveroffersjobboard`)
- `res/layout/ub__driver_offers_job_board.xml`
  - `0x7f0a060b` `empty_state_view_base`
  - `0x7f0a055c` `driver_offers_job_board_recycler_view` (`ItemTrackableRecyclerView`, `match_parent` × `match_parent`)
  - `0x7f0a055e` `driver_offers_job_board_toolbar`, `0x7f0a055f` `driver_offers_job_board_toolbar_background`
  - `0x7f0a0fb8` `refresh_fab`, `0x7f0a03bd` `clear_expired_offers_button`
- `res/layout/ub__driver_offers_job_board_with_sidebar.xml` — adds `0x7f0a055b` `driver_offers_job_board_content_container`, `0x7f0a055d` `driver_offers_job_board_side_bar_container` (`0dp` × `match_parent`, `visibility=gone`)
- `res/layout/ub__driver_offers_job_board_overlay.xml` — `secondary_touch_area` containing `0x7f0a231b` `ub_driver_offers_overlay_offer_pill_view`, plus `primary_touch_area` and `driver_offers_job_board_recycler_view` (`match_parent` × `wrap_content`)
- `res/layout/ub__driver_offers_job_board_browse.xml` — `ub_driver_offers_browse_card_spacer`, `ub_driver_offers_browse_pill_container`, `ub_driver_offers_browse_offer_pill_view`, `ub_driver_offers_browse_card_refresh_button`
- `res/layout/ub__driver_offers_job_board_focus_mode.xml` — `primary_touch_area` (`match_parent` × `wrap_content`)
- `res/layout/driver_job_board_offers_entry_pill.xml` — `ub__driver_job_offers_pill_title`, `ub__driver_job_offers_pill_barrier`, `ub__driver_job_offers_pill_badge`, `ub__driver_job_offers_pill_tag` (**`com.uber.ui_compose_view.core.tag.BaseTag`**), `ub__driver_job_offers_speed_icon`
- `res/layout/ub__driver_offer_job_board_map_view.xml` — `offers_container` (`0x7f0a0cbc`), `ub_driver_offers_map_pill_container`, `ub_driver_offers_map_offer_pill_view`, `ub_driver_offers_map_card_refresh_button`
- `res/layout/ub__driver_offer_job_board_container.xml` — `container_toggle_view` (`0x7f0a043e`)

### C. Upfront Offer / Uber Reserve Fullscreen (`uda_*` — scheduled trips, NOT live dispatch card)
- `res/layout/ub__upfront_offer_details_fullscreen.xml` (`UpfrontOfferDetailsView`, scrollable full-screen):
  - Close / Toolbar: `uda_details_close_button`, `uda_details_toolbar_title`
  - Product/Time: `uda_details_time_text_view`, `uda_details_product_text_view`, `uda_details_fare_disclaimer`
  - Addresses: `uda_details_pickup_address_text_view`, `uda_details_dropoff_address_text_view`
  - Metrics: `uda_details_distance_text_view`, `uda_details_dot_text_view`, `uda_details_duration_text_view`
  - Rider: `uda_details_rider_name_text_view`, `uda_details_rider_details_subtitle`
  - Actions: `uda_details_accept_button` (`0x7f0a238f`), `uda_details_reject_button`, `uda_details_cancel_button`
- `res/layout/ub__upfront_offer_view_v2.xml` — configurable `RecyclerView` (`upfront_offer_configurable_details_recyclerview`), `upfront_offer_configurable_details_accept_button` (`0x7f0a23f8`), `upfront_offer_configurable_details_auditable_accept_button` (`0x7f0a23fa`), `ub__upfront_offer_sdf_container` (`0x7f0a21fe`)
- `res/layout/ub__upfront_offer_header.xml` — `ub__upfront_offer_header_title`, `ub__upfront_offer_header_auditable_title`, `ub__upfront_offer_header_subtitle`, `ub__upfront_offer_header_tags` (`UFlexboxLayout`)
- `res/layout/ub__upfront_offer_bundle.xml` — `ub__upfront_offer_bundle_static_container`, `collapsed_container`, `expanded_container`
- `res/layout/ub__upfront_offer_button.xml` — `upfront_offer_view_holder_button` (`0x7f0a23fe`)

### D. False Positive Ruled Out
- `res/layout/overlay_container.xml` contains `overlayToolbarTitle` and `mobilestudio_overlay_*` (latitude/speed debug HUD) — **NOT** the ride offer card overlay.

## 4. Responsive Sizing & Layout Flags Confirmed in APK

**Dimens (`resources.arsc`):**
- `driver_offers_browse_loading_focus_card_height` = `300dp`
- `driver_offers_browse_stack_primary_card_height` = `200dp`
- `driver_offers_browse_stack_gap_between_cards` = `10dp`
- `driver_offers_browse_stack_card_stroke` = `2dp`
- `driver_offers_job_board_toolbar_height` = `100dp`
- `trip_radar_side_bar_min_width` = `72dp`, `trip_radar_side_bar_max_width` = `88dp`
- `uda_details_map_card_height` = `172dp`, `uda_details_map_waypoint_banner_height` = `148dp`
- `upfront_offer_map_card_corner_radius` = `12dp`, `uda_details_bundled_offer_corner_radius` = `12dp`
- `ui__bottom_sheet_collapsed` = `88dp`, `ui__bottom_sheet_expanded` = `128dp`
- `ui__spacing_unit_3x` = `24dp` (`dispatch_decline_button` size)
- `carbon_ui__toolbar_height` = `64dp`, `carbon_ui__event_card_new_offer_indicator_padding` = `2dp`

**DEX Experiment/Layout Flags:**
- `offer_card_cap_to_max_height`, `offer_card_max_height_ratio`, `offer_card_scrollable_content_fix`, `offer_card_cluster_padding`, `offer_card_accept_button_click_delay_ms`, `offer_card_data_sensitivity`
- `trip_radar_footer_space_height_percentage`, `trip_radar_side_bar_enabled`, `trip_radar_side_bar_width_percentage`, `trip_radar_side_bar_min_width`, `trip_radar_side_bar_max_width`, `trip_radar_persistent_offers_enabled`, `trip_radar_mvt_enabled`

## 5. Carro vs. Moto Structural Differences

- **Confirmed in APK:** There is **NO separate XML layout, View ID set, or `CardJobOfferView` subclass** for `Uber Moto` vs `UberX`/`Comfort`/`Black`/`Flash`/`Direct`. Both use the exact same `dispatch_rib.xml` → `CardJobOfferViewV2` / `DriverOfferItem` (`DriverOfferJobItem` / `DriverOfferSduiItem`) rendering pipeline.
- Moto-specific resources found are **non-offer-card** items: onboarding strings (`driver_agency_not_enabled_button_v2_moto`, `modal_view_ready_for_first_trip_title_moto_v2` using NBSP `Uber\u00a0Moto`), safety checklist Lottie animations (`assets/moto_safety_*.json`, `assets/moto_courier_safety_bag_*.json`), and driving insights strings (`safety_driving_insights_*_moto`).
- **Implication:** Any visual difference between Carro and Moto offer cards (extra pills like `Comfort`, `Black`, `Prioridade`, `Ar-condicionado`, `Exclusivo`, stops, or different height/line counts) is **100% server-driven** inside `event_card_v2` / SDUI payloads (`CardPillView`, `CardClusterView`, `CardConnectedElementListV2View`).

## 6. Confirmed PT-BR Strings (Notable for Ligeirinho Normalization)

- `car_driver_offers_job_board_template_title` (`0x7f130410`): `"Radar de viagens"`
- `car_driver_offers_job_board_matching_sucess_alert_title` (`0x7f13040e`): `"Radar\u00a0de\u00a0viagens encontrado"` (**NBSP `\u00a0`!**)
- `car_driver_offers_job_board_template_expired_offer` (`0x7f13040f`): `"Solicitação vencida"`
- `driver_offers_job_board_overlay_pill_title` (`0x7f130a24`): `"Ver todas as solicitações"`
- `driver_offers_job_board_request_expired_message` (`0x7f130a25`): `"Esta solicitação não está mais disponível"`
- `driver_offers_job_board_new_requests_text` (`0x7f130a20`): `"Novas solicitações"`
- `event_card_overlay_matching` (`0x7f130be9`): `"Procurando…"`
- `accessibility_settings_library_easy_entrance_v_expect_uberx_comfort` (`0x7f130059`): `"Disponível para UberX e Uber\u00a0Comfort"` (**NBSP `\u00a0`!**)
- `accessibility_settings_library_easy_entrance_v2_toggle_subtitle` (`0x7f13004d`): `"Carros UberX e Comfort com assentos em uma altura confortável"`
- `modal_view_ready_for_first_trip_title_moto_v2` (`0x7f131366`): `"Tudo pronto para sua primeira viagem do Uber\u00a0Moto com um usuário de verdade?"` (**NBSP `\u00a0`!**)
- `leg_canceled_rider` (`0x7f13110f`): `"Usuário cancelou"`, `ub__message_rider_cancelled` (`0x7f132644`): `"O usuário cancelou"`, `alert_action_trip_cancelled_success_dialog_title` (`0x7f1300f1`): `"Viagem cancelada"`
- `ub__earner_trip_batch_scanner_scan_confirmation_stop_label` (`0x7f132317`): `"Parada %1$d"`
- `upfront_offer_pickup_label` (`0x7f132eba`): `"Partida"`, `upfront_offer_dropoff_label` (`0x7f132eb8`): `"Destino"`
- `uda_offer_details_reject_title` (`0x7f132df0`): `"Recusar"`, `ub__safety_bt_button_command_check_one_click_action` (`0x7f1329c3`): `"Aceitar viagem"`

*(Note: `"Aceitar"`, `"Tenho interesse"`, `"Est. de R$"`, `"UberX"`, `"Black"`, `"Flash"`, `"Direct"`, `"1 parada"` on live offer cards come primarily from server-driven payloads, not hardcoded in `resources.arsc`.)*
