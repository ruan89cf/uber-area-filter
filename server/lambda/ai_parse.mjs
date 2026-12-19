// Organizador hibrido de OCR via Amazon Nova Micro (AWS Bedrock, us-east-1).
// So e chamado quando o parser local do app encontra texto baguncado, sem numero ou com vazamento de mapa.
// Regra de ouro: a IA NUNCA decide aceitar/recusar e NUNCA pode inventar numeros ou ruas que nao estejam no OCR bruto.
import crypto from "node:crypto";

// Padrao primario: Google Gemini Flash-Lite (quando GEMINI_API_KEY esta configurada no SSM).
// Reserva automatica: AWS Bedrock (google.gemma-3-4b-it em sa-east-1 ou Nova Micro via BEDROCK_MODEL_ID).
const DEFAULT_GEMINI_MODEL = process.env.GEMINI_MODEL_ID || "gemini-3.5-flash-lite";
const DEFAULT_BEDROCK_REGION = process.env.BEDROCK_REGION || "sa-east-1";
const DEFAULT_MODEL_ID = process.env.BEDROCK_MODEL_ID || "google.gemma-3-4b-it";
// Timeout abaixo do budget de 2500 ms do app Android, deixando folga para RTT 4G + DynamoDB.
export const DEFAULT_AI_PARSE_TIMEOUT_MS = 1900;
const MEM_CACHE_MAX = 500;
const memCache = new Map();

let bedrockClient = null;
let bedrockSdkTried = false;
let BedrockConverseCommand = null;

const SYSTEM_PROMPT = [
  "Voce organiza linhas brutas de OCR de cards de corrida (99 ou Uber no Brasil) em JSON limpo.",
  "Regras estritas:",
  "1. Retorne SOMENTE um objeto JSON valido, sem markdown e sem explicacoes.",
  "2. Formato exato: {\"pickup\":{\"poi\":\"\",\"street\":\"\",\"number\":\"\",\"bairro\":\"\",\"city\":\"\"},\"dropoff\":{\"poi\":\"\",\"street\":\"\",\"number\":\"\",\"bairro\":\"\",\"city\":\"\"}}.",
  "3. Extraia APENAS o que existe literalmente nas linhas de entrada. NUNCA invente numero de porta, rua ou bairro.",
  "4. Ignore ruido de mapa atras do card (rotulos soltos/cortados), avisos como 'Area de risco', 'Espera media na retirada', precos (R$), notas, km e minutos.",
  "5. Se uma rua continuar na linha seguinte com o numero (ex: 'Rua X,' + '247'), junte o numero na mesma rua.",
  "6. Corrija apenas erros obvios de 1 caractere de OCR no tipo da via (ex: 'EAVenita' -> 'Avenida', 'Ri Janeiro' -> 'Rio de Janeiro', 'lguaperiba' -> 'Iguaperiba').",
  "7. Se um campo nao existir nas linhas, deixe string vazia \"\".",
  "8. No padrao 99/Uber no Brasil, o bairro oficial fica no fim do endereco, logo apos o numero da porta e/ou antes de '- Rio de Janeiro' / '- RJ'. Ignore complementos estranhos no meio (ex: 'Pizzaria Kanoa, Rua Romero Zander, rua bairro Barreto 78 Bonsucesso-Rio de Janeir...' -> poi='Pizzaria Kanoa', street='Rua Romero Zander', number='78', bairro='Bonsucesso', city='Rio de Janeiro'). Nunca apague o numero da porta se ele existir na linha."
].join("\n");

export function normalizeLooseText(s) {
  return String(s || "")
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9 ]+/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

function boundedEditDistance1(a, b) {
  if (a === b) return true;
  const la = a.length, lb = b.length;
  if (Math.abs(la - lb) > 1) return false;
  let i = 0, j = 0, edits = 0;
  while (i < la && j < lb) {
    if (a[i] === b[j]) { i++; j++; continue; }
    edits++;
    if (edits > 1) return false;
    if (la > lb) i++;
    else if (lb > la) j++;
    else { i++; j++; }
  }
  return true;
}

const META_LINE_RE = /(?:r\$\s*\d|\/km\b|\/h\b|corridas?\b|taxa\s*99|tarifa\s+base|espera\s+media|na\s+retirada|perfil\s+|verificad|exclusivo|aceitar|tenho\s+interesse|nao\s+afeta|\b[345][.,]\d{2}\s*\(\d+\))/i;
const LEG_HEADER_RE = /\b\d{1,3}\s*min(?:uto[s]?)?\s*(?:\(|[•·.*\-])\s*\d*/i;
const STREET_TYPE_PREFIX_RE = /^(?:rua|r\.?|avenida|av\.?|avda\.?|estrada|estr\.?|est\.?|travessa|tv\.?|trav\.?|praca|pca\.?|largo|alameda|al\.?|rodovia|rod\.?|beco|bc\.?|viela|via|ladeira|servidao|caminho|praia|viaduto)\s+/i;
const DIGIT_TOKEN_RE = /\d{1,5}/g;
const CEP_RE = /\b\d{5}-?\d{3}\b/g;

/**
 * Extrai o conjunto de sequencias numericas permitidas a partir das linhas de endereco do OCR bruto
 * (ignora linhas puras de preco, nota, km, minutos e CEPs).
 */
export function extractAllowedAddressDigits(rawLines) {
  const allowed = new Set();
  for (const raw of rawLines || []) {
    const line = String(raw || "").trim();
    if (!line) continue;
    const norm = normalizeLooseText(line);
    if (META_LINE_RE.test(norm)) continue;
    // Remove cabecalho "5 min (2,1 km)" se veio colado na mesma linha, e remove CEPs e milhares com ponto
    const cleaned = line
      .replace(/\b\d{1,3}\s*min(?:uto[s]?)?\s*\([^)]*\)/gi, " ")
      .replace(CEP_RE, " ")
      .replace(/(?<=\d)\.(?=\d{3}(?!\d))/g, "");
    if (LEG_HEADER_RE.test(line) && cleaned.replace(/[^a-zA-ZÀ-ÿ]/g, "").length < 3) continue;
    for (const m of cleaned.matchAll(DIGIT_TOKEN_RE)) {
      allowed.add(m[0]);
    }
  }
  return allowed;
}

function tokenGroundedIn(token, rawNorm, rawTokens) {
  if (!token) return true;
  if (rawNorm.includes(token)) return true;
  if (token.length >= 4) {
    for (const rt of rawTokens) {
      if (rt.length >= 4 && boundedEditDistance1(token, rt)) return true;
      if (rt.length >= 5 && (rt.startsWith(token) || token.startsWith(rt))) return true;
    }
  }
  return false;
}

/**
 * Validador deterministico anti-alucinacao:
 * - Todo digito em `number` PRECISA existir literalmente nas linhas de endereco do OCR bruto.
 * - `street`, `bairro` e `poi` precisam ter tokens ancorados nas linhas brutas (tolera erro de 1 letra de OCR).
 */
export function validateAiOffer(aiObj, rawLines) {
  const safeLines = (Array.isArray(rawLines) ? rawLines : [])
    .map((x) => String(x || "").trim())
    .filter(Boolean);
  const rawJoinedNorm = normalizeLooseText(safeLines.join(" "));
  const rawTokens = [...new Set(rawJoinedNorm.split(" ").filter((t) => t.length >= 2))];
  const allowedDigits = extractAllowedAddressDigits(safeLines);

  const sanitizeField = (v, max = 90) => String(v || "")
    .replace(/[\r\n\t]+/g, " ")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, max);

  const validateNumber = (rawNum) => {
    const s = sanitizeField(rawNum, 20).replace(/(?<=\d)\.(?=\d{3}(?!\d))/g, "");
    if (!s) return "";
    const mSingle = /^(?:n[o°º]?\.?\s*)?(\d{1,5})\s*([a-zA-Z])?$/.exec(s);
    if (mSingle) {
      const digits = mSingle[1];
      return allowedDigits.has(digits) ? digits : "";
    }
    const mRange = /^(\d{1,5})\s*([-–—/])\s*(\d{1,5})$/.exec(s);
    if (mRange) {
      if (allowedDigits.has(mRange[1]) && allowedDigits.has(mRange[3])) {
        return `${mRange[1]}${mRange[2] === "/" ? "/" : "-"}${mRange[3]}`;
      }
      return "";
    }
    return "";
  };

  const validateTextField = (rawVal, { isStreet = false } = {}) => {
    const clean = sanitizeField(rawVal, 90);
    if (!clean) return "";
    const norm = normalizeLooseText(clean);
    if (!norm) return "";
    // Nunca deixa vazar metadado da corrida ("Espera media", "Area de risco", "min (km)")
    if (/(?:espera media|na retirada|area de risco|taxa\s*99|tarifa base|nao afeta)/.test(norm)) return "";
    // Evita aceitar sigla/fragmento solto de mapa como rua (ex: "URAI" sem tipo de via)
    if (isStreet && !STREET_TYPE_PREFIX_RE.test(clean) && !norm.includes(" ")) {
      return "";
    }
    const core = isStreet ? norm.replace(STREET_TYPE_PREFIX_RE, "").trim() : norm;
    const words = core.split(" ").filter((w) => w.length >= 3 || (isStreet && /^\d{1,3}$/.test(w)));
    if (words.length === 0) {
      // Ex: "Rua A" ou "Via B"
      if (isStreet && /^[a-z0-9]{1,2}$/.test(core) && rawJoinedNorm.includes(core)) return clean;
      return "";
    }
    let grounded = 0;
    for (const w of words) {
      if (tokenGroundedIn(w, rawJoinedNorm, rawTokens)) grounded++;
    }
    const minNeeded = words.length === 1 ? 1 : Math.ceil(words.length * 0.5);
    return grounded >= minNeeded ? clean : "";
  };

  // Regra anti-troca de bairro por complemento no meio da linha (ex.: "Rua Romero Zander, rua bairro Barreto 78 Bonsucesso-Rio de Janeir...").
  // Quando a propria janela de texto apos o nome da rua traz "<num> <BairroOficial> - Rio de Janeiro / RJ", preserva numero e bairro oficial.
  const rawJoined = safeLines.join(" ");
  const extractOfficialTrailing = (streetVal) => {
    if (!streetVal) return null;
    const stNorm = normalizeLooseText(streetVal).replace(STREET_TYPE_PREFIX_RE, "").trim();
    const stTokens = stNorm.split(" ").filter((w) => w.length >= 3);
    if (!stTokens.length) return null;
    const anchor = stTokens[stTokens.length - 1];
    // Localiza a ultima ocorrencia da palavra-ancora no texto bruto ignorando acentos
    let anchorIdx = -1;
    for (const wm of rawJoined.matchAll(/[A-Za-zÀ-ÿ0-9]+/g)) {
      if (normalizeLooseText(wm[0]) === anchor) anchorIdx = wm.index;
    }
    if (anchorIdx < 0) return null;
    const tail = rawJoined.slice(anchorIdx, anchorIdx + 160);
    // Para antes do proximo cabecalho de perna ("5 min (1,9 km)") se houver
    const legCut = tail.search(/\b\d{1,3}\s*min(?:uto[s]?)?\s*\(/i);
    const scoped = legCut > 0 ? tail.slice(0, legCut) : tail;
    const mTrail = /(?:^|[\s,])(\d{1,5})\s*(?:[-,]\s*)?([A-Za-zÀ-ÿ][A-Za-zÀ-ÿ .]{2,32}?)\s*-\s*(?:Rio\s+de\s+Janeir\w*|Duque\s+de\s+Caxias|Niter[oó]i|Nova\s+Igua[cç]u|S[aã]o\s+Gon[cç]alo|RJ\b)/i.exec(scoped);
    if (!mTrail) return null;
    const beforeNum = scoped.slice(0, mTrail.index);
    const isComplementNum = /(?:loja|lj\.?|apto?\.?|bloco|bl\.?|sala|sl\.?|casa|lote|lt\.?|quadra|qd\.?)\s*$/i.test(beforeNum);
    const num = isComplementNum ? "" : mTrail[1].trim();
    const bairroRaw = mTrail[2].replace(/\s+/g, " ").trim().replace(/[.,-]+$/, "").trim();
    if (!bairroRaw || /\d/.test(bairroRaw) || bairroRaw.split(" ").length > 4) return null;
    if (/^(?:rio\s*de\s*janeiro|ri\s*janeiro|rio|rj)$/i.test(normalizeLooseText(bairroRaw))) return null;
    return { number: num && allowedDigits.has(num) ? num : "", bairro: bairroRaw };
  };

  const validateLeg = (leg) => {
    if (!leg || typeof leg !== "object") {
      return { poi: "", street: "", number: "", bairro: "", city: "", assembled: "" };
    }
    const poi = validateTextField(leg.poi);
    const street = validateTextField(leg.street, { isStreet: true });
    let number = street ? validateNumber(leg.number) : "";
    let bairro = validateTextField(leg.bairro);
    const city = validateTextField(leg.city);
    // Evita repetir cidade no campo bairro ("Rio de Janeiro")
    if (bairro && /^(?:rio\s*de\s*janeiro|ri\s*janeiro|rio|rj)$/i.test(normalizeLooseText(bairro))) {
      bairro = "";
    }
    if (street) {
      const trail = extractOfficialTrailing(street);
      if (trail) {
        if (!number && trail.number) number = trail.number;
        if (trail.bairro && normalizeLooseText(bairro) !== normalizeLooseText(trail.bairro)) {
          bairro = trail.bairro;
        }
      }
    }
    const parts = [];
    if (poi) parts.push(poi);
    if (street) parts.push(street);
    if (number) parts.push(number);
    if (bairro) parts.push(bairro);
    if (city) parts.push(city);
    return {
      poi,
      street,
      number,
      bairro,
      city,
      assembled: parts.join(", ")
    };
  };

  return {
    pickup: validateLeg(aiObj?.pickup),
    dropoff: validateLeg(aiObj?.dropoff)
  };
}

function extractJsonObject(text) {
  const s = String(text || "").trim();
  if (!s) return null;
  const fenced = s.match(/```(?:json)?\s*([\s\S]*?)```/i);
  const candidate = fenced ? fenced[1].trim() : s;
  const start = candidate.indexOf("{");
  const end = candidate.lastIndexOf("}");
  if (start < 0 || end <= start) return null;
  try {
    return JSON.parse(candidate.slice(start, end + 1));
  } catch {
    return null;
  }
}

// SigV4 POST para Bedrock Runtime caso @aws-sdk/client-bedrock-runtime nao esteja disponivel localmente
const hmac = (key, data) => crypto.createHmac("sha256", key).update(data).digest();
const sha256Hex = (data) => crypto.createHash("sha256").update(data).digest("hex");

async function invokeBedrockConverseSigV4({ region, modelId, payload, timeoutMs }) {
  const creds = process.env;
  if (!creds.AWS_ACCESS_KEY_ID || !creds.AWS_SECRET_ACCESS_KEY) {
    throw new Error("AWS credentials missing");
  }
  const host = `bedrock-runtime.${region}.amazonaws.com`;
  const encodedOnce = encodeURIComponent(modelId);
  const encodedTwice = encodeURIComponent(encodedOnce);
  const reqPath = `/model/${encodedOnce}/converse`;
  const canonicalPath = `/model/${encodedTwice}/converse`;
  const bodyStr = JSON.stringify(payload);
  const bodyHash = sha256Hex(bodyStr);
  const now = new Date();
  const amzDate = now.toISOString().replace(/[-:]/g, "").replace(/\.\d{3}/, "");
  const day = amzDate.slice(0, 8);
  const scope = `${day}/${region}/bedrock/aws4_request`;

  const headers = {
    "content-type": "application/json",
    host,
    "x-amz-content-sha256": bodyHash,
    "x-amz-date": amzDate
  };
  if (creds.AWS_SESSION_TOKEN) headers["x-amz-security-token"] = creds.AWS_SESSION_TOKEN;

  const signedKeys = Object.keys(headers).sort();
  const signedHeaders = signedKeys.join(";");
  const canonicalHeaders = signedKeys.map((k) => `${k}:${headers[k]}\n`).join("");
  const canonicalReq = ["POST", canonicalPath, "", canonicalHeaders, signedHeaders, bodyHash].join("\n");
  const stringToSign = ["AWS4-HMAC-SHA256", amzDate, scope, sha256Hex(canonicalReq)].join("\n");

  let k = hmac("AWS4" + creds.AWS_SECRET_ACCESS_KEY, day);
  k = hmac(k, region);
  k = hmac(k, "bedrock");
  k = hmac(k, "aws4_request");
  const sig = crypto.createHmac("sha256", k).update(stringToSign).digest("hex");

  const fetchHeaders = {
    "Content-Type": "application/json",
    "X-Amz-Date": amzDate,
    "X-Amz-Content-Sha256": bodyHash,
    Authorization: `AWS4-HMAC-SHA256 Credential=${creds.AWS_ACCESS_KEY_ID}/${scope}, SignedHeaders=${signedHeaders}, Signature=${sig}`
  };
  if (creds.AWS_SESSION_TOKEN) fetchHeaders["X-Amz-Security-Token"] = creds.AWS_SESSION_TOKEN;

  const resp = await fetch(`https://${host}${reqPath}`, {
    method: "POST",
    signal: AbortSignal.timeout(timeoutMs),
    headers: fetchHeaders,
    body: bodyStr
  });
  const text = await resp.text();
  if (!resp.ok) {
    throw new Error(`Bedrock HTTP ${resp.status}: ${text.slice(0, 240)}`);
  }
  return JSON.parse(text);
}

async function callBedrockNovaMicro({ lines, appSource, hintCity, timeoutMs = DEFAULT_AI_PARSE_TIMEOUT_MS }) {
  const region = process.env.BEDROCK_REGION || DEFAULT_BEDROCK_REGION;
  const modelId = process.env.BEDROCK_MODEL_ID || DEFAULT_MODEL_ID;
  const userMsg = JSON.stringify({
    app: appSource || "99",
    cidade_padrao: hintCity || "Rio de Janeiro",
    linhas_ocr: lines
  });

  if (!bedrockSdkTried) {
    bedrockSdkTried = true;
    try {
      const sdk = await import("@aws-sdk/client-bedrock-runtime");
      bedrockClient = new sdk.BedrockRuntimeClient({ region });
      BedrockConverseCommand = sdk.ConverseCommand;
    } catch {
      bedrockClient = null;
    }
  }

  const startedAt = Date.now();
  let data;
  if (bedrockClient && BedrockConverseCommand) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      data = await bedrockClient.send(
        new BedrockConverseCommand({
          modelId,
          system: [{ text: SYSTEM_PROMPT }],
          messages: [{ role: "user", content: [{ text: userMsg }] }],
          inferenceConfig: { maxTokens: 220, temperature: 0 }
        }),
        { abortSignal: controller.signal }
      );
    } finally {
      clearTimeout(timer);
    }
  } else {
    data = await invokeBedrockConverseSigV4({
      region,
      modelId,
      timeoutMs,
      payload: {
        system: [{ text: SYSTEM_PROMPT }],
        messages: [{ role: "user", content: [{ text: userMsg }] }],
        inferenceConfig: { maxTokens: 220, temperature: 0 }
      }
    });
  }

  const latencyMs = Date.now() - startedAt;
  const contentBlocks = data?.output?.message?.content || [];
  const rawReply = contentBlocks.map((b) => b?.text || "").join("\n").trim();
  const usage = data?.usage || {};
  return {
    modelId,
    region,
    latencyMs,
    inputTokens: Number(usage.inputTokens) || 0,
    outputTokens: Number(usage.outputTokens) || 0,
    rawReply,
    parsed: extractJsonObject(rawReply)
  };
}

async function callGeminiFlashLite({ lines, appSource, hintCity, timeoutMs = DEFAULT_AI_PARSE_TIMEOUT_MS }) {
  const apiKey = String(process.env.GEMINI_API_KEY || "").trim();
  if (!apiKey) throw new Error("GEMINI_API_KEY missing");
  const modelId = process.env.GEMINI_MODEL_ID || DEFAULT_GEMINI_MODEL;
  const userMsg = JSON.stringify({
    app: appSource || "99",
    cidade_padrao: hintCity || "Rio de Janeiro",
    linhas_ocr: lines
  });
  const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(modelId)}:generateContent?key=${encodeURIComponent(apiKey)}`;
  const startedAt = Date.now();
  const resp = await fetch(url, {
    method: "POST",
    signal: AbortSignal.timeout(timeoutMs),
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      systemInstruction: { parts: [{ text: SYSTEM_PROMPT }] },
      contents: [{ role: "user", parts: [{ text: userMsg }] }],
      generationConfig: {
        temperature: 0,
        maxOutputTokens: 240,
        responseMimeType: "application/json",
        thinkingConfig: { thinkingLevel: "MINIMAL" }
      }
    })
  });
  const text = await resp.text();
  if (!resp.ok) {
    throw new Error(`Gemini HTTP ${resp.status}: ${text.slice(0, 220)}`);
  }
  const data = JSON.parse(text);
  const latencyMs = Date.now() - startedAt;
  const parts = data?.candidates?.[0]?.content?.parts || [];
  const rawReply = parts.map((p) => p?.text || "").join("\n").trim();
  const usage = data?.usageMetadata || {};
  return {
    modelId,
    region: "google-ai",
    latencyMs,
    inputTokens: Number(usage.promptTokenCount) || 0,
    outputTokens: Number(usage.candidatesTokenCount) || 0,
    rawReply,
    parsed: extractJsonObject(rawReply)
  };
}

async function callBestAiProvider(opts) {
  const hasGemini = !!String(process.env.GEMINI_API_KEY || "").trim();
  if (hasGemini) {
    try {
      return await callGeminiFlashLite(opts);
    } catch (e) {
      // BEDROCK_FALLBACK mantido desligado por padrao: apesar de a role IAM `filtro-api-lambda`
      // possuir `bedrock:InvokeModel` (policy `bedrock-nova-micro`), na conta AWS em sa-east-1 o
      // `google.gemma-3-4b-it` retorna `ThrottlingException: Too many tokens` e em us-east-1 o
      // `us.amazon.nova-micro-v1:0` retorna `ValidationException: Operation not allowed`; alem disso,
      // tentar fallback apos falha/timeout do Gemini estouraria o budget de 2500 ms do app Android.
      if (process.env.BEDROCK_FALLBACK !== "1") throw e;
      console.warn("[AI-RESCUE] Gemini falhou, tentando Bedrock reserva:", e?.message || e);
    }
  }
  return await callBedrockNovaMicro(opts);
}

export function buildAiCacheKey(appSource, lines) {
  const norm = `v2|${String(appSource || "").toUpperCase()}|${(lines || []).map((l) => String(l || "").trim()).join("\n")}`;
  return crypto.createHash("sha256").update(norm).digest("hex").slice(0, 32);
}

/**
 * Organiza linhas brutas de OCR usando Amazon Nova Micro + validacao anti-alucinacao + cache em memoria/DynamoDB.
 */
export async function parseOfferLinesWithAi({
  lines,
  appSource = "99",
  hintCity = "Rio de Janeiro",
  store = null,
  timeoutMs = DEFAULT_AI_PARSE_TIMEOUT_MS,
  skipCache = false,
  invoker = null
}) {
  const cleanLines = (Array.isArray(lines) ? lines : [])
    .map((l) => String(l || "").replace(/\s+/g, " ").trim().slice(0, 140))
    .filter(Boolean)
    .slice(0, 22);

  if (cleanLines.length === 0) {
    return { ok: false, error: "EMPTY_LINES" };
  }

  const cacheKey = buildAiCacheKey(appSource, cleanLines);
  if (!skipCache && memCache.has(cacheKey)) {
    return { ...memCache.get(cacheKey), cached: "mem", latencyMs: 0 };
  }
  if (!skipCache && store?.getAiParseCache) {
    const dbHit = await store.getAiParseCache(cacheKey).catch(() => null);
    if (dbHit?.result) {
      const res = {
        ok: true,
        cached: "db",
        model: dbHit.model || DEFAULT_MODEL_ID,
        latencyMs: 0,
        inputTokens: 0,
        outputTokens: 0,
        ...dbHit.result
      };
      if (memCache.size >= MEM_CACHE_MAX) memCache.delete(memCache.keys().next().value);
      memCache.set(cacheKey, res);
      return res;
    }
  }

  const callFn = invoker || callBestAiProvider;
  const out = await callFn({ lines: cleanLines, appSource, hintCity, timeoutMs });
  if (!out?.parsed) {
    return { ok: false, error: "BAD_AI_JSON", latencyMs: out?.latencyMs || 0 };
  }
  const validated = validateAiOffer(out.parsed, cleanLines);
  const result = {
    ok: true,
    cached: false,
    model: out.modelId || DEFAULT_MODEL_ID,
    latencyMs: out.latencyMs || 0,
    inputTokens: out.inputTokens || 0,
    outputTokens: out.outputTokens || 0,
    pickup: validated.pickup,
    dropoff: validated.dropoff
  };
  if (memCache.size >= MEM_CACHE_MAX) memCache.delete(memCache.keys().next().value);
  memCache.set(cacheKey, result);
  if (!skipCache && store?.putAiParseCache) {
    await store.putAiParseCache(cacheKey, { pickup: validated.pickup, dropoff: validated.dropoff }, result.model, 30).catch(() => {});
  }
  return result;
}
