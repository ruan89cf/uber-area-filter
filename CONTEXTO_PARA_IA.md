# Contexto do projeto para outra IA — Filtro Inteligente

## O que é
App Android (Kotlin) para **motorista de 99 e Uber** (o dono roda de moto no Rio: Ramos, Olaria, Penha, Bonsucesso).
Um **AccessibilityService** lê a tela da 99/Uber por **OCR (ML Kit)**, entende a oferta de corrida (valor, km, minutos,
embarque, destino, nota) e decide em menos de 1 s: **aceita sozinho**, **recusa sozinho** ou **mostra um card** para o
motorista decidir. As regras são do motorista: zonas desenhadas no mapa, R$/km, R$/h líquido, embarque máximo, nota,
trânsito real etc. Hoje está na **versão 3.10 (versionCode 32)**, com conta, assinatura e servidor na AWS.

**Objetivo do dono:** deixar o app redondo no uso real (ele roda todo dia) e começar a **distribuir/vender** (assinatura
mensal pelo Google Play, teste grátis, cupons). O app ainda **não tem nome final**; o pacote `com.ruan.uberareafilter`
vai mudar antes da Play Store (e o login Google depende disso).

## Como trabalhamos (fluxo do dia a dia)
1. O dono roda com o app ligado. Quando algo dá errado, ele toca no card "Algo deu errado? Toque aqui para marcar"
   (vira `[MARCA] 🐞` no registro) ou descreve o problema no chat.
2. Eu pego os **registros (logs)** do celular:
   - **Com o celular no USB:** `PYTHONIOENCODING=utf-8 python tools/analisar_logs.py` puxa os logs por adb para
     `logs_celular/<data_hora>/filtro_inteligente_logs*.txt` e gera um relatório por seções
     (🐞 marcas, ❌ card não lido, ⚠ avisos, 🔎 cancelamentos, 🆕 telas não reconhecidas).
     Com `--se-conectado` só roda se o celular estiver conectado (usado no monitor de hora em hora).
   - **Sem USB (pela conta):** o app envia os logs para o S3 (a cada ~2 h e quando pedido). Pelo painel/admin API:
     comando `sync_now` no usuário → o app envia na próxima conferência (até 10 min) → baixo com
     `/admin/api/user-files`. Eu salvo em `logs_celular/conta/`.
3. Leio o log bruto em volta do horário: linhas `OCR [99] (OFERTA)`, `[OCR-99] Decisao:`, `[ROTA]` (GPS e pontos),
   `[TRANSITO]`, `[RAIO-X ...]` (textos do OCR com posição Y e janelas na tela), `[GANHOS]`, `[CICLO]`.
4. Corrijo, escrevo teste (JUnit em `app/src/test/...`), rodo `testReleaseUnitTest`, gero o APK e publico a versão
   (normalmente **obrigatória**) pelo servidor. O app do dono baixa e instala sozinho (sem Play Store).
5. Falo com o dono em **português simples e curto**.

## Regras combinadas com o dono
- Mensagens **curtas, simples e objetivas**, em português.
- **Não instalar no celular nem fazer commit sem ele pedir.** (Publicar versão pelo servidor ele tem pedido toda vez
  que pede correção: "lança uma versão".)
- Nunca expor segredos (senha do painel, chaves AWS, keystore) em commit ou serviço externo.
- Monitor de hora em hora (prompt automático): se "CELULAR DESCONECTADO"/"SEM NOVIDADE" responder uma linha só.
- Atenção: um script Python meu já **esvaziou um arquivo** (escrita com `open(...,"w")` antes de um erro de encoding).
  Para trechos com emoji/acentos/`\n` em Kotlin, **use a ferramenta Edit**, não Python via stdin.

## Mapa do código (app)
Raiz: `C:/Users/RuanF/Documents/projetos/projetos_pessoais/uber-area-filter`
- `app/src/main/java/com/ruan/uberareafilter/`
  - `service/UberAccessibilityService.kt` — coração: lê a tela, chama parser/avaliador, card, aceita/recusa,
    trânsito (`checkTrafficBeforeAccept`), licença (`licenseAllowsWork`), sync de hora em hora.
  - `engine/RideOfferParser.kt` — OCR → `ParsedRideOffer` (99 e Uber). Limpeza de OCR (`stripLegIconNoise`,
    "O6 min", "mirn", R$O…), detecção de etapas (em viagem, avaliação, cancelada), Negocia.
  - `engine/AreaEvaluator.kt` — zonas (permitidas/proibidas), "leva p/ área", entre zonas, ida e volta, regras de filtro.
  - `engine/TrafficCheck.kt` — trânsito + **km reais** por trecho (pega passarela/volta), folgas.
  - `engine/RideLedgerTracker.kt` / `storage/EarningsStore.kt` — ganhos (SQLite `ganhos.db`).
  - `engine/DualRideCoordinator.kt` — trava/fila de corridas (99+Uber), "1 corrida 99".
  - `overlay/OverlayManager.kt` — card flutuante e botão ampulheta (ON/PAUSA/OFF, linha "1 corrida 99").
  - `account/` — conta e servidor: `Account.kt` (ServerApi, licença ES256, identidade do celular),
    `AccountGate.kt` (login, cadastro, cupom, refresh, trânsito pelo servidor), `SyncManager.kt` (cópia na conta),
    `UpdateManager.kt` (baixa/instala APK), `CommandRunner.kt` (comandos do painel), `BillingManager.kt` (Play Billing).
  - `ui/` — `MainActivity` (painel principal), `AccountActivity` (entrar/criar conta/planos/atualização),
    `OnboardingActivity` (cards iniciais), `AccountDialogs` (menu da conta, cupom, avisos), `AdminPanelActivity`
    (painel do dono em WebView), `WhatsNewActivity` + `Changelog.kt` (novidades por versão).
- Testes: `app/src/test/java/com/ruan/uberareafilter/` (~130 testes; vários reproduzem casos reais do log).
- `tools/analisar_logs.py` (relatório dos logs), `tools/publicar_versao.py` (publica APK no servidor).

## Servidor (AWS, sa-east-1)
- API: `https://d07z412uu9.execute-api.sa-east-1.amazonaws.com` (Lambda `filtro-api`, Node 22, 512 MB;
  DynamoDB `filtro-inteligente`; S3 `filtro-inteligente-arquivos-540555871052`).
- Código: `server/lambda/index.mjs` (rotas), `store.mjs` (DynamoDB), `s3.mjs` (links assinados), `mail.mjs` (SES),
  `admin.html` (painel). Testes: `node --test server/lambda/server.test.mjs`. Deploy:
  `powershell -NoProfile -ExecutionPolicy Bypass -File server/deploy.ps1`.
- Painel: `<API>/admin` (no app: botão de pessoa → "Painel do dono", só conta e celular do dono).
- Link público fixo do APK mais novo: `<API>/download`.
- Segredos ficam fora do git em `server/secrets/` (senha mestra do painel, chaves de assinatura).
- Pendências do dono: `PENDENCIAS_CONTA.md` (nome do app/pacote, Google Cloud/Firebase para login Google,
  Play Console e assinaturas, liberação do e-mail SES, apagar chave root da AWS).

## Comandos úteis
- Build e testes (PowerShell):
  `$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'; .\gradlew.bat testReleaseUnitTest assembleRelease --console=plain -q`
- APK: `app/build/outputs/apk/release/app-release.apk`. Conferir versão:
  `"$LOCALAPPDATA/Android/Sdk/build-tools/36.0.0/aapt.exe" dump badging <apk>`.
- adb (Git Bash): `MSYS_NO_PATHCONV=1 "$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe" ...` (celular ZY32M63G7S, moto g86).
- Publicar versão: subir `versionCode`/`versionName` em `app/build.gradle.kts`, item novo em `ui/Changelog.kt`,
  build, depois `python -I tools/publicar_versao.py --obrigatoria --notas "..."`.

## Estado atual (19/11/2026, fim do dia)
- **3.10 publicada (obrigatória).** Últimas mudanças: km reais na conferência (passarela), folga de 500 m,
  entre zonas sempre roxo com aviso, "Aceitar se tocar de novo" também no card recusado pela rota real,
  leitura de "mirn", recusa insistente com toque de dedo, ganhos antigos limpos no celular do dono.
- Commit: o último commit é a v3.0; **tudo depois (3.1 a 3.10 e servidor novo) ainda não foi commitado**.
  Há um ramo/etiqueta `sem-servidor` / `v2.7-sem-servidor` com a versão antiga sem servidor.
- Problemas conhecidos / próximos passos: escolher nome e trocar pacote → login Google; Play Console e cobrança;
  e-mail SES (até liberar, códigos aparecem no painel); ~3% das ofertas sem R$ lido (o app não aceita sozinho
  nesses casos); medir mais casos de passarela com as linhas `[ROTA]` e `[TRANSITO]`.
