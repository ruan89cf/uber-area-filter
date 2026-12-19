# Equivalência Técnica Validada — Ligeirinho × GigU (1.3.5 e 1.3.15)

**Data da auditoria final:** 19/12/2026  
**Natureza:** Revisão profunda estritamente *read-only* sobre código de produção, configurações do aparelho e contas de motorista (zero código de produção alterado).

## Fontes e Escopo Inspecionados Diretamente

- **Ligeirinho (código-fonte local):** `com.ligeirinho.filtrocorridas`, `v3.55` (`versionCode = 77`, `minSdk = 30`, `targetSdk = 36`, `compileSdk = 37`) em `app/src/main/java/com/ligeirinho/filtrocorridas/`, `app/build.gradle.kts`, `app/src/main/res/xml/accessibility_service_config.xml`, `server/lambda/index.mjs` e suítes JUnit (`455` casos) + Node (`49` casos). No aparelho (inspeção anterior via ADB), estava instalada a `v3.53` (`versionCode = 75`).
- **GigU 1.3.5 (estático completo):** `co.gigu.app` (`versionCode = 1305`), `base.zip`, `classes.dex`, `classes2.dex` (`20.039` classes), `split_config.arm64_v8a.apk`, `AndroidManifest.xml`, `resources.arsc`, `libapp.so`, `libcore.so`.
- **GigU 1.3.15 (estático completo + capturas do aparelho):** `co.gigu.app` (`versionCode = 1315`), `base.apk` (SHA-256 `092A07F7512B66FA512456EA29ED068603D981FDE557C66C797E234C99816605`), `classes.dex`, `classes2.dex`, `split_config.arm64_v8a.apk`, `resources.arsc`, `libapp.so`, além das 4 capturas em `reports/gigu_1315/` (`apps.png`, `card.png`, `automacoes.png`, `exemplo.png`), de `reports/gigu_1315/exemplos.csv` e da captura adicional do Caso #8 salva em `%TEMP%\gigudiscovery1315\screen.png`.
- **Artefatos de revisão anteriores:** `reports/GIGU_DESCOBERTA.md`, `reports/gigu_1315/INSPECAO.md`, `reports/MATRIZ_SUPORTE_BETA.md`, `reports/REVISAO_AUDITORIA_GEMINI.md` e XMLs de execução de testes (`build.log`, `node.log`, `EquivalenciaProbeTest.xml`, `AuditoriaGeminiProbeTest.xml`, `PerfilProbeTest.xml`).
- **Status ADB nesta rodada final:** aparelho **não conectado** no momento da rechecagem (`adb devices` vazio); todas as observações ao vivo do Moto G86 5G (`1220×2712`, Android 17 / API 37, `450 dpi`, `font_scale = 1.0`) referem-se à sessão read-only anterior já documentada e validada.

## Legendas

**Vantagem técnica comparativa:**
- 🟢 Ligeirinho apresenta vantagem técnica identificada.
- 🟠 GigU apresenta vantagem técnica identificada.
- 🔵 Tecnologias equivalentes, semelhantes ou complementares.
- ⚪ Evidência insuficiente / precisa de medição comparativa ou teste em campo.

**Classificação estrita de evidência:**
- `[Confirmado no código]` — comprovado no código-fonte do Ligeirinho v3.55 ou no bytecode DEX/recursos do GigU (`1.3.5` e/ou `1.3.15`).
- `[Confirmado em execução]` — comprovado em execução ao vivo no Moto G86 5G (ADB read-only) ou nas capturas/CSV reais de `reports/gigu_1315/`.
- `[Confirmado em teste automatizado]` — comprovado em execução JUnit/Gradle ou Node test runner.
- `[Confirmado em utilização real]` — validado pelo proprietário em uso real de rua (**apenas Uber Moto e 99 Moto**; **Carro nunca foi validado em campo**).
- `[Hipótese técnica]` — inferência de engenharia fundamentada ou fonte pública web sujeita a validação real.
- `[Precisa de teste / Informação ainda desconhecida]` — lacuna sem medição/observação direta (nunca tratada como fato).

---

## 0. Principais Descobertas Novas desta Revisão Profunda e Correções ao Rascunho

### 0.1 O que Escapou nas Análises Anteriores (Achados Inéditos no Diff GigU `1.3.5 → 1.3.15` e no Ligeirinho)

1. **`CdgScreenshotSettings` nasceu exatamente entre `1.3.5` e `1.3.15` (`[Confirmado no código 1.3.15]`):**
   - Na `1.3.5`, a classe não existe (`0` ocorrências; o auto-print era só um booleano `printEnabled`).
   - Na `1.3.15`, `Lco/gigu/app/services/cdg/data/CdgScreenshotSettings;` é a **única nova classe de dados CDG** adicionada no pacote `services/cdg/data/`: implementa máscara de bits (`GREEN = 1`, `YELLOW = 2`, `RED = 4`, `ALL = 7`) com `shouldSave(semaphore)` chamada em `CdgServices.b` (`pc 0x04f6–0x0514`), viabilizando o **Print Automático por classificação de cor**.
2. **A verdadeira função das threads `cdg-captures` e `cdg-capture-ret` na `1.3.15` (`[Confirmado no código 1.3.15]`):**
   - No DEX da `1.3.15` (`Llm0;` + `Ljn0;`), os nomes completos são **`cdg-captures`**, **`cdg-capture-writer`** e **`cdg-capture-retention`** (truncado pelo kernel Linux para 15 chars como `cdg-capture-ret`).
   - **Elas NÃO são uma reescrita do `takeScreenshot` de leitura de ofertas:** são o novo subsistema de **galeria de prints, persistência SQLite (`captures` / `capture_keeps`), retenção/exclusão automática e recuperação de prints antigos (`GigU Screenshots` / `Pictures/Screenshots`)** introduzido na `1.3.15`.
3. **GigU NÃO recorta a janela quando o app está em tela cheia (`[Confirmado no código 1.3.5 e 1.3.15]`):**
   - No bytecode de `CdgServices.u` (`pc 0x0068–0x0077` em `1.3.15` e `pc 0x006b–0x007a` em `1.3.5`), quando `target.getSlot() == Lqo.d` (`FULL`, isto é, `appBounds.width() >= 0.85 * screenW` — o caso padrão em tela cheia e também em split-screen vertical retrato), o GigU **pula `Rect.intersect` e passa o screenshot inteiro `(0, 0, bitmapW, bitmapH)`** para o SAD, resize e OCR!
   - O recorte estrito por `appBounds` só acontece quando `slot != FULL` (`LEFT`/`CENTER`/`RIGHT`: janela flutuante estreita ou split-screen horizontal).
4. **Por que a borda do GigU ficou VERDE mesmo com 1 ou 2 métricas AMARELAS (`[Confirmado no código 1.3.15]` + `[Confirmado em execução]`):**
   - Tanto em `reports/gigu_1315/exemplo.png` (Caso #1: `R$/km 1,73` amarelo + `R$/h 52,72` verde + `Nota 4,92` verde) quanto em `%TEMP%\gigudiscovery1315\screen.png` (Caso #8: `R$/km 1,79` amarelo + `Nota 4,86` amarela + `R$/h 42,08` verde), a borda externa do card permaneceu **VERDE**.
   - No bytecode de `CdgResult.forPreview` (`pc 0x00d8–0x0119`), a cor da borda no modo Teste considera **apenas `R$/km` e `R$/h`** (`paxNota` **não** entra na conta): atribui `G = 2`, `Y = 1`, `R = 0` e, com ambos os indicadores ligados, retorna **Verde** para `soma >= 3` (`G+G` ou **`G+Y`**), **Amarelo** para `soma == 2` (`Y+Y` ou `G+R`) e **Vermelho** para `soma <= 1` (`Y+R` ou `R+R`). Em ofertas reais, `semaphore` vem do script Lua remoto (`RESULT.semaphore`), podendo ser forçado para `"R"` por `CdgMinimumFareRule`. No Ligeirinho, ao contrário, **qualquer filtro violado marca `BAD` (vermelho)**.
5. **Paletas para daltonismo e saudação automática na mensagem ao passageiro (`[Confirmado no código 1.3.15]`):**
   - `PigeonMessages$CdgSemaphoreColorSchemeConfig` oferece 4 esquemas de acessibilidade visual: `NORMAL`, `PROTANOPIA`, `DEUTERANOPIA`, `TRITANOPIA`.
   - Em `op0` + `lq0.z`, quando `messagePaxEnabled == true`, o GigU substitui `#` na mensagem pela saudação da hora (`Bom dia` / `Boa tarde` / `Boa noite`, em PT/EN/ES/FR) e grava no `ClipboardManager` (`setPrimaryClip`) ao ler a oferta.
6. **Diferença matemática que afeta diretamente o motorista nos mesmos 8 exemplos (`[Confirmado no código]` + `[Confirmado em teste automatizado]`):**
   - Mesmo lendo exatamente os mesmos números da oferta, o GigU calcula `R$/h` bruto puro (`Valor / Min_card × 60`), enquanto o Ligeirinho soma tempo de espera + paradas (`+2 min` + `+2 min/parada` na Uber) e, por padrão, filtra por `R$/h líquido` descontando combustível — causando diferenças de **−3,7% a −23,1% no bruto** e até **−52,45% no Carro líquido** (ver Seção 12).

### 0.2 Tabela de Correções Aplicadas ao Rascunho Original (Seções 1 a 11)

| Seção / Item do rascunho | O que dizia o rascunho | Correção validada no código / bytecode | Evidência exata |
|---|---|---|---|
| **Sec. 2 — Gatilhos configuráveis por View ID** | Ligeirinho: `Parcial` | Corrigido para **`❌ Não possui`** (`flagReportViewIds` existe só no XML; `0` leituras de `viewIdResourceName` em todo Kotlin). | `accessibility_service_config.xml:5`; grep `app/src/main/java/**/*.kt` `[Confirmado no código]` |
| **Sec. 2 — Recorte antes do OCR** | GigU: `Recorte por janela` | Precisado para **`Condicional: tela inteira em FULL (w≥85%); recorte por janela fora de FULL`** (`LEFT`/`CENTER`/`RIGHT`). | `CdgServices.u` (`pc 0x0068–0x0077`) em `1.3.5` e `1.3.15` `[Confirmado no código]` |
| **Sec. 3 — Adaptação à fonte ampliada** | Ligeirinho: `Heurísticas existentes` | Corrigido para **`Parcial (só no overlay próprio; OCR não consulta fontScale e trunca endereços >3 linhas)`**. | `OverlayManager.kt:651`, `CardLayoutMetrics.kt:105`, `UberCaptureModule.kt:982`, `RideOfferParser.kt:1654` `[Confirmado no código]` |
| **Sec. 3 — Compatibilidade com tema escuro** | GigU: `Precisa de validação` (`⚪`) | Precisado: GigU **não** depende de cor de fundo do card (apenas OCR + SAD grayscale), enquanto Ligeirinho mantém OCR/nós mas falha nos **detectores de pixel** fora do tema esperado (`RGB>244` Uber / `#242830` 99) — ambos ainda precisam de teste real em campo (`⚪` em campo, `🟠` na arquitetura de leitura). | `UberCaptureModule.kt:648-750`, `RideOfferParser.kt:882-972`, `Luz9;.G` (`1.3.5`) / `Lpq;.H` (`1.3.15`) `[Confirmado no código]` |
| **Sec. 4 — Economia durante corridas** | GigU: `Mecanismos próprios identificados` (`🔵`) | Corrigido para **`Parcial/indireta (sem detecção de estado de corrida; usa só tela apagada + triggerViewIds + SAD)`**; no Ligeirinho, anotar que `batterySaverInRide` (`1500 ms`) é **opcional (`false` de fábrica)** e tela apagada sempre pausa OCR (`3000 ms`). | `CdgServices.l` (`PowerManager.isInteractive`, `pc 0x0068`), `FilterConfig.kt:54`, `UberAccessibilityService.kt:909-926` `[Confirmado no código]` |
| **Sec. 6 — Metas diferentes entre Uber e 99** | Ligeirinho: `✅` | Precisado para **`Parcial (apenas R$/h separado; R$/km, valor mín., nota e distâncias são únicos)`**. | `FilterConfig.kt:111-116,341-346` `[Confirmado no código]` |
| **Sec. 7 — Sons personalizados por classificação** | Ligeirinho: `Parcial` | Corrigido para **`❌ Não possui (apenas bi-bipe + TTS fixos para alerta de rota/trânsito pior)`**. | `voice/RouteAlertPlayer.kt:20-308` `[Confirmado no código]` |
| **Sec. 7 — Resumo falado da corrida** | Ligeirinho: `✅` (`🔵`) | Precisado para **`Parcial/condicional`** (exige Vosk + microfone + Plano Profissional + oferta manual; sem seleção por cor nem velocidade de fala na UI) → Badge ajustado para **`🟠`**. | `FilterConfig.kt:156-158`, `UberAccessibilityService.kt:5175-5226`, `CdgVoiceSettings` `[Confirmado no código]` |
| **Sec. 7 — Captura automática de ofertas** | Ligeirinho: `✅` | Confirmado em **AMBOS os flavors (`sideload` e `play`)** (`saveRideScreenshotsEnabled` + composição com card na galeria; só `captures.jsonl` e pasta externa USB são sideload-only). No GigU `1.3.15`, ganha filtro por cor (`CdgScreenshotSettings`) + retenção automática. | `ConfigRepository.kt:1319-1387`, `V7Ganhos.kt:239`, `CdgScreenshotSettings` (`1.3.15`) `[Confirmado no código]` |
| **Sec. 8 — Lucro por hora selecionável** | Ligeirinho: `Parcial` (`🟠`) | Esclarecido: Ligeirinho **calcula, exibe no Hero (`R$/h líq.`) e filtra por padrão (`useNetHourlyRate = true`)**; é parcial apenas por descontar só combustível (sem manutenção) e substituir o bruto no slot → Badge ajustado para **`🔵`**. | `FuelCalculator.kt:96-114`, `FilterConfig.kt:131`, `RideCardBuilder.kt:206-216` `[Confirmado no código]` |
| **Sec. 8 — Semáforo individual por indicador** | Ligeirinho: `Parcial` (`🟠`) | Esclarecido: Ligeirinho colore todos os 6 indicadores + Emb/Dest com glifos (`OK/BAD/WARN`), mas em **limiar binário (passou/reprovou)** em vez de 3 faixas numéricas (Verde/Amarelo/Vermelho); evita a ambiguidade da borda verde com métrica amarela do GigU. | `RideCardBuilder.kt:192-246,634-750`, `CdgResult.forPreview` `[Confirmado no código]` |
| **Sec. 8 — Histórico de ofertas e ganhos** | `🔵` | Revisado para **`🟢`** no ledger financeiro operacional (SQLite com corridas, custos, horas online reais, recusas por motivo, galeria com 500 prints compostos e backup), enquanto GigU `1.3.15` evoluiu com Realm + `captures` SQLite + retenção automática. | `EarningsStore.kt:14-150`, `RideLedgerTracker.kt`, `CdgSyncableResultDatabase`, `Ljn0;` `[Confirmado no código]` |
| **Sec. 11 — Tabela de prioridades ("Alterar motor atual?")** | Itens 2, 3, 4, 5, 6, 7, 10 marcados como `"Não"` | Precisado: no **motor BETA isolado** é **`Não`**, porém aplicar SAD/resize/View ID/delivery no mesmo pacote ou corrigir Carro na Uber/99 **exige alteração cirúrgica** (só após congelar suíte dourada Moto e medir A/B). | Ver Seção 11 revisada abaixo `[Confirmado no código]` |

---

## 1. Arquitetura e Tecnologia

| Recurso técnico | Ligeirinho (`v3.55`) | GigU (`1.3.5` / `1.3.15`) | Vantagem | Evidência |
|---|---|---|---|---|
| Linguagem principal | 100% Kotlin nativo Android (`minSdk 30`, `targetSdk 36`, `compileSdk 37`) | Flutter/Dart (`libapp.so`) + Java/Android nativo + LuaJIT (`libluajit.so`) + Rust/FRB (`libcore.so`, só Dart) | 🔵 | `[Confirmado no código]` |
| Motor de leitura | Kotlin nativo compilado (2 módulos dedicados) | Android nativo + regex Java + scripts LuaJIT (4 funções por perfil) | 🔵 | `[Confirmado no código]` |
| Modularização por aplicativo | 2 módulos especializados (`UberCaptureModule`, `NineNineCaptureModule` + acoplamento `UBER` vs `else -> 99` em 9+ arquivos) | Múltiplos perfis configuráveis (`AppsSnapshot` via `AtomicReference`, `AppTypeEnum` com 37 entradas / 13 BR) | 🟠 | `[Confirmado no código]` |
| Expansão para novos aplicativos | Exige desenvolvimento Kotlin + novo release | Configurações remotas cifradas (`cdg_apps`), `varsRegex` e scripts Lua | 🟠 | `[Confirmado no código]` |
| Versionamento de regras de leitura | Vinculado à versão do APK | Estrutura remota por `appPackage` + `flavorId` + `versionCode` | 🟠 | `[Confirmado no código]` |
| Atualização independente das regras | Não possui (requer build/release via Play ou `UpdateManager`) | Arquitetura compatível com atualização remota (`setCdgAppsConfig`) — *com risco de política Play se envolver código executável + gestos* | 🟠 | `[Confirmado no código]` |
| Separação de modalidades | Parcial (Uber reconhece badges sem gravar `modality`; 99 bloqueia `isTripRadarList`; sem Uber Delivery/99 Food) | Perfis lógicos separados (`com.ubermoto.driver`, `com.ubereats.driver`, `com.app99.food.driver`, `com.app99.radar.driver`) agrupados na mesma janela real | 🟠 | `[Confirmado no código]` |
| Integração direta com Android | Nativa direta (100% JVM/ART, alinhamento 16 KB limpo) | Nativa via Pigeon (`GiguHostApi`) + engine Flutter + JNI LuaJIT/Realm | 🔵 | `[Confirmado no código]` |
| Funcionamento offline da leitura | Sim (100% local; só IA rescue/rota/trânsito usam rede) | Processamento OCR/Lua local após 1º download/cache cifrado de `cdg_apps` (ML Kit *bundled* `11 MB` offline) | 🔵 | `[Confirmado no código]` |
| Personalização de regras pelo motorista | Avançada (4 presets × 2 veículos, zonas, polígonos, bloqueios, trânsito, combustível, negociação, voz, delays) | Configurável (metas semáforo, mínimo, custo/km, 4/7 métricas, cores/daltonismo, voz, sons, print por cor) | 🟢 | `[Confirmado no código]` `[Confirmado em execução]` |

---

## 2. Captura e Reconhecimento de Tela

| Recurso técnico | Ligeirinho (`v3.55`) | GigU (`1.3.5` / `1.3.15`) | Vantagem | Evidência |
|---|---|---|---|---|
| `AccessibilityService` | ✅ (`capabilities=161`: conteúdo + gestos + screenshot, `timeout=150 ms`) | ✅ (`capabilities=129`: conteúdo + screenshot, sem gestos, `timeout=1000 ms`) | 🔵 | `[Confirmado no código]` `[Confirmado em execução]` |
| Captura por `takeScreenshot` | ✅ (`ServiceScreenCapture.kt:85`, `HardwareBuffer` → `ARGB_8888`) | ✅ (`Lc4;.r` / `Ld4;.r`, API 30+, `HardwareBuffer` → `ARGB_8888`; fallback legado `MediaProjection` inativo pois `minSdk=32`) | 🔵 | `[Confirmado no código]` |
| Google ML Kit OCR | ✅ (*unbundled* via Play Services `19.0.1`, timeout `4000 ms`) | ✅ (*bundled* offline `libmlkit_google_ocr_pipeline.so` + pré-aquecimento `"Ag 123"`) | 🔵 | `[Confirmado no código]` |
| Identificação do pacote Android | ✅ (match por `contains` em 2 listas; risco de fallback `else -> "99"`) | ✅ (`getWindows()` + LRU `windowId→pkg` 32 entradas; case-sensitive para não-Uber/99) | 🔵 | `[Confirmado no código]` |
| Identificação de janelas | ✅ (`windows` ordenado por `win.layer` decrescente + hold `1,2 s` + sonda silenciosa Uber `6–7 s`) | ✅ (`getWindows()` + rejeição de bolhas quadradas `w==h`, `h<=120px`, PiP + fallback sintético Uber `root==null`) | 🔵 | `[Confirmado no código]` |
| Leitura dos limites da janela | ✅ Assimétrica (**só Uber** usa `uberWindowBounds`; **99 ignora `windowBounds`**) | ✅ Para todas as janelas monitoradas (`root.getBoundsInScreen()`, slots `FULL`/`LEFT`/`CENTER`/`RIGHT`) | 🟠 | `[Confirmado no código]` |
| Inspeção de componentes nativos | Parcial/assimétrica (Uber lê `text`/`contentDescription`/`clickable`/`bounds` até 2.500 nós; 99 só `ACTION_SET_TEXT` Negocia e `TYPE_VIEW_CLICKED`) | Parcial para fins distintos (`packageName`, `bounds`, `triggerViewIds`, telemetria `feed_trigger`; não lê textos da oferta via nós em produção) | 🔵 | `[Confirmado no código]` |
| Gatilhos configuráveis por View ID | **❌ Não possui** *(corrigido: `flagReportViewIds` só no XML; `0` leituras de `viewIdResourceName` no Kotlin)* | ✅ (`triggerViewIds` em DFS pré-captura; ressalva: se 1 modalidade da família tiver lista vazia, desativa o pré-filtro da família toda) | 🟠 | `[Confirmado no código]` |
| Recorte antes do OCR | ❌ Tela inteira no fluxo principal (`ServiceScreenCapture.kt:137`) | **Condicional:** **tela inteira** em `slot == FULL` (`w >= 85%`); **recorte por janela (`Rect.intersect`)** apenas fora de `FULL` (`CdgServices.u` `pc 0x0068–0x0077`) | 🟠 | `[Confirmado no código 1.3.5 e 1.3.15]` |
| Redimensionamento automático | ❌ Não identificado | ✅ (`Lcp0;.g` / `Llq0;.g`: downscale `1080` retrato / `1920` paisagem; upscale até `2×` teto `5,2M` px quando `overrideWidth != null`) | 🟠 | `[Confirmado no código]` |
| Normalização adaptativa das letras | ❌ Não identificada | ✅ (`CdgServices.G` + `Lpn0;` [`1.3.5`] / `Ldp0;` [`1.3.15`]: altura mediana das linhas OCR convergindo por EMA `0.7/0.3` para **32 px**, faixa `[720, 2560]` px) | 🟠 | `[Confirmado no código]` |
| Segunda tentativa de OCR com outra escala | ❌ Não identificada | ✅ (`CdgServices.d`: 2ª passada em `0,9×` se extraiu `>= metade` das vars sem `is_success` e ciclo `<= 2500 ms` + validação cruzada) | 🟠 | `[Confirmado no código]` |
| Comparação visual antes do OCR | ❌ Não identificada | ✅ (`SAD 64×64` grayscale sem top `7,5%`, `ThreadLocal<Bitmap>`, force-refresh `20.000 ms`) | 🟠 | `[Confirmado no código]` |
| Inspeção de pixels para localizar botões | ✅ Especializada (borda card + `[X]` Uber `RGB>244/<90`; GPS + card escuro `#242830` + círculo `#22252A` 99) | ❌ Não identificada (não executa toques) | 🟢 | `[Confirmado no código]` |
| Refinamento de botões por acessibilidade | ✅ Especializado na Uber (`attachUberAccessibilityNodes`, `Y 39%..65%` / `>65%`; ausente na 99) | ❌ Não identificado | 🟢 | `[Confirmado no código]` |
| Tratamento de interferência do próprio cartão | ✅ Faixa vertical `ownBannerRange` + extensas listas de strings próprias (`COMMON_OWN_OVERLAY_MARKERS`) | ✅ Interseção geométrica de `TextBlock`s com janelas `TYPE_ACCESSIBILITY_OVERLAY` da própria `co.gigu.app` (`Lcp0;.s` [`1.3.5`] / `Llq0;.s` [`1.3.15`]) | 🟠 | `[Confirmado no código]` |
| Detecção de oferta desaparecida | ✅ Ativa (transições de tela, `>=2` nulos + `>2,5 s`, app fullscreen externo, `checkSameOfferSnapshot` pré-toque) | ❌ **Não detecta** (overlay some apenas por timer `>=3 s`/padrão `8 s`, toque manual ou nova oferta; caches não limpam ao sumir) | 🟢 | `[Confirmado no código]` |

---

## 3. Adaptação aos Diferentes Celulares

| Recurso | Ligeirinho (`v3.55`) | GigU (`1.3.5` / `1.3.15`) | Vantagem | Evidência |
|---|---|---|---|---|
| Identificação da resolução | Automática (parsers usam `bitmap.width/height`; serviço/toques usam `displayMetrics` em 9 pontos — sem `WindowMetrics`) | Automática via `getCurrentWindowMetrics()` (API 30+, atualizado em `onConfigurationChanged`) | 🟠 | `[Confirmado no código]` |
| Coordenadas proporcionais | ✅ Frações `0..1` da tela inteira, mas com constantes residuais em **px absolutos** (`count >= 45` passo `3px`, `+20f`, `36f`, `150px`, `180px`) | ✅ Percentuais relativos (`85%`, `33%/67%`, top `7,5%`, overlap `50%`) + poucos limites fixos (`h<=120px`, `lp.y=216px`) | 🔵 | `[Confirmado no código]` |
| Adaptação às dimensões da janela | Parcial (Uber filtra linhas por `uberWindowBounds`; 99 ignora; sem split-screen) | Avançada (slots `FULL`/`LEFT`/`CENTER`/`RIGHT`; split-screen horizontal com cards alinhados; limitação em split vertical onde ambos caem em `FULL`) | 🟠 | `[Confirmado no código]` |
| Tratamento de DPI e escala | Indireto no OCR (sem ler `density`); overlay próprio responsivo em `dp` (`CardLayoutMetrics`) | Pixels físicos na captura + normalizador adaptativo `32 px` compensa variação de DPI no texto | 🟠 | `[Confirmado no código]` |
| Adaptação à fonte ampliada (`fontScale`) | **Parcial (só no overlay próprio; OCR não lê `fontScale` e corta endereços >3 linhas)** *(corrigido)* | Ajuste adaptativo da largura-alvo por altura mediana das linhas OCR (`32 px` ± `4 px`) + 2ª passada `0,9×` | 🟠 | `[Confirmado no código]` |
| Referência de altura das letras | Sem padrão identificado | **32 px** (EMA `0.7/0.3`, faixa `[720, 2560]` px) | 🟠 | `[Confirmado no código]` |
| Redução de imagens grandes | Não identificada no OCR principal | ✅ Downscale automático para `1080` px (retrato) / `1920` px (paisagem) | 🟠 | `[Confirmado no código]` |
| Ampliação de imagens pequenas | Não identificada | ✅ Até `2×` (teto `5,2M` px) quando `overrideWidth` adaptativo exige ampliar fonte pequena | 🟠 | `[Confirmado no código]` |
| Adaptação ao modo paisagem | Sem implementação (`0` refs a `ORIENTATION_LANDSCAPE`); precisa de validação | ✅ Regra explícita (`1920` px em paisagem + guarda em `CENTER`/`RIGHT` com `left==0`) | 🟠 | `[Confirmado no código]` |
| Compatibilidade com tema escuro | OCR/cabeçalho/nós Uber continuam funcionando, **porém detectores de pixel quebram fora do tema esperado** (`RGB>244` Uber / `#242830` 99); precisa de teste real | Leitura não depende de cor de fundo do card (apenas OCR + SAD grayscale); precisa de teste real | ⚪ *(🟠 na arquitetura, ⚪ em campo)* | `[Confirmado no código]` `[Precisa de teste]` |
| Compatibilidade com diferentes fabricantes | Precisa de testes comparativos | Precisa de testes comparativos | ⚪ | `[Precisa de teste / Informação ainda desconhecida]` |

---

## 4. Desempenho e Consumo de Recursos

| Recurso | Ligeirinho (`v3.55`) | GigU (`1.3.5` / `1.3.15`) | Vantagem | Evidência |
|---|---|---|---|---|
| Intervalo padrão do scanner | `780 ms` *(delay pós-processamento — ciclo real pode superar `780 ms` ou `1500 ms`)* | `1.000 ms` (`scheduleWithFixedDelay` em `cdg-sched-1`; `onAccessibilityEvent` não dispara OCR) | 🔵 | `[Confirmado no código]` |
| Intervalo adaptativo | `550 ms` (avaliação), `780 ms` (padrão), `1.500 ms` (`batterySaverInRide` em corrida), `3.000 ms` (tela apagada sem OCR) | Polling fixo `1.000 ms` + watchdog `5.000 ms` + dedup `7.000 ms` + force-refresh SAD `20.000 ms` + pause com tela apagada (`PowerManager.isInteractive`) | 🔵 | `[Confirmado no código]` |
| Economia durante corridas | ✅ `batterySaverInRide` (`1500 ms`, opcional `false` de fábrica) + tela apagada sempre sem OCR (`3000 ms`) | **Indireta (sem detecção de corrida em andamento):** depende só de `triggerViewIds`, `SAD` e tela apagada (`PowerManager.isInteractive`) | 🟢 *(se ativado)* / 🔵 | `[Confirmado no código]` |
| Descarte de imagens semelhantes pré-OCR | ❌ Não identificado | ✅ `SAD` pré-OCR (`frameSkipSadThreshold`, force-refresh `20 s`) | 🟠 | `[Confirmado no código]` |
| Comparação SAD | ❌ Não identificada | ✅ Grade `64 × 64` pixels grayscale excluindo top `7,5%` | 🟠 | `[Confirmado no código]` |
| Controle de repetição por aplicativo | ✅ `OfferCycleGuard` (lock `7s..25s`, cache `90s` / `5 min` recusa manual, drift GPS, delta preço) | ✅ 3 estágios (`stringsHash` → `varsHash 7s` → `CdgResult` `±0,01`; **defeito em delivery:** ignora `7s` e não limpa ao sumir!) | 🟢 | `[Confirmado no código]` |
| Cache de decisões anteriores | Avançado (`OfferCycleGuard` preserva decisão completa, respeita recusa manual e variação de preço `>= R$ 0,15`) | Cache de resultados (`CdgServices.v/w/x/y` para evitar reexibir overlay) | 🟢 | `[Confirmado no código]` |
| Reaproveitamento de decisões geográficas | ✅ 6 camadas (`geoCache`, `reverseCityCache`, `remoteCache 6h`, `ZoneStreetIndex`, `LearnedPlaces`, `routeCoordCache 90s` + IBGE/OSM) | ❌ Não identificado | 🟢 | `[Confirmado no código]` `[Confirmado em teste automatizado]` |
| Controle do ciclo de vida da oferta | Avançado (detecta entrada, atualização, desaparecimento, aceite, recusa, corrida ativa, cancelamento e avaliação) | Limitado (exibe overlay por timer `8 s`; não detecta desaparecimento nem ciclo de corrida) | 🟢 | `[Confirmado no código]` |
| Tempo real até detectar uma oferta | Não medido comparativamente | Não medido comparativamente | ⚪ | `[Precisa de teste / Informação ainda desconhecida]` |
| Consumo de bateria | Não medido comparativamente | Não medido comparativamente | ⚪ | `[Precisa de teste / Informação ainda desconhecida]` |
| Consumo de memória | Não medido comparativamente | Não medido comparativamente | ⚪ | `[Precisa de teste / Informação ainda desconhecida]` |
| Precisão real do OCR | Não medida comparativamente | Não medida comparativamente | ⚪ | `[Precisa de teste / Informação ainda desconhecida]` |

> **Nota técnica:** O intervalo de `780 ms` do Ligeirinho reduz a espera programada entre ciclos em relação aos `1.000 ms` do GigU, mas ambos os tempos são **cadência de agendamento**, não latência ponta a ponta (no Ligeirinho o delay ocorre após o processamento e sobe para `1.500 ms` com economia em corrida; no GigU há `triggerViewIds`, `SAD` e eventual 2ª passada `0,9×`). Somente benchmark real em aparelho físico determinará quem é mais rápido e econômico.

---

## 5. Interpretação das Ofertas

| Recurso | Ligeirinho (`v3.55`) | GigU (`1.3.5` / `1.3.15`) | Vantagem | Evidência |
|---|---|---|---|---|
| Reconhecimento de valor, distância, duração, nota, embarque e destino | ✅ Completo em Uber/99 Moto + conferência cruzada C.3 (`>15%` divergência `R$/km` → `UNCERTAIN`) | ✅ Via `varsRegex` + Lua `calc` + `get_address` (`CdgPartialAddressData`) | 🔵 *(🟢 em validação cruzada C.3 e endereços completos)* | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Identificação de paradas | ✅ **Com limitações comprovadas:** Uber soma `+2 min/parada`, mas `"múltiplas paradas"` retorna `1` (`UberCaptureModule.kt:67-68`) e 3 trechos descartam o 3º endereço (`:1070-1076`); **99 nunca popula `hasMultipleStops`/`stopsCount`** | ✅ `CdgNoticeSettings` extrai aviso de paradas em `labelInfo` (com guarda de negação `sem/no/sin/sans`); não soma tempo de parada no `R$/h` | 🔵 | `[Confirmado no código]` `[Confirmado em teste automatizado]` |
| Correção de erros de OCR | Regras especializadas Kotlin (`fixCurrencyOcr`, `recoverMissingDecimalPrice`, `stripLegIconNoise`) — *ressalva:* `"R$ 150"` sem vírgula em `3 km` vira `R$ 1,50` | Whitelist de caracteres + inversão bottom-up + `"EOR"` + Lua `sanitize_lines` + 2ª passada `0,9×` | 🔵 | `[Confirmado no código]` `[Confirmado em teste automatizado]` |
| Interpretação de ofertas incompletas | Parcial (**armadilha:** fabrica `R$/h` sintético `dist*2,4+2` quando falta ETA; descarta `+R$`; nota ausente bloqueia auto-aceite) | Perfis configuráveis por app (`loadingWords` + `is_success` + `countVars`) | 🟠 | `[Confirmado no código]` |
| Tratamento específico para delivery | Limitado (sem modelo de múltiplas coletas/entregas, pedidos agrupados ou gorjeta `+R$`) | ✅ Perfis específicos (iFood, Uber Delivery, Keeta, 99 Food) e regras de dedup por pacote | 🟠 | `[Confirmado no código]` |
| Identificação de diferentes modalidades | Parcial (não persiste `modality` em `ParsedRideOffer`; omite badges de Carro/Delivery) | ✅ Perfis lógicos separados por modalidade na mesma janela | 🟠 | `[Confirmado no código]` |
| Deduplicação específica por modalidade | Parcial (única para Uber/99; `OfferSignature` retorna `null` se faltar 1 endereço) | Específica por pacote (`V+D+T` iFood/UberDeliv; `V+D` Keeta/99Food), **porém com defeito estrutural:** ignora `7 s` e não reseta ao sumir, suprimindo 2ª oferta legítima igual | 🔵 *(ambos precisam evoluir para delivery)* | `[Confirmado no código]` |
| Interpretação de contrapropostas da 99 | ✅ Especializada (`RideOfferParser` + `NegotiationAdvisor` + `CounterOfferFlow` + `ServiceNegocia`) | ❌ Não confirmada | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Identificação de cancelamento | ✅ Implementada em Uber e 99 (filtra `"OK, corrida cancelada"`, atualiza ledger e `DualRideCoordinator`) | ❌ Não identificada | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Acompanhamento de corrida em andamento | ✅ `RideProgress` (`PICKUP`/`WAITING`/`TRIP`, ETA, km restante) + `DualRideCoordinator` + `DriverPresence` | ❌ Não identificado | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Recuperação de endereços por IA | ✅ `AiAddressOrganizer` (Nova Micro / Gemini Flash Lite, guarda anti-alucinação 100% ancorada no OCR) | ❌ Não identificada | 🟢 | `[Confirmado no código]` `[Confirmado em teste automatizado]` |

---

## 6. Filtros e Inteligência de Decisão

| Funcionalidade | Ligeirinho (`v3.55`) | GigU (`1.3.5` / `1.3.15`) | Vantagem | Evidência |
|---|---|---|---|---|
| Valor mínimo da corrida (`R$`) | ✅ (`filterByMinPriceEnabled`, `minRidePrice`) | ✅ (`CdgMinimumFareRule`, teto `[0..50]`, só força semáforo `"R"` e fala `"Rejeitar"`) | 🔵 | `[Confirmado no código]` |
| Ganho por km (`R$/km`) | ✅ (filtro + recusa + guarda C.3 contra divergência OCR >15%) | ✅ (semáforo 3 faixas) | 🔵 | `[Confirmado no código]` |
| Ganho por hora (`R$/h`) | ✅ (inclui espera + paradas na Uber, piso `1,4 min/km` e opção líquido por padrão) | ✅ (semáforo 3 faixas; cálculo bruto sem espera/paradas) | 🟢 | `[Confirmado no código]` |
| Nota mínima do passageiro | ✅ (filtro + ação; ressalva: ausente vira `MISSING`) | ✅ (semáforo 3 faixas) | 🔵 | `[Confirmado no código]` |
| Identificação de passageiro novo | ✅ (`rejectNewPassenger`) | ✅ (`CdgNoticeSettings`: `newPassengerAlertEnabled` + `newPassengerMinimumTrips`) | 🔵 | `[Confirmado no código]` |
| Distância máxima de embarque | ✅ (`maxPickupDistanceKm` + conferência na rota real) | ❌ Não confirmada | 🟢 | `[Confirmado no código]` |
| Distância máxima total | ✅ (`maxTotalDistanceKm` + conferência na rota real) | ❌ Não confirmada | 🟢 | `[Confirmado no código]` |
| Regras específicas para negociação | ✅ (`negociaMinHourlyRate`, busca binária de menor contraproposta lucrativa) | ❌ Não identificadas | 🟢 | `[Confirmado no código]` |
| Metas diferentes entre Uber e 99 | **Parcial (`✅` apenas para `R$/h` via `uberCustomHourlyEnabled`; demais filtros são globais)** *(precisado)* | ❌ Não confirmadas | 🟢 | `[Confirmado no código]` |
| Regiões permitidas / bloqueadas / polígonos | ✅ Motor geográfico completo (polígonos, círculos, `ZoneStreetIndex`, profundidade de borda, inter-zona, regra Av. Brasil) | ❌ Não identificados | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Bloqueio por endereço / palavras-chave | ✅ (`blockedKeywords`, `blockedPlaces` por coordenada, `trustedStreets`, `learnedPlaces`) | ❌ Não identificado | 🟢 | `[Confirmado no código]` |
| Avaliação de área de risco (99) | ✅ (`reject99RiskAreaBadge`) | ❌ Não confirmada | 🟢 | `[Confirmado no código]` |
| Análise de rota real, trânsito e desvios | ✅ `/v1/traffic` (AWS Routes v2, 3 pontos, margem trajeto + margem tempo, passarela/desvio `1,5×`, corte de zona proibida, sonda `65 m`) | ❌ Não identificadas | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Controle de corridas encadeadas | ✅ (`ChainPlanner` + `DualRideCoordinator` em `Stage.TRIP`) | ❌ Não identificado | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Propostas personalizadas de trabalho | ✅ 4 presets × 2 veículos (`Moto` e `Carro`) editáveis | ❌ Não confirmadas como equivalentes | 🟢 | `[Confirmado no código]` |

---

## 7. Automação

| Funcionalidade | Ligeirinho (`v3.55`) | GigU (`1.3.5` / `1.3.15`) | Vantagem | Evidência |
|---|---|---|---|---|
| Permissão para executar gestos | ✅ (`canPerformGestures="true"`, `capabilities=161`) | ❌ Ausente (`capabilities=129`, zero `dispatchGesture`) | 🟢 | `[Confirmado no código]` `[Confirmado em execução]` |
| Aceite automático | ✅ (`autoAcceptInsideArea`, `autoAcceptInterZone`, ADB/Shizuku/gesto) | ❌ Não identificado | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Recusa automática | ✅ (`autoRejectEnabled`, retentativas controladas, limpa heads-up 99) | ❌ Não identificada (`CdgMinimumFareRule` só fala `"Rejeitar"`) | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Negociação automática e contraproposta personalizada | ✅ (`ACTION_SET_TEXT` + fallback `+0,5` + conferência antes de confirmar) | ❌ Não identificadas | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Controle de tentativas de toque e segurança pré-toque | ✅ (`isOfferAppStillSafeToTap`, atraso `0..7 s`, `checkSameOfferSnapshot` com OCR síncrono pré-toque) | ❌ Não aplicável | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |
| Comandos de voz (escuta) | ✅ 100% offline PT-BR via Vosk (`9,5 s` em ofertas manuais, gramática fechada) | ❌ Não identificados | 🟢 | `[Confirmado no código]` |
| Resumo falado da corrida (TTS) | **Parcial/condicional** (só com Vosk + Plano Profissional + oferta manual; sem seleção por cor nem velocidade na UI) | ✅ Independente, configurável por categoria (`G`/`Y`/`R`, `CdgVoiceSettings`) e velocidade (`voiceRate`) | 🟠 *(corrigido de 🔵)* | `[Confirmado no código]` `[Confirmado em execução]` |
| Sons personalizados por classificação | **❌ Não possui** *(corrigido: só bi-bipe + TTS fixos de rota/trânsito pior em `RouteAlertPlayer.kt`)* | ✅ Configurável por sinal (`G`/`Y`/`R`, `CdgTripSoundSettings`) | 🟠 | `[Confirmado no código]` `[Confirmado em execução]` |
| Captura automática de ofertas (print) | ✅ Funciona em **ambos os flavors (`sideload` e `play`)**, JPEG 78 composto com card na galeria interna (até 500) | ✅ Em `1.3.15`, galeria + pasta configurável (`GigU Screenshots` / `Pictures/Screenshots`) + exclusão/retenção automática (`cdg-capture-retention`) + recuperação | 🔵 | `[Confirmado no código 1.3.15 e Ligeirinho]` |
| Captura por classificação de cor | ❌ Não identificada (salva todas quando ligada) | ✅ Confirmada na `1.3.15` (`CdgScreenshotSettings`: máscara `GREEN=1`, `YELLOW=2`, `RED=4`) | 🟠 | `[Confirmado no código 1.3.15]` |
| Mensagem predefinida para passageiro | ❌ Não identificada | ✅ Cópia automática para `ClipboardManager` (`lq0.z`) com substituição de `#` por `Bom dia`/`Boa tarde`/`Boa noite` (`op0`) | 🟠 | `[Confirmado no código 1.3.15]` `[Confirmado em execução]` |
| Coordenação entre Uber e 99 | ✅ (`DualRideCoordinator` + `ChainPlanner` + trava de conflito) | ❌ Não confirmada como equivalente | 🟢 | `[Confirmado no código]` `[Confirmado em utilização real]` |

---

## 8. Cartão de Informações e Indicadores Financeiros

| Funcionalidade | Ligeirinho (`v3.55`) | GigU (`1.3.5` / `1.3.15`) | Vantagem | Evidência |
|---|---|---|---|---|
| Cartão sobreposto (`TYPE_ACCESSIBILITY_OVERLAY`) | ✅ (evita transparência forçada no Android 17) | ✅ (`type = 2032`, `FLAG_NOT_FOCUSABLE`) | 🔵 | `[Confirmado no código]` |
| Sistema e personalização de cores | ✅ Temas, cores por decisão e por zona (`CardPalette`, 1 bug pontual de contraste em `#330A0A` night) | ✅ 3 temas de fundo, opacidade, fonte, **4 paletas para daltonismo (`NORMAL`/`PROTANOPIA`/`DEUTERANOPIA`/`TRITANOPIA`)** | 🔵 *(🟠 em acessibilidade daltônica)* | `[Confirmado no código]` `[Confirmado em execução]` |
| Ganho por km (`R$/km`) e Ganho por hora (`R$/h`) | ✅ (`R$/h` realista com espera/paradas) | ✅ (`R$/h` bruto sem espera/paradas) | 🔵 | `[Confirmado no código]` |
| Ganho por minuto (`R$/min`) selecionável | ❌ Não possui | ✅ (`valueByMin`) | 🟠 | `[Confirmado no código]` `[Confirmado em execução]` |
| Cálculo de combustível / custo por km | ✅ 5 combustíveis (`Gasolina`, `Etanol`, `Diesel`, `GNV`, `Elétrico`), consumo + preço *(ressalva: tipo/preço são compartilhados entre Moto e Carro)* | ✅ Custo genérico `R$/km` (permite embutir manutenção/depreciação) | 🔵 | `[Confirmado no código]` |
| Lucro líquido estimado (`R$`) | ✅ (`netProfit = valor - combustível`) | ✅ (`profit = valor - dist × custo_km`) | 🔵 | `[Confirmado no código]` |
| Lucro percentual (`%`) selecionável | ❌ Não possui | ✅ (`profitPct = lucro / bruto × 100`) | 🟠 | `[Confirmado no código]` `[Confirmado em execução]` |
| Lucro por hora (`R$/h líq.`) selecionável | **✅ Calculado, exibido no Hero e filtrado por padrão (`useNetHourlyRate = true`)** *(parcial só por descontar apenas combustível e substituir o bruto no slot)* | ✅ (`profitPerHr`, selecionável junto com o bruto nos 4 slots) | 🔵 *(corrigido de 🟠)* | `[Confirmado no código]` |
| Ordenação personalizada das métricas | ❌ Grade fixa 4 colunas imutável (`R$/km \| Total \| Emb \| Nota`) | ✅ 4 slots ordenáveis entre 7 métricas | 🟠 | `[Confirmado no código]` `[Confirmado em execução]` |
| Semáforo individual por indicador | Parcial: colore os 6 indicadores + Emb/Dest em **limiar binário (`OK`/`BAD`, `WARN` só para dado incerto/ausente)** — sem borda enganosa | ✅ 3 faixas numéricas por indicador (`G`/`Y`/`R`), **porém** borda externa pode ficar verde com 1–2 métricas amarelas (`exemplo.png`, `screen.png`) | 🟠 | `[Confirmado no código]` `[Confirmado em execução]` |
| Informações geográficas no card | ✅ Endereços Emb/Dest, zona, distância da borda e tarja de trajeto/trânsito pior | ❌ Não exibidas no card (apenas atalhos de mapa na notificação com `CdgPartialAddressData`) | 🟢 | `[Confirmado no código]` |
| Motivos detalhados da decisão | ✅ Resumo em destaque + alertas dedicados + checklist sem duplicação | Mais limitados (avisos `STOPS`/`NEW_PASSENGER`/`WARNING` no rodapé) | 🟢 | `[Confirmado no código]` |
| Histórico de ofertas e ganhos | ✅ SQLite completo (`EarningsStore` + `RideLedgerTracker` + horas online + gastos + galeria 500 prints + backup nuvem; *pendência:* não separa veículo/modalidade) | ✅ Realm (`CdgSyncableResultDatabase` + sync nuvem) + SQLite de prints (`captures`/`capture_keeps` na `1.3.15`) | 🟢 | `[Confirmado no código]` |

---

## 9. Compatibilidade com Plataformas

| Plataforma | Pacote Android Real | Ligeirinho (`v3.55`) | GigU (`1.3.15`) | Evidência / Observação Crítica |
|---|---|---|---|---|
| **Uber Moto** | `com.ubercab.driver` | 🟢 Estável | 🟢 Disponível na UI | Ligeirinho `[Confirmado em utilização real]` |
| **Uber Carro** (`X/Comfort/Black`) | `com.ubercab.driver` | 🟡 Mesmo leitor (nunca validado em campo; bugs conhecidos) | 🟢 Perfil disponível na UI | Ligeirinho `[Confirmado no código]` / `[Precisa de teste]` |
| **Uber Flash** | `com.ubercab.driver` | 🟡 Leitura existente (sem validação de campo em Carro; nota ausente bloqueia auto-aceite) | 🟡 A validar | `[Confirmado no código]` / `[Precisa de teste]` |
| **Uber Delivery** *(BR: Flash/Direct)* | `com.ubercab.driver` | 🔴 Sem módulo dedicado | 🟢 Disponível na UI *(ícone ainda mostra "Uber Eats")* | Uber Eats encerrou no BR em 2022 `[Hipótese técnica]` |
| **99 Moto** | `com.app99.driver` | 🟢 Estável | 🟢 Disponível na UI | Ligeirinho `[Confirmado em utilização real]` |
| **99 Carro** (`Pop/Comfort`) | `com.app99.driver` | 🟡 Mesmo leitor (nunca validado em campo; sem paradas) | 🟢 Perfil disponível na UI | Ligeirinho `[Confirmado no código]` / `[Precisa de teste]` |
| **99 Entrega** | `com.app99.driver` | 🟡 Leitura existente (`"entrega moto"` em `idleHomeHints`!) | 🟡 A validar | `[Confirmado no código]` / `[Precisa de teste]` |
| **99 Negocia** | `com.app99.driver` | 🟢 Especializado em Moto (ressalvas em Carro) | ⚪ Não confirmado | Ligeirinho `[Confirmado em utilização real]` (Moto) |
| **99 Opções (Radar)** | `com.app99.driver` | 🔴 Bloqueado explicitamente (`isTripRadarList`) | 🟢 Disponível na UI | Multi-card na mesma janela `[Confirmado no código]` |
| **99 Food** | `com.app99.driver` | 🔴 Sem suporte | 🟢 Disponível na UI | Dedup GigU usa `V+D` sem `7s` `[Confirmado no código]` |
| **iFood** | `br.com.ifood.driver.app` | 🔴 Sem suporte | 🟢 Disponível na UI | Instalado no Moto G86 (`v3.137.0`) `[Confirmado em execução]` |
| **inDrive** | `sinet.startup.inDriver` *(D maiúsculo!)* | 🔴 Sem suporte | 🟢 Disponível na UI | Instalado no Moto G86 (`v5.197.0`) `[Confirmado em execução]` |
| **Keeta** | `com.sankuai.sailor.courier` `[Hipótese técnica]` | 🔴 Sem suporte | 🟢 Disponível na UI | Dedup GigU usa `V+D` sem `7s` `[Confirmado no código]` |
| **Urbano Norte** | `br.com.urbanonorte.taxi.drivermachine` `[Hipótese técnica]` | 🔴 Sem suporte | 🟢 Disponível na UI | **App white-label da plataforma Machine!** `[Hipótese técnica]` |
| **Lady Driver** | `br.com.ladydriver.driver` | 🔴 Sem suporte | 🟡 Compilado no `AppTypeEnum` (oculto na UI) | `[Confirmado no código 1.3.5 e 1.3.15]` |
| **Machine** | Centenas de pacotes white-label (`*.drivermachine`) | 🔴 Sem suporte | 🟡 Compilado (`machine.global.drivers`, oculto na UI) | 1 plataforma ≠ 1 pacote fixo `[Hipótese técnica]` |
| **Fábrica 704** | Centenas de pacotes white-label (`br.com.fabrica704.driver.*`) | 🔴 Sem suporte | 🟡 Compilado (`br.com.fabrica704.fabrica704.driver`, oculto) | 1 plataforma ≠ 1 pacote fixo `[Hipótese técnica]` |

> *"Disponível na UI" no GigU significa que a opção apareceu em `apps.png` (`1.3.15`) e possui entrada no `AppTypeEnum`; a precisão real em campo de cada plataforma não foi testada.*

---

## 10. Avaliação Geral Qualitativa

*(Avaliação técnica subjetiva baseada nas capacidades confirmadas no código; não substitui benchmark em aparelho real.)*

| Categoria | Ligeirinho (`v3.55`) | GigU (`1.3.15`) |
|---|---|---|
| Tecnologia de captura | ⭐⭐⭐⭐ | ⭐⭐⭐⭐⭐ |
| Adaptação a celulares diferentes | ⭐⭐⭐ | ⭐⭐⭐⭐⭐ |
| Flexibilidade do motor de leitura | ⭐⭐⭐ | ⭐⭐⭐⭐⭐ |
| Estratégias de otimização do OCR | ⭐⭐⭐ | ⭐⭐⭐⭐⭐ |
| Cobertura de plataformas | ⭐⭐ | ⭐⭐⭐⭐⭐ |
| Especialização em Uber e 99 Moto | ⭐⭐⭐⭐⭐ | Não medido |
| Inteligência de filtros | ⭐⭐⭐⭐⭐ | ⭐⭐⭐ |
| Inteligência geográfica | ⭐⭐⭐⭐⭐ | Não identificada |
| Automação operacional | ⭐⭐⭐⭐⭐ | ⭐⭐ |
| Negociação (99 Negocia) | ⭐⭐⭐⭐⭐ | Não identificada |
| Personalização de indicadores e áudio passivo | ⭐⭐⭐⭐ | ⭐⭐⭐⭐⭐ |
| Inteligência de decisão | ⭐⭐⭐⭐⭐ | ⭐⭐⭐ |

---

## 11. O que Incorporar do GigU ao Ligeirinho (e Impacto Real no Motor Atual)

| Prioridade | Tecnologia / Recurso | Benefício esperado | Altera o motor atual de Uber/99 Moto? | Observação de segurança |
|---:|---|---|---|---|
| **1** | **Sanear os 7 testes JUnit + Laboratório Offline (`LiveSimulatorActivity` + `Rect` 4 lados)** | Gate de 0% regressão na Moto antes de qualquer evolução | **Não** (apenas testes/lab + fix de contraste `CardPalette.kt:541-543`) | Pré-requisito obrigatório. |
| **2** | **Perfis configuráveis por plataforma (JSON declarativo assinado + extratores Kotlin — SEM Lua remoto)** | Expansão segura para iFood, inDrive, Keeta e white-label, 100% conforme Google Play | **Não** (sandbox `beta/` em modo observação, ~15 linhas de gancho em `UberAccessibilityService.kt`) | Rejeitar Lua/LuaJIT por risco Play Store (`canPerformGestures=true`) e 16 KB NDK. |
| **3** | **Recorte inteligente da janela + mascaramento por interseção de `Rect`s do próprio overlay** | Mais precisão em janelas flutuantes/split e menos ruído OCR | **Não na BETA** (e **Sim**, sob medição A/B, se trazido para 99/Uber) | Melhorar a regra do GigU: recortar inclusive janelas menores que ocupem a largura toda. |
| **4** | **Normalização adaptativa das letras (alvo `32 px` EMA) + `WindowMetrics`** | Resiliência real a `fontScale`, DPI e telas 720p–1440p | **Não na BETA** (só aplicar no estável após benchmark) | Melhor técnica descoberta no GigU. |
| **5** | **Segunda tentativa de OCR em outra escala (`0,9×`)** | Recuperação de leituras parciais sem perder a oferta | **Não na BETA** (opcional mediante orçamento de latência) | Limitar estritamente por timeout (ex.: `<= 1500–2500 ms`). |
| **6** | **Comparação visual pré-OCR (`SAD 64×64` sem top `7,5%`)** | Economia de CPU/bateria em telas paradas | **Não na BETA** (se levar ao estável, exige teste A/B rigoroso) | Invalidar imediatamente ao mudar janela/geometria e testar mudança de centavos. |
| **7** | **Gatilhos por View ID (`triggerViewIds` isolado por perfil)** | Evitar OCR em telas ociosas/saldo/histórico | **Não na BETA** | Corrigir a armadilha do GigU: 1 modalidade sem View IDs **nunca** pode desligar o pré-filtro da família toda. |
| **8** | **Regras específicas para delivery + deduplicação segura com reset ao desaparecer** | Suporte real a iFood, Keeta, 99 Food e Uber Delivery sem falsas recusas | **Não na BETA** (exige guarda *Stable-First* só quando entrar em `99 Food` / `Uber Delivery` / `99 Opções`) | Nunca fabricar `R$/h` sem ETA; **não copiar** dedup `V+D` sem reset do GigU. |
| **9** | **Métricas extras (`R$/min`, `lucro %`, custo/km opcional, daltonismo) + sons/TTS por categoria + print por cor** | Paridade de UX e acessibilidade com o GigU | **Não** (camada `overlay/` / `voice/` / `ui/`, zero impacto em OCR/toques) | Desacoplar TTS do microfone Vosk; opcionalmente adicionar mensagem predefinida ao clipboard. |
| **10** | **Estabilização de Carro (correções aditivas Uber/99 + fallback dark mode + escala de `count >= 45`)** | Tornar UberX/Comfort/Black/99Pop/Negocia confiáveis em campo | **Sim — aditivo e cirúrgico**, somente após Prioridade 1 + corpus real + *shadow diff* 0% regressão Moto | Corrige bugs reais já provados (`addresses[1]`, `"múltiplas paradas"`, `Pop Negocia`, `fuelType/fuelPrice` por veículo). |

---

## 12. Recálculo Comparativo dos 8 Exemplos (`reports/gigu_1315/exemplos.csv`): GigU × Ligeirinho

**Por que os números divergem mesmo quando os dois apps leem exatamente os mesmos dados `[Confirmado no código]` `[Confirmado em teste automatizado]`:**
- **GigU (`CdgResult.forPreview`):** `R$/h = Valor / (Min_emb + Min_viagem) × 60` (arredondado a 2 casas; **não** inclui tempo de espera nem tempo por parada).
- **Ligeirinho Módulo Uber (`UberCaptureModule.kt:534-567`, `FuelCalculator.kt:21-25,71-114`):** soma `waitMinutes = 2,0 + 2,0 × paradas` (na 99 usa `2,0` fixo), aplica piso `1,4 min/km` *(não disparou em nenhum dos 8 casos)*, calcula `R$/h líquido` por padrão descontando combustível (**Moto:** `47 km/L` a `R$ 6,29/L` = `R$ 0,1338/km`; **Carro:** `10 km/L` a `R$ 6,29/L` = `R$ 0,6290/km`), e **trunca para baixo no centavo** ao exibir.

| # | Valor (R$) | Dist. km (`emb+viag`) | Min card (`emb+viag`) | Nota | Paradas | **GigU R$/km** | **GigU R$/h** | **Lig. Min efet.** (`+esp+par`) | **Lig. R$/h bruto** *(exib.)* | **Δ Bruto vs GigU** | **Lig. R$/h líq. Moto** (`47 km/L`) | **Δ Moto líq. vs GigU** | **Lig. R$/h líq. Carro** (`10 km/L`) | **Δ Carro líq. vs GigU** |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **1** | 20,21 | 11,7 `(1,4+10,3)` | 23 `(6+17)` | 4,92 | **1** | 1,73 | **52,72** | **27** `(+2+2)` | **44,91** `(44,91)` | **−7,81** `(−14,81%)` | **41,43** *(comb. 1,57)* | −11,29 `(−21,41%)` | **28,56** *(exib. 28,55; comb. 7,36)* | **−24,16** `(−45,83%)` |
| **2** | 14,72 | 3,4 `(1,6+1,8)` | 9 `(4+5)` | 4,87 | 0 | 4,33 | **98,13** | **11** `(+2)` | **80,29** `(80,29)` | **−17,84** `(−18,18%)` | **77,81** *(exib. 77,80; comb. 0,46)* | −20,32 `(−20,71%)` | **68,63** *(exib. 68,62; comb. 2,14)* | −29,51 `(−30,07%)` |
| **3** | 24,57 | 11,8 `(1,0+10,8)` | 32 `(6+26)` | 4,97 | 0 | 2,08 | **46,07** | **34** `(+2)` | **43,36** `(43,35)` | −2,71 `(−5,88%)` | **40,57** *(comb. 1,58)* | −5,50 `(−11,93%)` | **30,26** *(comb. 7,42)* | −15,81 `(−34,31%)` |
| **4** | 12,19 | 7,4 `(4,6+2,8)` | 20 `(12+8)` | 4,90 | **2** | 1,65 | **36,57** | **26** `(+2+4)` | **28,13** `(28,13)` | **−8,44** `(−23,08%)` | **25,85** *(exib. 25,84; comb. 0,99)* | −10,72 `(−29,33%)` | **17,39** *(exib. 17,38; comb. 4,65)* | **−19,18** `(−52,45%)` |
| **5** | 24,19 | 9,0 `(0,3+8,7)` | 34 `(2+32)` | 4,93 | 0 | 2,69 | **42,69** | **36** `(+2)` | **40,32** `(40,31)` | −2,37 `(−5,56%)` | **38,31** *(exib. 38,30; comb. 1,20)* | −4,38 `(−10,26%)` | **30,88** *(comb. 5,66)* | −11,81 `(−27,66%)` |
| **6** | 30,58 | 12,3 `(0,8+11,5)` | 40 `(4+36)` | 4,56 | 0 | 2,49 | **45,87** | **42** `(+2)` | **43,69** `(43,68)` | −2,18 `(−4,76%)` | **41,33** *(comb. 1,65)* | −4,54 `(−9,89%)` | **32,63** *(comb. 7,74)* | −13,24 `(−28,86%)` |
| **7** | 42,11 | 25,7 `(1,2+24,5)` | 52 `(8+44)` | 4,87 | 0 | 1,64 | **48,59** | **54** `(+2)` | **46,79** `(46,78)` | −1,80 `(−3,70%)` | **42,97** *(exib. 42,96; comb. 3,44)* | −5,62 `(−11,57%)` | **28,83** *(exib. 28,82; comb. 16,17)* | −19,76 `(−40,67%)` |
| **8** | 16,13 | 9,0 `(2,7+6,3)` | 23 `(7+16)` | 4,86 | 0 | 1,79 | **42,08** | **25** `(+2)` | **38,71** `(38,71)` | −3,37 `(−8,00%)` | **35,82** *(comb. 1,20)* | −6,26 `(−14,87%)` | **25,13** *(exib. 25,12; comb. 5,66)* | −16,95 `(−40,29%)` |

*(Mesmo comparando **líquido × líquido** com o mesmo custo/km no GigU, o `Lucro/h` do Ligeirinho continua exatamente **−3,70% a −23,08%** mais realista devido ao tempo de espera e paradas; ex.: Caso #1 Moto `R$ 48,64/h` GigU vs `R$ 41,43/h` Ligeirinho, e Caso #4 Carro `R$ 22,61/h` GigU vs `R$ 17,39/h` Ligeirinho. Além disso, `EquivalenciaProbeTest.xml` confirma que, nos textos puros do demo sem `UberX`/`Exclusivo`/`Aceitar`, o Ligeirinho retorna `null` nos 8 casos — zero falso positivo.)*

---

## 13. Delta Técnico GigU `1.3.5 → 1.3.15` (Resumo de Engenharia Reversa)

| Componente | GigU `1.3.5` (`code 1305`) | GigU `1.3.15` (`code 1315`) | Significado prático |
|---|---|---|---|
| **Classes CDG** | Sem `CdgScreenshotSettings` (`printEnabled` booleano) | Adiciona `CdgScreenshotSettings` (`GREEN=1`, `YELLOW=2`, `RED=4`, `ALL=7`, `shouldSave`) | Principal novidade funcional de automação na `1.3.15`: print seletivo por cor. |
| **Threads `cdg-*`** | `cdg-ocr-1/2`, `cdg-sched-1`, `cdg-io-1`, `cdg-feed-trigger-1`, `cdg-net-1`, `cdg-db-1`, `cdg-cfg`, `cdg-tts-*`, `cdg-lua-close` | Adiciona **`cdg-captures`**, **`cdg-capture-writer`**, **`cdg-capture-retention`** (`Llm0;`) | Novo subsistema de galeria, banco SQLite (`captures`/`capture_keeps`), retenção automática e recuperação de prints antigos (`Ljn0;`), não mudança do motor OCR. |
| **Recorte `CdgServices.u`** | Pula `Rect.intersect` em `slot == FULL` (`w >= 85%`) | Idêntico (`pc 0x0068–0x0077`) | Em tela cheia, GigU também passa a tela inteira ao SAD/resize/OCR (só recorta fora de `FULL`). |
| **`AppTypeEnum`, Dedup, Escala 32 px, Cooldowns, XML** | 37 entradas (13 `BR_*`), `V+D+T` (iFood/UberDeliv) vs `V+D` (Keeta/99Food) sem `7s`, alvo `32 px`, `1000/7000/20000 ms`, `capabilities=129` | Estruturalmente idênticos | Núcleo de captura, escala, dedup e permissões estável entre `1.3.5` e `1.3.15`. |

---

## 14. Reconciliação com `REVISAO_AUDITORIA_GEMINI.md` e Pendências de Campo

### 14.1 Onde Concordamos e Onde Divergimos da Revisão do Codex
- **Correções válidas do Codex que incorporamos abertamente:**
  1. Em **Uber Modo Escuro**, apenas os detectores por pixel (`RGB>244`/`<90`) falham; OCR de texto, cabeçalho, preço e nós nativos continuam operando (precisão real em escuro precisa de teste em campo).
  2. A falha `#330A0A` night (`CoreFeaturesTest.kt:1241`) é um **bug real de contraste da paleta** (`3,07:1` e luminância `0,0736` em `CardPalette.kt:541-543`), sem relação com OCR.
  3. O tempo de desligamento do scanner não deve ser prometido em `780 ms` fixos (o laço espera até `1.500 ms` em corrida + tempo de processamento).
  4. Em `"R$ 150"` vs `"R$ 150,00"` e `"Pop Negocia"` + `"Aceitar por..."`, o impacto depende da presença de vírgula/frase no OCR real; já o bug de 3 trechos na Uber (`addresses[1]`) foi reproduzido 100%.
- **Correção factual sobre a revisão do Codex (`REVISAO_AUDITORIA_GEMINI.md:11`):**
  - O Codex classificou `CoreFeaturesTest.evaluateEndToEndUsesStreetIndexAndNeverAcceptsBorderStreetByName` (`:1194`) como falha de **Geografia**. Provamos no código que a causa real é o novo default `filterByPricePerKmEnabled = true` / `minPricePerKm = 1.40` (`FilterConfig.kt:133-134`) reprovando `R$ 14,09 / 10,5 km = R$ 1,34/km`! Na verdade, **5 das 7 falhas JUnit** são defaults alterados de `FilterConfig`/`DriverPresets`, **1/7** é a regra intencional de barreira viária a `<= 45 m` (`LocationRules.kt:422-428`), e **1/7** é o bug real de contraste noturno (`CardPalette.kt:541-543`).

### 14.2 O que Ainda Exige Validação em Campo / Medição Real (`[Precisa de teste / Informação ainda desconhecida]`)
1. Benchmark real lado a lado (latência `p50`/`p95`, acurácia OCR, bateria e RAM) entre GigU e Ligeirinho no mesmo aparelho.
2. Telas reais de **Carro** (UberX/Comfort/Black/Flash e 99Pop/Comfort/Entrega/Pop Negocia) em temas claro/escuro e múltiplas resoluções (`720p`..`1440p`).
3. Layouts reais, árvores `AccessibilityNodeInfo` (`viewIdResourceName`, `boundsInScreen`), presença de `FLAG_SECURE` e presença de ETA para **iFood, inDrive, Keeta, 99 Food, 99 Opções, Uber Delivery/Direct, Urbano Norte, Lady Driver, Machine e Fábrica 704**.
4. Conteúdo exato dos scripts Lua, `triggerViewIds`, `varsRegex` e `frameSkipSadThreshold` entregues remotamente pelo backend do GigU.

---

## Conclusão Final

O **GigU** demonstra engenharia mais madura em **adaptação visual a diferentes celulares** (especialmente o normalizador adaptativo de fonte para `32 px` + `WindowMetrics` + 2ª passada `0,9×` + `SAD 64×64`), **personalização passiva** (métricas, daltonismo, sons/TTS/print por cor) e **estrutura multiplataforma**.

O **Ligeirinho** demonstra profundidade técnica muito superior em **inteligência geográfica**, **análise de rota e trânsito reais**, **cálculo conservador e realista de ganhos** (espera + paradas + combustível), **controle completo do ciclo de vida da oferta** (incluindo detecção real de desaparecimento), **resgate por IA**, **negociação da 99**, **coordenação dupla** e **automação com verificações de segurança pré-toque**.

O caminho mais seguro e forte é **preservar 100% intacto o núcleo estável de Uber Moto e 99 Moto**, sanear primeiro os 7 testes JUnit e o Laboratório Offline, e construir o **motor BETA isolado** em Kotlin tipado + **descritores JSON declarativos assinados** (sem Lua remoto, garantindo conformidade com a Google Play e alinhamento 16 KB), incorporando as melhores técnicas comprovadas do GigU (escala `32 px`, recorte de janela, mascaramento geométrico, `triggerViewIds` isolados e `SAD` após medição) **sem** importar suas falhas (ausência de detecção de desaparecimento, borda verde com métricas amarelas e deduplicação de delivery sem reset).
