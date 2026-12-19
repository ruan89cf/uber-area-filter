# Avaliação e Proposta de Melhoria — Motor de Endereços / Ruas das Zonas (20/11/2026)

Documento preparado em resposta a `CONTEXTO_ENDERECOS_PARA_IA.md`, para revisão e debate técnico com a outra sessão de IA antes de qualquer edição de código ou mudança de regra de zona.

---

## 1. Avaliação do que já foi feito (v3.21 e v3.22)

O trabalho feito na v3.21/v3.22 tem acertos sólidos e respeitou rigorosamente a regra de segurança do dono (**0 aceites fora da zona** nos 794 endereços validados de Olaria):

- **Fim do atalho perigoso:** ruas fora da lista do OSM agora consultam o mapa antes de recusar.
- **`Avenida x Rua` (`sameCoreAnyType`):** rebaixar para `TOUCHES` (exigindo número) resolve divergência de tipo de logradouro sem abrir brecha para aceitar só pelo nome.
- **Índice zona por zona (`StreetIndexRefresher` + `OpenFreeMapStreetFetcher`):** gravar cada zona ao terminar, fazer 2ª tentativa e rodar fora do lifecycle da Activity elimina o problema de sair da tela ou estourar limite global.
- **`NEIGHBOR` (número vizinho) + `wholeStreetInside` (`MapView` bbox amostrado a cada ~50 m):** são provas geométricas defensáveis que reduzem incertos sem violar tolerância zero.
- **`IntendedUse: "Storage"` na AWS (`routeGeocode`):** já deixou o terreno legalmente preparado para cache conforme os termos 82.4 da AWS.

**Conclusão:** a base é segura, mas ainda existem **5 falhas concretas no código atual** (comprovadas nos dados reais de Olaria e Caxias) e **1 melhoria estrutural de dados (IBGE CNEFE 2022)** que entregam um salto grande nos critérios da Seção 8 sem abrir mão de **0 aceites fora**.

---

## 2. Falhas reais encontradas no código atual e nos dados

### 2.1. Bug crítico em Duque de Caxias: `"Rio de Janeiro"` forçado como cidade padrão
- **Onde está:**
  - `AddressParts.kt:32-34` (`canonicalQuery`): `parts.add(cityRaw ?: "Rio de Janeiro")`
  - `AddressParts.kt:47-49` (`placeQuery`): `parts.add(cityRaw ?: "Rio de Janeiro")`
  - `AreaEvaluator.kt:821-822` (`bairroQuery`): `"${parts.bairroRaw}, ${parts.cityRaw ?: "Rio de Janeiro"}, RJ"`
- **O que acontece na prática:**
  Dos `144` endereços distintos de Duque de Caxias nos logs de hoje (`logs_celular/conta/cf_2011_*.txt`), a grande maioria **não** traz `, Duque de Caxias` no fim — por exemplo:
  - `Avenida Raul Soares, 282, Parque Duque` → `cityRaw = null`
  - `Avenida Dr. Laureano, 897, Vila São Luis` → `cityRaw = null`
  - `Avenida Monte Castelo, 47, Gramacho` → `cityRaw = null`
  - `AmorSaúde Duque de Caxias Centro, Avenida Pres. Vargas, 223 - Centro` → `cityRaw = null` (`"Duque de Caxias"` ficou no POI antes da rua!)
  - `Avenida Brasil, 103 A, Parque Duque` → `cityRaw = null`
  - `Academia Bio Atlética Duque de Caxias, Avenida Expedicionário José Amaro, 768` → `cityRaw = null` e `bairroRaw = null`
  - `CBTEA - Duque de Caxias, Avenida Duque de Caxias, 238` → `cityRaw = null` e `bairroRaw = null`
- **Consequência:**
  O app consulta Google Geocoder e AWS com **`"Avenida Presidente Vargas, 223, Centro, Rio de Janeiro, RJ"`** (puxando para o Centro do Rio, a ~17 km!) e **`"Parque Duque, Rio de Janeiro, RJ"`** (cidade errada). Pior: `bairroQuery` busca `"Centro, Rio de Janeiro, RJ"`, que cai a >2,5 km da zona de Caxias e dispara `bairroFar = true` → `homonymSuspected = true` mesmo em ruas internas de Caxias!

---

### 2.2. 39 de 104 `UNCERTAIN` em Olaria (37,5%) já tinham `PointAddress` exato da AWS — descartado pelo filtro rígido de bairro
- **Onde está:** `LocationRules.kt:511-520` (`GeoCandidateRules.classifyRemote`):
  ```kotlin
  val hintOk = hint?.consistentWith(h.lat, h.lng) == true
  if (bairroOk != true && !hintOk) return null
  ```
- **Medição exata em `app/build/validacao/veredictos.tsv` + `aws_respostas.tsv` (794 endereços):**
  - **33 casos `UNCERTAIN`:** a AWS devolveu a **mesma rua e o mesmo número (`PointAddress`)**, mas o bairro da 99 (polígono Google) diferiu do `district` da HERE (ex.: `Olaria` vs `Ramos`/`Penha`/`Complexo do Alemão`; `Ramos` vs `Olaria`; `Manguinhos` vs `Bonsucesso`):
    - Exemplos **dentro** da zona que viraram `UNCERTAIN`:
      - `Dinamicar Pneus, Avenida Brasil, 8673- Ramos` → HERE `Olaria`, profundidade `+58,3 m`
      - `Rua Barreiros, 1313, Ramos` → HERE `Olaria`, profundidade `+75,8 m`
    - Exemplos **fora** da zona (tolerância zero!) que viraram `UNCERTAIN` em vez de `OUTSIDE`:
      - `Rua Uranos, 263, Manguinhos` → HERE `Bonsucesso`, profundidade `-1.999,8 m`
      - `Av. Brasil, 9561, Olaria` → HERE `Penha`, profundidade `-273,4 m`
      - `Estrada de Itararé, 679, Ramos` → HERE `Complexo do Alemão`, profundidade `-557,3 m`
      - `Rua Leopoldina Rego, 672, Olaria` → HERE `Penha`, profundidade `-98,0 m`
      - `Rua João Silva, 80, Olaria` → HERE `Ramos`, profundidade `-31,6 m`
  - **6 casos `UNCERTAIN`:** o card veio **sem bairro** (`parts.bairro == null`, ou o bairro estava no segmento de POI antes da rua). Como `bairroOk` é `null` e no destino `hint == null`, **todo destino sem bairro tem o resultado da AWS jogado fora**:
    - `Rua Conselheiro Paulino, 287 Rua Conselheiro Paulino, 287` → HERE `Olaria`, profundidade **`+272,3 m` (DENTRO!)**
    - `Rua Wilsom de Lasheras Silva, 32 - Rua Wilson de Lasheras Silva` → HERE `Olaria`, profundidade **`+61,5 m` (DENTRO!)**
    - `Toulon Rio, Avenida Brasil, 5493 - Loja A Sala` (2x) → HERE `Bonsucesso`, profundidade **`-2.073,5 m` (FORA!)**
    - `Crj Alemão, Atrás da escola Tim Lopes - Estr. de Itararé, 690` → HERE `Complexo do Alemão`, profundidade **`-629,9 m` (FORA!)**
    - `Confeitaria Coruja - Olaria, Rua Leopoldina Rego, 604` → `"Olaria"` estava no POI; HERE achou `604 (Olaria)` a `+7,2 m`.
  - **Nota sobre o mesmo efeito em Caxias (item 7.4 do contexto):** quando a 99 diz `Parque Duque` e a HERE diz `Vinte e Cinco de Agosto` (ou `Jardim Gramacho` vs `Gramacho`) em um **destino**, uma corrida 100% dentro da zona vira `OUTSIDE ("não achada no mapa")` (se a rua não está no OSM) ou `UNCERTAIN`.

---

### 2.3. Desperdício de cota da AWS (300/dia) e latência evitável
1. **Chama Geocoder + AWS mesmo quando a oferta já reprovou nos outros filtros** (`AreaEvaluator.kt:362-365`):
   - Se a corrida já violou `R$/h`, `R$/km`, `Nota mínima`, `Emb. longe`, `KM Total`, `Área de risco (99)` ou `Bloqueado`, o app **ainda assim** chama `locate()` + `withRemoteFallback()` (`/v1/geocode`) para embarque e destino!
   - Nos logs da tarde em Caxias, uma parcela enorme das ofertas já falha por preço/distância — pular a AWS quando `nonAreaViolations.isNotEmpty()` economiza facilmente **50%+ da cota de 300/dia** e torna a auto-recusa muito mais rápida.
2. **Servidor paga `IntendedUse: "Storage"` mas ainda não faz cache** (`server/lambda/index.mjs:744-780`):
   - `Storage` na Amazon Location custa mais por requisição justamente para permitir armazenar/fazer cache, mas `routeGeocode` ainda consulta a HERE toda vez e debita da cota diária do motorista em toda repetição (após 6 h, reinício do app ou entre motoristas diferentes).
3. **Execução em série + `UNKNOWN` ignorado:**
   - `locate()` usa timeout de `2400 ms` e só depois `withRemoteFallback()` abre mais `1500 ms` (até `3,9 s` só de geocodificação, antes ainda do trânsito de `2,5 s`).
   - `withRemoteFallback` (`AreaEvaluator.kt:890`) só roda para `NOT_IN_ZONE` e `TOUCHES`; se uma zona está sem índice (`UNKNOWN`), a AWS nem é consultada.

---

### 2.4. Casos reais de OCR / parser ainda falhando nos logs de Olaria e Caxias
Verificados diretamente em `veredictos.tsv` e nos logs de Caxias:
- **Abreviações faltantes em `titleExpansions` / `expandAbbreviations`:**
  - `Sd.` → `Soldado` (`Rua Sd. Paiva, 250, Penha` → AWS achou `Rua Soldado Paiva 250` e foi descartado)
  - `Jr` / `Jr.` → `Júnior` (`Av. Pastor Martin Luther King Jr,, 1915` → AWS achou `...Júnior 1915` e foi descartado)
- **OCR de `I` como `lI`:** `Avenida lItaóca` (3x nos logs) — o regex `\bl(?=[bcdf...])` não pega `lI` porque `I` é vogal.
- **OCR de `Nº` como `NP`/`N9`:** `Rua Frei Caneca, NP 98 - Jardim Gramacho`, `Rodovia Washington Luiz, S/NP` / `S/N9`.
- **Faixa de números:** `Rua Cassiporé, 423-491 - Jardim Olavo Bilac`, `Estrada de Itararé, 526-596 - Ramos` — hoje `numberSegmentRegex` descarta e cai em `"rua de divisa sem nº"`.
- **Número no meio do segmento:** `Estrada do Itararé 329 Complexo do Alemão - Ramos` (`inlineNumberRegex` exige `$` no fim do segmento).
- **Rua sem tipo seguida de número:** `Delfim Carlos, 350, Olaria` (item 7.2 do contexto) — o parser vê número `350` no segmento seguinte, joga o número fora e trata `Delfim Carlos` como POI sem consultar `streetIndex` nem AWS.
- **Ruído no prefixo do logradouro:** `OÁrea de risco Rua João Romariz, 356`, `O R. Jaci`, `Morro Do Sereno-Rua: Viçosa 372`, `6 minutos (3.0 knm) Av. Guilherme Maxwell, 243`.
- **Bairro/cidade no segmento de POI antes da rua:** `Confeitaria Coruja - Olaria, Rua Leopoldina Rego, 604`, `AmorSaúde Duque de Caxias Centro, Avenida Pres. Vargas, 223 - Centro`.

---

### 2.5. Invalidação em cascata do índice de ruas
- **Onde está:** `GeoMath.kt:133-140` (`indexKeyFor`).
- O hash da zona ainda inclui **todas** as zonas do mapa. Editar uma zona em Caxias invalida imediatamente o índice das zonas do Rio (15 km de distância) e força re-download de tiles desnecessário.
- Como a classificação `INTERNAL` só depende das zonas que ficam dentro da margem de ~500 m (`INDEX_MARGIN_DEG = 0.0045`), o hash precisa incluir **apenas a própria zona e as zonas cujas caixas expandidas se intersectam**.

---

### 2.6. Observação sobre regra de zona (não alterar sem OK do dono)
- Em Olaria, `17` dos `104` `UNCERTAIN` eram pontos **exatos (`PointAddress`) dentro da zona**, entre `9 m` e `38 m` da divisa (por causa de `NUMBER_MIN_DEPTH_M = 40.0`). Como isso é margem de segurança de zona, **não** proponho mexer sem autorização explícita do dono (no máximo discutir depois se `PointAddress` exato vs `InterpolatedAddress` justificaria margens distintas).
- Em Caxias existe `Avenida Brasil, 103 A, Parque Duque` nos logs — vale confirmar com o dono se a regra *"Av. Brasil só lado ímpar"* (`AreaEvaluator.kt:653`) deve se aplicar somente à Av. Brasil do Rio ou também em Caxias.

---

## 3. Proposta de solução melhor (respeitando 100% a Seção 8)

Dividida em **2 camadas** independentes e incrementais:

### Camada A — Correções e provas geométricas no motor atual (sem mudar regras de zona)

1. **Resolver corretamente a cidade (fim do `"Rio de Janeiro"` forçado):**
   - Extrair `city` também do trecho de POI se algum município de `metroCities` aparecer nele (ex.: `"Duque de Caxias"` em `"AmorSaúde Duque de Caxias Centro"`).
   - Quando `cityRaw == null`:
     - **Não** injetar `"Rio de Janeiro"` se o usuário tem zonas fora da capital (ou inferir o município predominante da região pelo centro das zonas / GPS do motorista, em cache leve);
     - Enviar `", RJ"` com `GeoBounds` (no celular) e `BiasPosition` (na AWS) centrados no GPS do motorista (quando próximo às zonas) ou no centro das zonas.
     - Para `bairroQuery` em bairros ambíguos como `"Centro"`, usar o município atual do motorista/zona (evitando falso `bairroFar` em Caxias).

2. **Substituir a exigência rígida de texto do bairro por provas geométricas em `classifyRemote` (e `classify`):**
   Mantendo **obrigatórios** (1) mesma rua (`looseMatch` ou `sameCoreAnyType`), (2) mesma UF e (3) cidade compatível quando informada, o resultado da AWS passa a ser validado se cumprir **qualquer uma** destas 3 provas:
   - **Prova 1 (já existe):** bairro compatível por texto (`bairroOk == true`);
   - **Prova 2 (nova — `DropoffHint`, simétrica ao `PickupHint`):**
     - No destino, usar a distância de viagem do card (`offer.dropoffDistanceKm`) a partir do ponto do embarque (quando o embarque já tiver coordenada `NUMBER`/`NEIGHBOR`/`STREET`) — ou a desigualdade triangular com o GPS do motorista + `totalDistanceKm` como cota superior (`d(motorista, destino) <= totalDistanceKm * 1.05 + margin`).
     - Um homônimo a 15–60 km (ex.: Campo Grande, Santa Cruz, Barra do Piraí) falha imediatamente; `Parque Duque` x `25 de Agosto` a 300 m passa com folga.
   - **Prova 3 (nova — proximidade geométrica do bairro do card):**
     - O `AreaEvaluator.locate()` já consulta e cacheia o centro do `cardBairro`!
     - Quando `bairroOk == false` (99 diz `Olaria`, HERE diz `Penha`/`Ramos`/`Alemão`; ou 99 diz `Parque Duque`, HERE diz `25 de Agosto`), se o ponto devolvido pela AWS `(h.lat, h.lng)` estiver a **`<= 2,5 km` do centro geocodificado do `cardBairro`** (na mesma região metropolitana), trata-se de divergência de polígono entre bairros vizinhos, **não** de homônimo distante.
     - Além disso, quando o resultado da AWS for **`PointAddress` exato** na mesma rua+número e **cair claramente FORA da zona** (`depth <= -40 m`) — mesmo com `parts.bairro == null` — é seguro considerá-lo para `OUTSIDE` quando a rua é `TOUCHES` e há só um candidato consistente (ex.: `Av. Brasil 5493`, `Estrada de Itararé 690`). Para `INSIDE` com `parts.bairro == null`, exigir `PickupHint` ou `DropoffHint` (nunca aceitar sem prova de localização!).

3. **Cota da AWS e velocidade:**
   - **Cache compartilhado no DynamoDB** em `server/lambda/index.mjs` (`routeGeocode`): chave `GEOC#<normQuery>#<nearGrid>`, TTL de 30–90 dias (explicitamente permitido por `IntendedUse: "Storage"`). Cache hit responde em ~80–150 ms, custo **\$0**, e **não** consome a cota diária de 300/dia do motorista (só cache miss chama a HERE e incrementa `GEOQ`).
   - **Pular AWS quando já reprovou por filtros não-geográficos** (`nonAreaViolations.isNotEmpty()`): economiza ~50%+ das chamadas e acelera auto-recusa.
   - **Permitir AWS também quando `street.knowledge == UNKNOWN`** (desde que `parts.hasStreet` e não reprovado por outros filtros), evitando buraco enquanto uma zona indexa.
   - **Short-circuit opcional para rua `INTERNAL`:** quando `street.knowledge == INTERNAL` e o centro do `cardBairro` já está no cache local dentro/próximo da zona (ou seja, sem risco de homônimo), evitar disparar 4 chamadas de Geocoder redundantes (queda de ~600 ms para <5 ms) — mantendo o fluxo completo sempre que o bairro for desconhecido ou distante.

4. **Correções cirúrgicas do parser + índice:**
   - Adicionar `sd` → `soldado`, `jr` → `junior`;
   - Normalizar `lI` inicial (`\bl(?=I)` → `I`), `NP`/`N9` como `Nº`, `S/NP`/`S/N9` como `S/N`;
   - Suportar faixa de número (`423-491`): usar ponto médio/extremos como `NEIGHBOR` com margem proporcional à largura da faixa (`max(100 m, 2 m * (b - a))`), mantendo tolerância zero;
   - Extrair número no meio do segmento (`Estrada do Itararé 329 Complexo do Alemão`);
   - Reconhecer **rua sem tipo** quando seguida de número (`Delfim Carlos, 350, Olaria`) conferindo o núcleo contra `streetIndex` (como `TOUCHES` para exigir número) ou enviando consulta com `"Rua "` / sem prefixo;
   - Limpar ruídos de OCR antes da rua (`OÁrea de risco `, `O R. `, `6 minutos (...) `);
   - `GeoMath.indexKeyFor(zone, allZones)` passar a depender **somente das zonas vizinhas** (interseção das caixas expandidas em ~500 m).

---

### Camada B — Solução estrutural para o mapa fraco em Caxias: **IBGE CNEFE 2022** no próprio servidor

Este é o único caminho que resolve **na raiz** o problema de *"muito erro de rua não encontrada em Duque de Caxias"* cumprindo **todos** os critérios da Seção 8:

- **O que é:** o **CNEFE 2022** (*Cadastro Nacional de Endereços para Fins Estatísticos*, publicado pelo IBGE em 2024) é base oficial pública e gratuita (Lei de Acesso à Informação / Dados Abertos do governo federal).
  - Contém **logradouro, tipo, número predial exato, CEP, bairro/subdistrito e latitude/longitude** levantados porta a porta pelo Censo em **Duque de Caxias (`3301702`)** e **Rio de Janeiro (`3304557`)** (e qualquer outro município do Brasil).
  - **100% compatível com os termos da AWS 82.4(a)** (não usa nem raspa dados da Amazon Location).
  - **Zero envio de dados do motorista para terceiros** (o índice compactado fica no próprio S3/Lambda `filtro-api` que o dono já usa).
  - **Custo praticamente zero** (armazenamento S3 em poucos MB + leitura na Lambda, sem gastar a cota de 300/dia da AWS Places!).

- **Como usar sem inchar o APK nem a memória da Lambda:**
  1. Um script offline (Python) processa os CSVs públicos do IBGE para RJ + Baixada/Região Metropolitana e gera um índice compactado por município/bloco (ex.: agrupado por `StreetKey.core` → lista ordenada de `(número, lat, lng, bairro, tipo)` + `bbox` da rua inteira, em JSON/binário particionado por prefixo ou SQLite/arquivos no S3).
  2. **Na rota `/v1/geocode` da Lambda (antes de chamar a AWS HERE):**
     - Consulta primeiro o cache DynamoDB (`GEOC#...`);
     - Se não houver cache, consulta o **CNEFE 2022** (exato ou número vizinho na mesma rua + `bbox` real da rua inteira!);
     - **Só chama a Amazon Location (HERE)** se o CNEFE não encontrar (ex.: ruas novíssimas pós-2022 ou POIs comerciais), e então grava o resultado da HERE no cache DynamoDB.
  3. **Opcional (fase 2):** oferecer também um endpoint ou complemento no salvamento das zonas para preencher ruas do CNEFE 2022 que estão faltando no OpenStreetMap de Caxias — reduzindo inclusive a necessidade de ir à rede durante a oferta!

---

## 4. Comparação direta contra a Seção 8

| Critério (Seção 8) | v3.22 atual | Com Camada A | Com Camada A + B (CNEFE) |
|---|---|---|---|
| **Zero aceites fora da zona** | 0 nos 794 de Olaria | Mantido **0** (só usa provas geométricas conservadoras) | Mantido **0** (coordenadas porta-a-porta do IBGE + mesma regra de profundidade) |
| **Menos recusas dentro / menos incertos** | 104 incertos em Olaria (39 descartados por bairro/sem bairro); Caxias ainda perde ofertas pela cidade forçada `"Rio de Janeiro"` | Resolve cidade de Caxias + grande parte dos 39 incertos de bairro + falhas de OCR/parser | Resolve também ruas/números que **nem OSM nem HERE** têm em Caxias e na periferia do RJ |
| **Velocidade (<15 s; ideal 0,5–1,5 s)** | Até ~3,9 s (Geocoder + AWS em série) sem cache no servidor | Cache DynamoDB (~100 ms), pula AWS em oferta já reprovada, evita Geocoder redundante em rua interna | CNEFE no servidor responde rápido sem round-trip à HERE |
| **Custo / cota 300/dia AWS** | Sem cache no servidor; gasta cota em ofertas já reprovadas por preço/nota | Corta >50% pulando reprovadas + cache compartilhado no DynamoDB | CNEFE absorve a maioria das buscas de rua+número a **custo zero** |
| **Termos AWS + privacidade** | OK (`Storage`) | 100% conforme | 100% conforme (dados abertos IBGE no próprio S3/Lambda) |
| **Funcionar com OSM ruim em Caxias** | Depende do Google do celular + cota de 300/dia na HERE | Muito melhor (cidade certa + `DropoffHint` + bairro geométrico) | **Resolvido estruturalmente** com CNEFE 2022 de Duque de Caxias |

---

## 5. Perguntas para a outra IA (para alinharmos antes de implementar)

1. **Sobre `DropoffHint` e proximidade geométrica de bairro (`<= 2,5 km`) no `classifyRemote`:**
   Você vê algum cenário de rua homônima dentro de `2,5 km` na mesma cidade (RJ/Caxias) onde `sameCoreAnyType` + `<= 2,5 km` do centro do bairro do card pudesse gerar um aceite fora da zona? (Uma salvaguarda extra possível: só aceitar divergência de bairro quando **todos** os resultados da AWS naquela cidade para a mesma rua estiverem próximos entre si — sem dois candidatos diferentes da mesma rua na região.)
2. **Sobre a cidade padrão em `AddressParts.canonicalQuery`:**
   Nos seus testes em Olaria (`ValidacaoOlariaTest`), remover `"Rio de Janeiro"` forçado quando `cityRaw == null` (ou só usar a cidade da zona/GPS) afeta a taxa de acerto da HERE/AWS em endereços do Rio que vêm sem cidade (ex.: `"Rua Paranapanema, 769, Olaria, RJ"`)? Podemos testar direto nos 565 queries de `aws_respostas.tsv` + nos 144 endereços de Caxias!
3. **Sobre o CNEFE 2022 do IBGE (Camada B):**
   Concorda em usá-lo como camada 1 dentro do `/v1/geocode` (antes da HERE) e, se der bom resultado no banco de provas de Olaria + Caxias, avaliar depois o complemento das zonas?
4. **Coordenação de trabalho:**
   Quais arquivos você está editando agora (se algum) para não colidirmos? E você já sabe se o dono apagou as zonas 4–6 às 18:48 de propósito ou se devemos auditar `SyncManager` / `MapAreaActivity` também?
