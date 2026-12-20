# Relatório Consolidado — Adaptação Multi-Tela, Paridade Moto/Carro, Permissões OEM/Redmi e AWS Device Farm

**Branch:** `feat/expansao-multiplataforma` (base `e2f3877`, núcleo congelado de Moto em `d32cd15`)  
**Versão auditada:** `3.55` (`versionCode = 77`, `targetSdk = 36`)  
**Data:** 20/12/2026

> **Nota de conformidade:** Nenhuma referência a marca de concorrente foi adicionada em `app/src/` (`GIGU_HITS=0`). O comparativo factual com o GigU `1.3.15` aparece exclusivamente neste relatório técnico em `reports/`.

---

## 1. As 6 Melhorias de Adaptação e Flexibilidade Concluídas

1. **Métricas reais de janela (`WindowMetrics`)**  
   Em `UberAccessibilityService.kt`, `currentScreenSizePx()` consulta `WindowManager.currentWindowMetrics.bounds` (com fallback seguro para `resources.displayMetrics`), evitando leituras obsoletas de resolução em telas divididas, janelas flutuantes, tablets e modos paisagem. Também é usado em `resolveTopNonOverlayExactPackageForBeta()`, no cálculo de `rejectYFrac` e na heurística de mídia PiP.

2. **Crop seguro `SINGLE_99` em `DriverAdaptiveOcr`**  
   Em `DriverAdaptiveOcr.kt`, `computeSafeCrop(...)` passou a aceitar `nineNineWindowBounds` e `allowSingle99Crop`, isolando a janela da 99 quando o app está em modo exclusivo `SINGLE_99` (tela dividida ou flutuante). Em modo `DUAL` (Uber + 99 simultâneos), o quadro inteiro é preservado para nunca ocultar o outro app; em tela cheia, o recorte coincide com o frame completo.

3. **Tolerância horizontal em paisagem/split-screen (`recoverTallCardPrice`)**  
   Em `VehicleReaders.kt`, `recoverTallCardPrice(...)` trata `screenWidth > screenHeight` (paisagem ou split horizontal) flexibilizando o alinhamento horizontal entre o título e o valor monetário (`abs(priceBox.left - title.left) <= maxOf(title.width(), screenWidth / 3)`), mantendo as 5 evidências independentes (cabeçalho único compatível com a fonte, CTA de aceite único, taxa `R$/km` única dentro da faixa vertical, linha de valor `R$` única entre título e taxa, e coerência matemática `|preço/km - taxa| <= 0,08`). Em retrato, permanece a exigência estrita de sobreposição horizontal (`priceBox.left < title.right && priceBox.right > title.left`).

4. **Regex extras declarativas e seguras contra ReDoS**  
   - **Servidor (`server/lambda/index.mjs`):** `sanitizeSafeRegexList` aceita até 4 padrões por campo (`extraPriceRegexes`, `extraDistanceRegexes`, `extraDurationRegexes`), exige tamanho `3..80`, grupo de captura `(...)`, bloqueia lookbehinds (`(?<=`, `(?<!`), backreferences (`\1`–`\9`) e quantificadores aninhados, e valida compilação `RegExp(p, "i")`.
   - **App (`PlatformRulesStore.kt`, `PlatformProfiles.kt`, `PlatformTextParsing.kt`):** espelha a validação `isSafeDeclarativeRegex` ao carregar cache remoto e aplica `extraPriceRegexes`, `extraDistanceRegexes` e `extraDurationRegexes` em `DeliverySingleCardExtractor` e `InDriveExtractor`.
   - Coberto por `server/lambda/server.test.mjs` (`regras declarativas remotas (/v1/platform-rules)`) e por `DeviceFarmSmokeTest.vehicleSwitchAndMultiplatformRuntimeWork` no runtime Android real (`rules_json` versão 9 rejeitando `(a+)+`).

5. **Listas multi-oferta de delivery e pacotes (bundle) Lady Driver**  
   - **`DeliverySingleCardExtractor.kt`:** adiciona `extractMultiOfferDeliveryList(...)` para detectar listas com múltiplas rotas/pedidos (ex.: *ROTAS DISPONÍVEIS* no iFood e Billboard no Keeta), separando CTAs verticalmente distintos (`>= 120 px`) e ignorando linhas de saldo/cabeçalho.
   - **`MultiCardListExtractor.kt` (`WhiteLabelRideExtractor`):** anota ofertas de pacotes multi-corrida (`MULTI_RIDE_BUNDLE_REGEX`, ex.: pacotes *"3 viagens"* da Lady Driver) com `orderCount`, `isStackedOrder = true` e aviso explícito `"Pacote com N viagens (valor total do pacote)"`.

6. **Apps regionais white-label escolhidos pelo usuário**  
   - **`PlatformObserverRuntime.kt` (`PlatformReaderSettings`):** permite vincular manualmente até 15 pacotes regionais (`addCustomRegionalPackage`, `removeCustomRegionalPackage`, `getCustomRegionalBindings`, `applyCustomRegionalBindings`) exclusivamente às famílias `MACHINE_WL` ou `FABRICA704_WL`, com validação por `SAFE_PACKAGE_REGEX`, bloqueio de pacotes protegidos/próprios/sistema/conhecidos (`isDisallowedCustomPackage`) e registro do último pacote externo elegível (`recordLastExternalPackage`).
   - **`UberAccessibilityService.kt`:** recompõe `betaCoordinator` automaticamente quando `betaCoordinatorRegionalSig` muda, aplicando `settings.applyCustomRegionalBindings(...)` ao registro de plataformas.
   - **`V7Ajustes.kt` / `UI`:** controles integrados para gerenciar vínculos regionais sem depender de `QUERY_ALL_PACKAGES`.

---

## 2. Paridade Moto/Carro Estendida com Helpers Compartilhados

Para estender as melhorias ao perfil **Moto** sem violar o congelamento dos 24 arquivos críticos de produção (`d32cd15`):

- **Helpers compartilhados em `vehicle/VehicleReaders.kt`:**
  - `normalizeUnicodeSpaces(...)`: converte espaços não quebráveis Unicode (`\u00A0`, `\u2007`, `\u202F`) em `' '` antes do parser legado.
  - `SHARED_UNIT_RATE_LINE_REGEX`: aceita `R$/km` e `R$ ... por km`.
  - `recoverTallCardPrice(..., headerRegex)`: lógica única reaproveitada por Moto e Carro.
  - `DriverLayout.Original` convertido para `open class` para permitir especialização segura.
- **Moto (`vehicle/MotoReaders.kt`):**
  - `MotoEnhancedLayout : DriverLayout.Original()` aplicado para Uber e 99 na Moto com `MOTO_HEADER_REGEX` (`Uber Moto`/`Moto Flash`/`Flash`/`Envios`/`99 Moto`/`99 Entrega`/`99 Negocia`), mantendo as categorias exclusivas de carro isoladas em `CarroReaders.kt` (`CAR_HEADER_REGEX`).
  - Normaliza NBSP antes de delegar aos módulos congelados (`UberCaptureModule` / `NineNineCaptureModule`) — corrigindo leituras como `"Uber\u00A0Moto"` e `"R$\u00A014,90"`.
  - Só invoca `recoverTallCardPrice` quando `original.isRideOffer && original.ridePrice == null`; nunca sobrescreve um preço já lido pelo núcleo congelado.
  - Os 10 extratores multiplataforma em Moto e Carro compartilham as mesmas implementações (instâncias independentes por veículo).
- **Carro (`vehicle/CarroReaders.kt`):** refatorado para reutilizar os helpers de `VehicleReaders.kt` sem duplicação.
- **Crop `SINGLE_99` e toggle independente (`UberAccessibilityService.kt` + `ConfigRepository.kt`):**
  - `allowSingle99Crop = true` habilitado para **ambos** `MOTO` e `CARRO`.
  - `ConfigRepository.adaptiveDriverOcrEnabled` mantém default independente por veículo: **`false` para `MOTO`** (preservando latência validada em campo) e **`true` para `CARRO`**.
- **Integridade do núcleo congelado:** `FROZEN_MODIFIED=0` (vs `d32cd15`) e `StableFreezeTest` **PASS** (24/24 arquivos SHA-256 idênticos).

---

## 3. Diagnóstico e Solução do Botão de Permissão sem Efeito no Redmi/Xiaomi

### Causas raiz identificadas
1. Falta de `:settings:show_fragment_args` (`Bundle`) junto com `:settings:fragment_args_key`, e ausência de fallback `ACTION_ACCESSIBILITY_SETTINGS` limpo (sem extras).
2. Em Xiaomi/Redmi/POCO (MIUI/HyperOS), o **PowerKeeper** frequentemente engole `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` sem abrir nenhuma tela — gerando a percepção de botão "morto".
3. `MainActivity` chamava `startActivity(Intent(ACTION_MANAGE_OVERLAY_PERMISSION, ...))` diretamente, sem cadeia de fallback nem captura de erro.
4. `SetupChecks.open(...)` descartava feedback visual quando caía no fallback genérico ou falhava.
5. Negação permanente de permissões de runtime (`POST_NOTIFICATIONS`, `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`): quando o Android suprime o diálogo do sistema, tocar no botão parece não ter efeito.
6. `brandGuide()` verificava apenas `Build.MANUFACTURER` (perdendo `Build.BRAND` `"Redmi"`/`"POCO"` e propriedades `ro.miui.ui.version.name` / `ro.mi.os.version.name`) e instruía apenas "3 pontinhos" mesmo no HyperOS (onde *Permitir configurações restritas* fica no final de *Informações do app*).
7. Ausência de `<queries>` específicos para pacotes de gerenciamento OEM no `AndroidManifest.xml` (Android 11+).

### Comparativo factual: GigU 1.3.15 vs Implementação Independente do Ligeirinho

| Aspecto | Observado no GigU 1.3.15 (`lq0.v`, `ey4`, `b95`) | Implementação independente no Ligeirinho |
|---|---|---|
| **Acessibilidade + destaque** | Usa `ACTION_ACCESSIBILITY_SETTINGS` com ambos `:settings:fragment_args_key` e `:settings:show_fragment_args` (`Bundle`), seguido de fallback sem extras. | `OemSettingsNavigator.accessibilityIntents(...)` envia (1) action + ambos os extras (`Bundle`), (2) `ACTION_ACCESSIBILITY_SETTINGS` limpo, (3) `ACTION_SETTINGS`. |
| **Bateria Xiaomi/Redmi/POCO** | Atalho direto via `com.miui.securitycenter` para evitar silêncio do sistema. | `OemSettingsNavigator.batteryIntents(...)` evita `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` na frente e tenta (1) `com.miui.powerkeeper/.ui.HiddenAppsConfigActivity` (`package_name`, `package_label`), (2) `ACTION_APPLICATION_DETAILS_SETTINGS`, (3) `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`, (4) `com.miui.securitycenter/...AutoStartManagementActivity`, (5) `ACTION_SETTINGS`. |
| **Bateria Motorola** | Fallback com `ACTION_SETTINGS` + `:settings:fragment_args_key="top_level_battery"` + `:settings:show_fragment_args`. | `OemSettingsNavigator.batteryIntents(...)` para `MOTOROLA` inclui `ACTION_SETTINGS` com `FRAGMENT_KEY_TOP_LEVEL_BATTERY` (`"top_level_battery"`) e `Bundle` antes do fallback genérico. |
| **Sobreposição / Notificação / App Details** | Cadeia defensiva por OEM. | `overlayIntents`, `notificationIntents` (`EXTRA_APP_PACKAGE`, `app_package`, `app_uid`), `appDetailsIntents`, `developerOptionsIntents` (`toggle_adb_wireless`), `aboutPhoneIntents` (`build_number`) e `wifiIntents`. `MainActivity` migrado para `SetupChecks.open(..., overlayIntents(this))`. |
| **Detecção de OEM & HyperOS** | Checagem de fabricante e MIUI/HyperOS. | `OemSettingsNavigator.DeviceInfo` lê `MANUFACTURER`, `BRAND`, `DISPLAY`, `ro.miui.ui.version.name` e `ro.mi.os.version.name` (reflexão segura com fallback `""`), classificando 8 famílias (`XIAOMI_MIUI_HYPEROS`, `SAMSUNG`, `MOTOROLA`, `OPPO_REALME_ONEPLUS`, `HUAWEI_HONOR`, `VIVO_IQOO`, `PIXEL_AOSP`, `OTHER`) e `isHyperOs`. |
| **Negação permanente em runtime** | Redirecionamento às configurações quando bloqueado pelo SO. | Em `MainActivity.kt` e `SetupWizardActivity.kt`, detecta `!shouldShowRequestPermissionRationale(...)` após recusa prévia / resposta imediata (`< 400 ms`) e redireciona para `notificationIntents` ou `appDetailsIntents` com `Toast` orientativo, sem loop nem redirecionamento na 1ª recusa. |
| **Guia por marca + botão OEM** | Instruções adaptadas por fabricante. | `BrandGuide` enriquecido com `family`, `accessibilityPath`, `restrictedPath` (distinguindo HyperOS vs MIUI/AOSP) e `needsOemBackgroundButton`. `V7Ajustes.kt` e `SetupWizardActivity.kt` exibem botão tonal extra para `oemBackgroundIntents` (`com.miui.securitycenter` em Xiaomi/Redmi/POCO) e `SetupChecks.open(..., fallbackHint)` exibe `Toast.LENGTH_LONG` se cair em `ACTION_SETTINGS` genérico ou nada abrir. |
| **Visibilidade de pacotes (`AndroidManifest.xml`)** | `<queries>` explícitos sem `QUERY_ALL_PACKAGES`. | `<queries>` seguros adicionados apenas para `com.miui.securitycenter`, `com.miui.powerkeeper`, `com.coloros.safecenter`, `com.oplus.battery`, `com.huawei.systemmanager`, `com.iqoo.secure` e `com.vivo.permissionmanager` (`QAP_COUNT=0`). |

---

## 4. Resultados Reais no AWS Device Farm (`us-west-2`)

Execução real em nuvem com o app (`app-sideload-debug.apk`) e suite instrumentada `app/src/androidTest/java/com/ligeirinho/filtrocorridas/DeviceFarmSmokeTest.kt` (`app-sideload-debug-androidTest.apk`).

- **Project (`Ligeirinho`):** `arn:aws:devicefarm:us-west-2:540555871052:project:492d90e1-0612-492e-a600-621e4811f202`
- **Device Pool (`Ligeirinho-MultiScreen-4Devices`):** `arn:aws:devicefarm:us-west-2:540555871052:devicepool:492d90e1-0612-492e-a600-621e4811f202/cfb06427-ed27-42c5-9999-bebeffc0e97a`
- **App Upload ARN:** `arn:aws:devicefarm:us-west-2:540555871052:upload:492d90e1-0612-492e-a600-621e4811f202/67e9af3e-2606-4a4b-aab0-5f55754cddaa`
- **Test Upload ARN:** `arn:aws:devicefarm:us-west-2:540555871052:upload:492d90e1-0612-492e-a600-621e4811f202/540e521b-2796-4f8e-8840-253fbd6fe5ff`
- **Run (`Ligeirinho-MultiScreen-Smoke`):** `arn:aws:devicefarm:us-west-2:540555871052:run:492d90e1-0612-492e-a600-621e4811f202/85b3608f-4724-46a6-b9b0-d2def963fcc1`
- **Janela da execução:** `2026-12-20T06:42:50-03:00` → `2026-12-20T06:44:37-03:00`
- **Resultado global:** **`COMPLETED` / `PASSED` — `24/24` testes passados** (`4/4` jobs, `0` falhas, `0` avisos, `0` erros, `0` pulados) — inclui `Setup Test` + 4 smoke tests + `Teardown Test` por aparelho.
- **Consumo de minutos (`METERED`):** **`1,93 min` metered / `2,71 min` total** (`0,0` unmetered).
- **Evidência JSON local (fora do repo):** `%LOCALAPPDATA%\Temp\ligeirinho_devicefarm_result.json`.

| Aparelho | Formato | Resolução / DPI | OS (API) | Smoke Tests (4/4) | Total (c/ Setup+Teardown) | Minutos (Total / Metered) |
|---|---|---|---|---|---|---|
| Google Pixel 9 Pro XL | `PHONE` | `1008×2244` / `360` | Android 17 (37) | PASS (`4/4`) | `6/6 PASS` | `0.67` / `0.47` |
| Google Pixel 8a | `PHONE` | `1080×2400` / `420` | Android 17 (37) | PASS (`4/4`) | `6/6 PASS` | `0.73` / `0.52` |
| Google Pixel 6 Pro (Unlocked) | `PHONE` | `1440×3120` / `560` | Android 17 (37) | PASS (`4/4`) | `6/6 PASS` | `0.67` / `0.49` |
| Google Pixel Tablet | `TABLET` | `1600×2560` / `320` | Android 17 (37) | PASS (`4/4`) | `6/6 PASS` | `0.64` / `0.45` |

**Testes instrumentados validados nos 4 aparelhos:**
1. `appLaunchesAndRendersWindowMetrics` — abre `MainActivity` (ou redireciona para `OnboardingActivity`) com `decorView > 0` e lê `currentWindowMetrics.bounds` e `densityDpi`.
2. `setupWizardRendersAndDisplaysBrandGuide` — renderiza `SetupWizardActivity` e valida `brand`, `accessibilityPath` e `restrictedPath` não vazios.
3. `allPermissionIntentChainsResolveOnRealOs` — confirma que todas as 9 cadeias de intents de permissão possuem ao menos 1 `Intent` resolvível no `PackageManager` real do Android 17.
4. `vehicleSwitchAndMultiplatformRuntimeWork` — alterna `MOTO ↔ CARRO` no `ConfigRepository` (restaurando o estado em `finally`), valida os 10 extratores por perfil, leitura NBSP em `MotoEnhancedLayout` (`R$ 14,90`), bloqueio por perfil divergente e sanitização ReDoS do `PlatformRulesStore` no runtime Android real.

> **Transparência sobre hardware Xiaomi/Redmi:** o catálogo público Android da AWS Device Farm em `us-west-2` disponibiliza **15 aparelhos Android**, todos da família **Google Pixel / Pixel Tablet**, e **0 aparelhos físicos Xiaomi / Redmi / POCO**. Portanto, o roteamento específico de Redmi/MIUI/HyperOS (`PowerKeeper`, `SecurityCenter`, `isHyperOs`, caminhos de `BrandGuide`) está validado via testes unitários JVM (`OemSettingsNavigatorTest` `12/12 PASS`) e a resolução das cadeias padrão está validada em OS real Android 17 (`4/4` aparelhos). Recomenda-se apenas uma conferência visual rápida dos botões em um aparelho físico Redmi/Xiaomi para validar a abertura direta das telas proprietárias do PowerKeeper/SecurityCenter na versão local da MIUI/HyperOS.

---

## 5. Resumo Final das Verificações

### Auditoria de higiene
| Verificação | Resultado |
|---|---|
| Arquivos congelados de Moto alterados vs `d32cd15` (`StableFreezeTest.kt`) | **`FROZEN_MODIFIED=0`** (`24/24` idênticos) |
| Ocorrências de `gigu` (case-insensitive) em `app/src/` | **`GIGU_HITS=0`** |
| Arquivos com `beta` no nome em `app/src/` | **`BETA_FILES=0`** |
| `QUERY_ALL_PACKAGES` em `app/src/main/AndroidManifest.xml` | **`QAP_COUNT=0`** |
| APKs/AABs rastreados no git (`git ls-files '*.apk' '*.aab'`) | **`0`** |

### Suítes automatizadas
| Suíte | Resultado |
|---|---|
| `:app:testSideloadDebugUnitTest` | **`576` passados, `7` pulados, `0` falhas, `0` erros** (`77` suítes, `583` casos) |
| `:app:testPlayDebugUnitTest` | **`576` passados, `7` pulados, `0` falhas, `0` erros** (`77` suítes, `583` casos) |
| Destaques JUnit (inclusos acima) | `AdaptationAndFlexibilityTest` `10/10`, `ApkAuditFixesTest` `8/8`, `OemSettingsNavigatorTest` `12/12`, `VehicleModularizationTest` `7/7`, `StableFreezeTest` `1/1` (`24/24` SHA-256) |
| `node --test server/lambda/server.test.mjs tools/test_landing.mjs` | **`52/52 PASS`** (`0` falhas) |
| `python -m unittest tools/test_lab.py` | **`11/11 PASS`** (`OK`) |

*(Os 7 testes pulados em ambos os flavors são auditorias de replay/live que exigem dados locais ou acesso em tempo real: `LogReplayTest` [3], `RealShiftReplayV2Test` [1], `RealShiftReplayV3Test` [1], `RealTransitLiveAuditTest` [1], `ValidacaoOlariaTest` [1].)*

### Builds assinados de release e auditoria `check-apk`
Comando: `:app:assembleSideloadRelease :app:bundlePlayRelease --no-daemon` — **`BUILD SUCCESSFUL`**.

| Artefato | Caminho | Tamanho | SHA-256 | `python tools/lab.py check-apk --expect-release` |
|---|---|---|---|---|
| **APK `sideloadRelease`** | `app/build/outputs/apk/sideload/release/app-sideload-release.apk` | `31.571.260 B` (`30,11 MB`) | `37C35BCC1484F6CDA8BFE26C53FD3249D2257C713E9353102AB36E69F7C5D8E7` | **OK (APK)** — `versionName=3.55 versionCode=77 LiveSimulatorActivity=False elfCount=8 zipalign=True` |
| **AAB `playRelease`** | `app/build/outputs/bundle/playRelease/app-play-release.aab` | `26.358.349 B` (`25,14 MB`) | `F53D7FCFBA03270A51348BB8335618A354C70012DCB27EFE7A9D4DA093891BFE` | **OK (AAB)** — `versionName=3.55 versionCode=77 LiveSimulatorActivity=False elfCount=16 BundleConfig.pb enabled=True alignment=PAGE_ALIGNMENT_16K` |
