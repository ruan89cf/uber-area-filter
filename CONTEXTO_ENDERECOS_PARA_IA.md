# Contexto para outra IA: problema dos endereços / ruas das zonas (20/11/2026)

O dono quer saber se você consegue uma solução **melhor** do que a que foi feita.
Abaixo: o problema, como o app decide hoje, o que já foi feito, como validamos e o que ficou em aberto.

---

## 1. O problema (relato do dono, motorista de moto no Rio/Caxias)

- Em **Duque de Caxias**: "muito problema com rua que não existe", "ruas que eu selecionei não foram computadas", "muito erro de rua não encontrada".
- O app (Android, Kotlin) lê as ofertas da 99/Uber por OCR e **aceita/recusa sozinho** conforme as **zonas desenhadas no mapa**.
- Palpite do dono: "estourou o limite ao salvar muitas zonas ao mesmo tempo".

## 2. Regras do dono (obrigatórias)

- **Tolerância zero:** embarque ou destino fora da zona, **mesmo 1 metro**, é FORA (recusa). Até ~100 m fora deve aparecer como "fora" (ele pode aceitar manualmente com o botão ✓ "aceitar se tocar de novo").
- **Nunca aceitar sozinho** o que for incerto (incerto = o card toca e ele decide).
- **Qualquer mudança de regra de zona: perguntar ao dono antes.**
- Ele confirmou: em Caxias, "Avenida Raul Soares" (99) e "Rua Raul Soares" (mapa) são **a mesma rua**.
- Não instalar no celular nem fazer commit sem ele pedir. Mensagens para ele: português simples e curto.

## 3. Como o app decide se um endereço está dentro (pipeline atual)

Arquivo principal: `app/src/main/java/com/ruan/uberareafilter/engine/AreaEvaluator.kt` → `checkAddressInArea(...)`

1. `AddressParser.parse(endereço)` (`engine/AddressParts.kt`) → POI, rua (`StreetKey` = tipo + "núcleo" do nome normalizado, com abreviações expandidas), número, bairro, cidade.
2. `streetEvidence(...)` compara a rua com as **listas de ruas da zona**:
   - **INTERNAL**: rua inteira dentro da zona → pode aprovar **só pelo nome**;
   - **TRUSTED**: rua marcada ★ pelo dono no histórico;
   - **TOUCHES**: rua que encosta/cruza a divisa → precisa do número no mapa;
   - **NOT_IN_ZONE**: não está em nenhuma lista;
   - **UNKNOWN**: zona sem lista.
   - As listas vêm do **índice de ruas** (`ZoneStreetIndex`: internas/divisa), montado ao salvar as zonas a partir dos **tiles vetoriais z14 do OpenFreeMap** (dados OpenStreetMap) em `map/OpenFreeMapStreetFetcher.kt` → `buildStreetIndex`.
3. `locate(...)`: **Geocoder do Android** (Google, no celular), consultas em paralelo (com/sem número, com/sem caixa da zona) + bairro. Cada resultado é validado em `GeoCandidateRules.classify` (mesma rua, mesmo bairro/cidade) → `GeoFix` com precisão **NUMBER / NEIGHBOR / STREET / AREA**.
4. `withRemoteFallback(...)`: se a rua é NOT_IN_ZONE ou TOUCHES e o celular **não achou o número**, pergunta à **AWS** (servidor `/v1/geocode` → Amazon Location Places v2 Geocode, HERE). Resultado validado em `GeoCandidateRules.classifyRemote`: nome da rua precisa bater (o tipo pode mudar) **e** (bairro bate **ou**, no embarque, a distância até o GPS do motorista bate com a distância mostrada no card — `PickupHint`).
5. `LocationRules.decide(...)` (`engine/LocationRules.kt`), em ordem:
   1. zona proibida;
   2. prova pelo GPS do motorista (embarque);
   3. **NUMBER**: ≥40 m para dentro → DENTRO; fora da linha → FORA (com metros), ou incerto se a rua é interna; resto → incerto "na divisa";
   4. **NEIGHBOR** (número vizinho): dentro só se ≥ 40 m + folga; vizinho fora da linha → FORA; resto → incerto;
   5. **rua inteira**: a caixa da rua (MapView da AWS) cabe toda na zona com 40 m de folga → DENTRO (só para NOT_IN_ZONE/UNKNOWN);
   6. pela lista: INTERNAL/TRUSTED → DENTRO (salvo sinal de rua homônima); TOUCHES → "trecho fora" se longe, senão incerto; NOT_IN_ZONE → incerto se o centro da rua está fundo dentro, senão FORA ("não achada no mapa" quando nada foi achado).
6. Qualquer FORA → recusa automática. Incerto → toca para o dono decidir. Os dois DENTRO → aceita.

## 4. Causas encontradas

1. **Atalho:** rua fora da lista era recusada **sem procurar no mapa**. Num registro de uma tarde (v3.20) houve **180** recusas "fora da área" sem metros. Em Caxias o OpenStreetMap não tem várias ruas (ex.: Rua Caçapava).
2. **Avenida x Rua:** o mesmo nome com tipo diferente contava como ruas diferentes, tanto na lista quanto na validação do Geocoder.
3. **Salvar zonas:** o índice era montado para todas as zonas juntas (limite de 72 tiles e 30 s no total). A lista de ruas tinha limite de 28 tiles no total. Salvar de novo durante a análise era ignorado. Mudar qualquer zona invalida o índice de todas (o hash da geometria inclui todas as zonas).
   Com as 6 zonas do dono foram precisos 21 tiles, então o limite não estourou naquele momento.
4. **Leitura do endereço:**
   - "Comte." não era expandido para "Comandante";
   - o OCR lê "I" como "l" no início da palavra ("Rua ltacora");
   - "1.465" (milhar com ponto) não era entendido como número.
5. **Mistério ainda aberto:** as zonas 4, 5 e 6 do dono (Caxias) **sumiram** por volta das 18:48 (a cópia das 19:02 no servidor tem só 3 zonas). O registro depois das 18:13 não chegou ao servidor. Causa desconhecida; o dono ainda não disse se apagou de propósito.

## 5. O que já foi feito

**3.21 — publicada (obrigatória):**
- fim do atalho: toda rua é procurada no mapa;
- Avenida x Rua = mesma rua (vira TOUCHES, número conferido);
- reserva da AWS pelo servidor, com validação de nome e bairro;
- rota `/v1/geocode` em `server/lambda/index.mjs` (`routeGeocode`): limite de 300/dia por pessoa, contador `GEOQ#sub#dia` em `store.mjs`;
- a chave Amazon Location `filtro-inteligente-rotas` ganhou `geo-places:Geocode` e `SearchText`.

**3.22 — compilada, NÃO publicada:**
- **Índice zona por zona:** 150 tiles e 25 s por zona; cada zona é gravada assim que termina; 2ª tentativa para as que falharem; roda em escopo próprio (sair da tela não cancela); se salvar de novo, refaz no final. Ver `StreetIndexRefresher.kt` e o fluxo em `ui/MapAreaActivity.kt`.
- Lista de ruas com limite **por zona** (60 tiles).
- **Número vizinho (NEIGHBOR):** diferença de até 100 números; folga = max(100 m, 2 m × diferença). A AWS devolve o número cadastrado mais perto (ex.: 271 para o 282).
- **Rua inteira dentro:** caixa da rua até 1.500 m de lado, amostrada a cada ~50 m.
- Servidor (já em produção): `IntendedUse: "Storage"`, porque os termos da AWS (82.4) só permitem guardar/fazer cache de geocodificação marcada assim. Também devolve `bbox` para resultados do tipo rua.
- Correções de leitura: Comte/Cmdte/Comdte, outras abreviações, "l" → "I" no início de palavra (`\bl(?=consoante)`), milhar com ponto.

**Testes:** 175 testes unitários passando; 22 no servidor.
- Rodar: `gradlew testReleaseUnitTest` com JAVA_HOME = jbr do Android Studio.
- Rodar o servidor: `node --test server.test.mjs` em `server/lambda`.

## 6. Validação feita (para comparar com a sua solução)

Banco de provas: `app/src/test/java/com/ruan/uberareafilter/ValidacaoOlariaTest.kt`.
- Só roda se existir `app/build/validacao/RODAR`.
- Usa `AreaEvaluator.verdictFor` (lógica real) + índice real do OpenFreeMap + respostas da AWS já buscadas (`aws_respostas.tsv`).
- As perguntas pendentes à AWS ficam em `aws_pedidos.tsv`.

Dados:
- **Zona:** divisa oficial do bairro Olaria (OpenStreetMap/Nominatim, 64 pontos, 3,7 km²), em `app/build/validacao/olaria_zona.json`.
- **Endereços:** 2.694 endereços distintos extraídos dos registros (`logs_celular/**`). A amostra testada tem **794**: 326 de Olaria, 293 de bairros vizinhos, 75 sem bairro e 100 de bairros longe.
- **Prova independente (597 endereços):**
  - número exato achado na AWS com rua e bairro conferidos → posição real: ≥100 m para dentro = dentro; ≤−100 m = fora; entre os dois = divisa;
  - sem isso, o bairro do card: Olaria = dentro; centro do bairro a ≥2,5 km fora = fora.

Resultado (depois das correções):

| Decisão do app | Prova: dentro | Prova: fora | Divisa (±100 m) | Sem prova |
|---|---|---|---|---|
| Aceitou | 235 | **0** | 34 (todos do lado de dentro) | 6 |
| Incerto (dono decide) | 36 | 9 | 15 | 44 |
| Recusou | 6 | 255 | 7 | 147 |

**As 6 recusas que estavam dentro:**
- Travessa Lino de Freitas (3): a AWS não conhece; o Google do celular acha;
- Avenida Central 65 e Praça André Ernesto de Andrade: nenhum mapa disponível no PC acha;
- Av. Brasil 9020: regra própria do dono (lado da Av. Brasil), não é erro.

**Limitações da validação:**
- no PC **não existe o Geocoder do Google**, então ela simula "o celular não achou";
- a prova pelo número usa a AWS, que também é a reserva do app, então é parcialmente circular nesses casos;
- a prova pelo bairro tem ruído perto da divisa.

## 7. Em aberto / ideias que não foram feitas

1. **Rua que nenhum mapa acha** hoje é recusada. Proposta (precisa do OK do dono): se o centro do **bairro do card** fica bem dentro da zona, deixar **incerto** em vez de recusar.
2. Rua sem tipo no card ("Delfim Carlos, 350, Olaria") não é reconhecida como rua.
3. Endereço só com ponto de referência (BRT, clube, parada de ônibus) depende do Geocoder do celular.
4. A 99 e a HERE dão **bairros diferentes** para o mesmo endereço (ex.: Parque Duque x Jardim 25 de Agosto). O resultado da AWS é descartado, salvo no embarque com GPS. No destino não há essa prova extra.
5. **Ruas aprendidas:** quando um número de rua fora da lista cai fundo na zona, sugerir a rua para o dono confirmar com um toque (vira ★), guardada na conta.
6. **Cache no servidor** dos endereços achados pela AWS (permitido com `Storage`).
7. **Validação no próprio celular** (com o Google), precisa do celular no cabo.
8. **API paga do Google:** considerada; o celular já usa Google pelo Geocoder do Android.
9. **Não pode:** montar a lista de ruas da zona com dados da AWS (tiles ou varredura de pontos). Os termos 82.4(a) proíbem "scrape, systematically collect, store or cache" os dados da Amazon Location, e há risco de bloqueio da conta que faz trânsito e geocodificação.

## 8. Critérios para uma solução "melhor"

- **Zero aceites de corrida fora da zona** (inegociável).
- Menos recusas de corridas que estão dentro, e menos "incertos" em endereços claramente dentro.
- Decisão rápida: a oferta dura ~15 s; hoje o local leva ~0,5–1,5 s.
- Custo baixo: AWS limitada a 300 buscas/dia por pessoa.
- Respeitar os termos da AWS e a privacidade: não mandar dados do dono para serviços novos sem ele pedir.
- Funcionar com dados ruins do OpenStreetMap em Caxias.

## 9. Estado do repositório e onde achar as coisas

- **Nada commitado** desde o commit da v3.9; há muitas mudanças locais. Não commitar segredos: `server/secrets`, `traffic.properties`, `keystore`, `google.properties`.
- Publicar versão: `python -I tools/publicar_versao.py --notas "..." [--obrigatoria]`.
- Servidor: `powershell -NoProfile -ExecutionPolicy Bypass -File server/deploy.ps1` (AWS sa-east-1, Lambda `filtro-api`).
- Registros do celular: `logs_celular/<data>/` e `logs_celular/conta/` (baixados da conta), incluindo as cópias de zonas `cf_zones_*.gz`.
- Código relevante:
  - `engine/AreaEvaluator.kt`, `engine/LocationRules.kt` (inclui `GeoCandidateRules`), `engine/AddressParts.kt`, `engine/GeoMath.kt`;
  - `map/OpenFreeMapStreetFetcher.kt`, `map/StreetIndexRefresher.kt`, `ui/MapAreaActivity.kt`;
  - `account/AccountGate.kt` (`geocode`), `service/UberAccessibilityService.kt` (liga o gancho da AWS);
  - `server/lambda/index.mjs` (`routeGeocode`), `server/lambda/store.mjs`;
  - testes em `app/src/test/java/com/ruan/uberareafilter/CaxiasStreetsNov20Test.kt`.
- Atenção: outra sessão de IA também mexe neste repositório. Combine com o dono para não editarem os mesmos arquivos ao mesmo tempo.
