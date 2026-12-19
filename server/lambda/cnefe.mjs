// Busca local de enderecos no indice CNEFE 2022 do IBGE (somente coordenadas de alta precisao NV_GEO_COORD 1 e 2).
// Comeca por Rio de Janeiro e Duque de Caxias. Os blocos compactados (.json.gz) ficam no S3 (cnefe/v1/...)
// ou em pasta local via env.CNEFE_DIR (para testes). Sem dependencias externas.
import fs from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";
import zlib from "node:zlib";
import { promisify } from "node:util";
import { BUCKET, presign } from "./s3.mjs";

const gunzip = promisify(zlib.gunzip);
const BUNDLED_MUNICIPIOS_GZ = path.join(path.dirname(fileURLToPath(import.meta.url)), "municipios.json.gz");

const NUM_SHARDS = 64;
const MAX_SHARD_CACHE = 48; // ~5-10 MB em RAM da Lambda quente
const shardCache = new Map(); // key "slug/bucket" -> { at, data }

const CITIES = {
  "rio-de-janeiro": { slug: "rio-de-janeiro", display: "Rio de Janeiro" },
  "duque-de-caxias": { slug: "duque-de-caxias", display: "Duque de Caxias" }
};

const OTHER_CITIES = [
  "nova iguacu", "belford roxo", "sao joao de meriti", "nilopolis", "mesquita",
  "queimados", "japeri", "seropedica", "itaguai", "mage", "guapimirim",
  "niteroi", "sao goncalo", "itaborai", "marica", "petropolis",
  "sao paulo", "guarulhos", "campinas", "belo horizonte", "curitiba",
  "porto alegre", "salvador", "fortaleza", "recife", "brasilia", "goiania"
];

const STREET_TYPE_CANON = {
  rua: "rua", r: "rua",
  avenida: "avenida", av: "avenida", avda: "avenida",
  estrada: "estrada", estr: "estrada", est: "estrada",
  travessa: "travessa", tv: "travessa", trav: "travessa",
  praca: "praca", pca: "praca", pc: "praca",
  largo: "largo", lgo: "largo",
  alameda: "alameda", al: "alameda",
  rodovia: "rodovia", rod: "rodovia",
  beco: "beco", viela: "viela", via: "via",
  ladeira: "ladeira", ld: "ladeira",
  servidao: "servidao", caminho: "caminho"
};

const TITLE_EXPANSIONS = {
  dr: "doutor", dra: "doutora", drq: "doutora",
  eng: "engenheiro", enq: "engenheiro", engo: "engenheiro",
  prof: "professor", profa: "professora",
  cel: "coronel", gen: "general", mal: "marechal",
  alm: "almirante", brig: "brigadeiro", brg: "brigadeiro",
  cmte: "comandante", comte: "comandante", comdte: "comandante", cmdte: "comandante",
  pref: "prefeito", mons: "monsenhor", pres: "presidente",
  sen: "senador", dep: "deputado", des: "desembargador",
  cap: "capitao", ten: "tenente",
  sgt: "sargento", srg: "sargento", srq: "sargento", sr9: "sargento", sarg: "sargento",
  sd: "soldado", maj: "major", pe: "padre",
  sta: "santa", sto: "santo", sra: "senhora", nsa: "nossa", n: "nossa",
  visc: "visconde", cons: "conselheiro", min: "ministro", gov: "governador",
  jr: "junior", dom: "dom", frei: "frei", irma: "irma"
};

const PHONETIC = {
  souza: "sousa", luiz: "luis", braz: "bras", teresa: "tereza",
  walter: "valter", waldir: "valdir", ypiranga: "ipiranga", rodriguez: "rodrigues"
};

const CONNECTORS = new Set(["da", "de", "do", "das", "dos", "e", "d"]);

export function normalizeLoose(s) {
  return String(s || "")
    .replace(/(?<=[A-Za-zÀ-ÿ])0(?=[A-Za-zÀ-ÿ]|$)/g, "o")
    .replace(/[āĀ][ãÃ]|[ãÃ][āĀ]/g, "ã")
    .replace(/[ōŌ][õÕ]|[õÕ][ōŌ]/g, "õ")
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9/ ]/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

export function streetKeyOf(name) {
  const tokens = normalizeLoose(String(name || "").replace(/\./g, ". ")).split(" ").filter(Boolean);
  if (!tokens.length) return null;
  let type = null;
  let start = 0;
  if (Object.prototype.hasOwnProperty.call(STREET_TYPE_CANON, tokens[0]) && tokens.length >= 2) {
    type = STREET_TYPE_CANON[tokens[0]];
    start = 1;
  }
  const coreTokens = [];
  for (let i = start; i < tokens.length; i++) {
    let tok = TITLE_EXPANSIONS[tokens[i]] || tokens[i];
    tok = PHONETIC[tok] || tok;
    if (!CONNECTORS.has(tok)) coreTokens.push(tok);
  }
  const core = coreTokens.join(" ").trim();
  if (core.length < 3) return null;
  return { type, core };
}

export function fnv1aBucket(core, shards = NUM_SHARDS) {
  let h = 2166136261 >>> 0;
  const bytes = Buffer.from(core, "utf8");
  for (let i = 0; i < bytes.length; i++) {
    h ^= bytes[i];
    h = Math.imul(h, 16777619) >>> 0;
  }
  return (h & (shards - 1)).toString(16).padStart(2, "0");
}

function normBairro(s) {
  return normalizeLoose(String(s || "").replace(/\./g, ". "))
    .split(" ")
    .filter(Boolean)
    .map((tok) => (tok === "25" ? "vinte e cinco" : TITLE_EXPANSIONS[tok] || tok))
    .join(" ");
}

function editDistAtMost1(a, b) {
  if (a === b) return true;
  const la = a.length;
  const lb = b.length;
  if (Math.abs(la - lb) > 1) return false;
  let i = 0;
  let j = 0;
  let diffs = 0;
  while (i < la && j < lb) {
    if (a[i] === b[j]) { i++; j++; continue; }
    if (++diffs > 1) return false;
    if (la > lb) i++;
    else if (lb > la) j++;
    else { i++; j++; }
  }
  return true;
}

function bairroCompatible(a, b) {
  const na = normBairro(a);
  const nb = normBairro(b);
  if (!na || !nb) return null;
  if (na === nb || ` ${nb} `.includes(` ${na} `) || ` ${na} `.includes(` ${nb} `)) return true;
  const wa = na.split(" ");
  const wb = nb.split(" ");
  // 1 erro de OCR em palavra >= 6 letras ou insercao/omissao 5<->6 ("Pernha Circular" <-> "Penha Circular", "Bornsucesso" <-> "Bonsucesso")
  if (wa.length === wb.length) {
    let diffs = 0;
    let ok = true;
    for (let i = 0; i < wa.length; i++) {
      if (wa[i] === wb[i]) continue;
      diffs++;
      const minL = Math.min(wa[i].length, wb[i].length);
      const maxL = Math.max(wa[i].length, wb[i].length);
      const lenOk = minL >= 6 || (minL === 5 && maxL === 6);
      if (diffs > 1 || !lenOk || /\d/.test(wa[i]) || /\d/.test(wb[i]) || !editDistAtMost1(wa[i], wb[i])) {
        ok = false;
        break;
      }
    }
    if (ok && diffs === 1) return true;
  }
  // Bairro truncado no fim pelo card estreito ("Bonsuc" -> "Bonsucesso", "Imperial de Sao Cristo" -> "Sao Cristovao")
  if (wa.length >= wb.length && wb.length > 0) {
    const tail = wa.slice(wa.length - wb.length);
    let prefixOk = true;
    for (let i = 0; i < wb.length - 1; i++) {
      if (tail[i] !== wb[i]) { prefixOk = false; break; }
    }
    const lastC = tail[tail.length - 1];
    const lastG = wb[wb.length - 1];
    if (prefixOk && lastC.length >= 5 && lastG.length > lastC.length && lastG.startsWith(lastC)) return true;
  }
  return false;
}

function haversineKm(lat1, lng1, lat2, lng2) {
  const r = 6371;
  const dLat = ((lat2 - lat1) * Math.PI) / 180;
  const dLng = ((lng2 - lng1) * Math.PI) / 180;
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos((lat1 * Math.PI) / 180) * Math.cos((lat2 * Math.PI) / 180) * Math.sin(dLng / 2) ** 2;
  return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
}

/** Quebra uma consulta canonica ("Rua X, 123, Bairro, Cidade, RJ") para busca no CNEFE. */
export function parseQueryForCnefe(q) {
  const segs = String(q || "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  if (!segs.length) return null;

  let explicitCity = null;
  let otherCity = false;
  let stateCode = null;
  while (segs.length > 1) {
    const last = normalizeLoose(segs[segs.length - 1]);
    if (last === "brasil" || last === "brazil") { segs.pop(); continue; }
    if (last === "rj") { stateCode = "rj"; segs.pop(); continue; }
    if (/^[a-z]{2}$/.test(last)) { stateCode = last; segs.pop(); continue; }
    if (last === "rio de janeiro") { explicitCity = "rio-de-janeiro"; segs.pop(); continue; }
    if (last === "duque de caxias") { explicitCity = "duque-de-caxias"; segs.pop(); continue; }
    if (OTHER_CITIES.includes(last)) { otherCity = true; segs.pop(); continue; }
    break;
  }
  if ((stateCode && stateCode !== "rj") || otherCity) return null;
  if (!segs.length) return null;

  let streetPart = segs[0];
  let num = null;
  let restStart = 1;

  // Numero colado no fim da rua ("Rua X 123")
  const inline = streetPart.match(/^(.*?\D)[\s]+(\d{1,5})[a-zA-Z]?$/);
  if (inline && inline[1].trim().split(/\s+/).length >= 2) {
    streetPart = inline[1].trim();
    num = parseInt(inline[2], 10);
  }
  if (num === null && segs.length > 1) {
    const m = normalizeLoose(segs[1]).match(/^(?:n[o°ºp9]?\s*)?(\d{1,5})\s*[a-z]?$/);
    if (m) {
      num = parseInt(m[1], 10);
      restStart = 2;
    }
  }
  const key = streetKeyOf(streetPart);
  if (!key) return null;

  const bairro = segs.slice(restStart).reverse().find((s) => normalizeLoose(s).length >= 3) || null;
  return { key, num, bairro, explicitCity };
}

function chooseCities(explicitCity, near) {
  if (explicitCity && CITIES[explicitCity]) return [CITIES[explicitCity]];
  if (Array.isArray(near) && near.length === 2 && near.every(Number.isFinite)) {
    const [lat, lng] = near;
    // Fora do RJ nem tenta
    if (lat < -23.3 || lat > -22.4 || lng < -44.0 || lng > -43.0) return [];
    // Divisa Rio x Duque de Caxias fica perto de lat -22.805 (Rio Meriti / Pavuna)
    if (lat >= -22.79) return [CITIES["duque-de-caxias"], CITIES["rio-de-janeiro"]];
    if (lat <= -22.825) return [CITIES["rio-de-janeiro"], CITIES["duque-de-caxias"]];
    return [CITIES["duque-de-caxias"], CITIES["rio-de-janeiro"]];
  }
  return [CITIES["rio-de-janeiro"], CITIES["duque-de-caxias"]];
}

async function loadShard(citySlug, bucket) {
  const key = `${citySlug}/${bucket}`;
  if (shardCache.has(key)) {
    const hit = shardCache.get(key);
    shardCache.delete(key);
    shardCache.set(key, hit);
    return hit;
  }

  let raw = null;
  const localDir = process.env.CNEFE_DIR;
  if (localDir) {
    const file = path.join(localDir, citySlug, `${bucket}.json.gz`);
    raw = await fs.readFile(file).catch(() => null);
  } else if (BUCKET()) {
    const prefix = (process.env.CNEFE_S3_PREFIX || "cnefe/v1").replace(/^\/+|\/+$/g, "");
    const url = presign("GET", `${prefix}/${citySlug}/${bucket}.json.gz`, 120);
    if (url) {
      const resp = await fetch(url, { signal: AbortSignal.timeout(900) }).catch(() => null);
      if (resp && resp.ok) raw = Buffer.from(await resp.arrayBuffer());
    }
  }
  if (!raw) return null;

  const parsed = JSON.parse((await gunzip(raw)).toString("utf8"));
  shardCache.set(key, parsed);
  if (shardCache.size > MAX_SHARD_CACHE) {
    const oldest = shardCache.keys().next().value;
    shardCache.delete(oldest);
  }
  return parsed;
}

/** Busca binaria do numero exato ou vizinho mais proximo em `pts` (ordenado por numero). */
function findNumberInEntry(pts, targetNum) {
  if (!Array.isArray(pts) || !pts.length || targetNum == null) return null;
  let lo = 0;
  let hi = pts.length - 1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    const v = pts[mid][0];
    if (v === targetNum) return { pt: pts[mid], gap: 0 };
    if (v < targetNum) lo = mid + 1;
    else hi = mid - 1;
  }
  let best = null;
  for (const idx of [lo - 1, lo]) {
    if (idx >= 0 && idx < pts.length) {
      const gap = Math.abs(pts[idx][0] - targetNum);
      if (!best || gap < best.gap) best = { pt: pts[idx], gap };
    }
  }
  return best && best.gap <= 100 ? best : null;
}

/**
 * Consulta o indice CNEFE 2022 (alta precisao NV_GEO_COORD 1 e 2) para Rio e Duque de Caxias.
 * Retorna `{ hits, strong }`:
 *  - `strong = true`: achou numero exato/vizinho (quando a busca tinha numero) ou rua (sem numero) -> dispensa AWS.
 *  - `strong = false`: achou so a rua para uma busca com numero -> serve como reserva se a AWS nao achar o numero.
 */
async function lookupCnefeV1(q, near = null) {
  const parsed = parseQueryForCnefe(q);
  if (!parsed) return { hits: [], strong: false };

  const cities = chooseCities(parsed.explicitCity, near);
  if (!cities.length) return { hits: [], strong: false };

  const bucket = fnv1aBucket(parsed.key.core);
  const candidates = [];

  for (const city of cities) {
    const shard = await loadShard(city.slug, bucket);
    if (!shard) continue;
    const entries = shard[parsed.key.core];
    if (!Array.isArray(entries) || !entries.length) continue;

    for (const e of entries) {
      const bb = e.b; // [west, south, east, north]
      if (!Array.isArray(bb) || bb.length !== 4) continue;
      const bCompat = parsed.bairro && e.d ? bairroCompatible(parsed.bairro, e.d) : null;
      const sameType = !parsed.key.type || !e.t || parsed.key.type === e.t;
      const numHit = parsed.num != null ? findNumberInEntry(e.p, parsed.num) : null;

      let lat, lng, type, number, bbox, precisionRank;
      if (numHit) {
        [number, lat, lng] = [String(numHit.pt[0]), numHit.pt[1], numHit.pt[2]];
        type = "PointAddress";
        bbox = null;
        precisionRank = numHit.gap === 0 ? 0 : 1 + numHit.gap / 200;
      } else {
        lat = Number(((bb[1] + bb[3]) / 2).toFixed(5));
        lng = Number(((bb[0] + bb[2]) / 2).toFixed(5));
        type = "Street";
        number = null;
        bbox = bb;
        precisionRank = 3;
      }
      const distKm = Array.isArray(near) && near.length === 2 ? haversineKm(near[0], near[1], lat, lng) : 0;

      candidates.push({
        hit: {
          lat,
          lng,
          type,
          street: e.s,
          number,
          district: e.d || null,
          subDistrict: null,
          locality: city.display,
          region: "RJ",
          score: numHit ? (numHit.gap === 0 ? 1.0 : 0.85) : 0.7,
          bbox,
          src: "cnefe"
        },
        rank: [
          bCompat === true ? 0 : bCompat === null ? 1 : 2,
          precisionRank,
          sameType ? 0 : 1,
          distKm
        ],
        hasNumberMatch: !!numHit
      });
    }
  }

  if (!candidates.length) return { hits: [], strong: false };
  candidates.sort((a, b) => {
    for (let i = 0; i < a.rank.length; i++) {
      if (a.rank[i] !== b.rank[i]) return a.rank[i] - b.rank[i];
    }
    return 0;
  });

  const top = candidates.slice(0, 5);
  // So dispensa a AWS quando o melhor resultado tambem bate o BAIRRO do card (ou o card nao tem bairro):
  // "Avenida Central, 65, Olaria" achava a "Rua Central, 65" de Higienopolis e a AWS nem era consultada.
  const bairroOkTop = !parsed.bairro || top[0].rank[0] === 0;
  const strong = bairroOkTop && (parsed.num == null ? top.length > 0 : top[0].hasNumberMatch);
  return { hits: top.map((c) => c.hit), strong };
}

export function clearCnefeCache() {
  shardCache.clear();
  v2Sizes.clear();
  v2Bytes = 0;
  municipiosCache = undefined;
}

// =====================================================================================================
// Indice v2: BRASIL TODO (tools/build_cnefe_brasil.py). Blocos por estado: <UF>/<00..ff>.json.gz
// e municipios.json (codigo -> nome, UF, centro). A cidade vem do texto da busca (o app manda a cidade
// do card ou a da zona/GPS) ou, sem ela, das cidades mais perto da posicao.
// =====================================================================================================
const V2_SHARDS = 256;
// ~14 MB de JSON expande para ~70-100 MB na heap V8 — margem segura na Lambda de 512 MB
const V2_CACHE_MAX_CHARS = 14_000_000;
const v2Sizes = new Map();
let v2Bytes = 0;
let municipiosCache; // undefined = nao carregado; null = sem indice v2

const v2Prefix = () => (process.env.CNEFE_S3_PREFIX_V2 || "cnefe/v2").replace(/^\/+|\/+$/g, "");

async function readIndexFile(rel, timeoutMs = 650) {
  const localDir = process.env.CNEFE_DIR;
  if (localDir) return fs.readFile(path.join(localDir, rel)).catch(() => null);
  if (!BUCKET()) return null;
  const url = presign("GET", `${v2Prefix()}/${rel}`, 120);
  if (!url) return null;
  const resp = await fetch(url, { signal: AbortSignal.timeout(Math.max(250, timeoutMs)) }).catch(() => null);
  return resp && resp.ok ? Buffer.from(await resp.arrayBuffer()) : null;
}

let municipiosMissAt = 0;

async function loadMunicipios() {
  if (municipiosCache) return municipiosCache;
  // Sem o indice novo: usa o antigo, mas tenta de novo a cada 10 min (a base nova pode ter acabado de subir)
  if (municipiosCache === null && Date.now() - municipiosMissAt < 10 * 60_000) return null;
  let raw = null;
  if (!process.env.CNEFE_DIR) {
    // Em producao, le primeiro do municipios.json.gz embutido no pacote da Lambda (~10 ms, zero ida ao S3 no cold start!)
    const gz = await fs.readFile(BUNDLED_MUNICIPIOS_GZ).catch(() => null);
    if (gz) raw = await gunzip(gz).catch(() => null);
  }
  if (!raw) raw = await readIndexFile("municipios.json", 900);
  if (!raw) { municipiosCache = null; municipiosMissAt = Date.now(); return null; }
  const byCode = JSON.parse(raw.toString("utf8"));
  const byName = new Map();
  for (const [code, m] of Object.entries(byCode)) {
    const k = normalizeLoose(m.n);
    if (!byName.has(k)) byName.set(k, []);
    byName.get(k).push(code);
  }
  municipiosCache = { byCode, byName };
  return municipiosCache;
}

/** Pre-carrega o indice local de municipios (embutido no pacote da Lambda, zero ida ao S3). */
export async function warmupCnefe() {
  return await loadMunicipios().catch(() => null);
}

async function loadShardV2(uf, bucket) {
  const key = `v2/${uf}/${bucket}`;
  if (shardCache.has(key)) {
    const hit = shardCache.get(key);
    shardCache.delete(key);
    shardCache.set(key, hit);
    return hit;
  }
  const raw = await readIndexFile(`${uf}/${bucket}.json.gz`);
  if (!raw) return null;
  const text = (await gunzip(raw)).toString("utf8");
  const size = text.length;
  // Abre espaco ANTES de parsear/guardar o novo bloco para evitar pico de RAM / OOM
  while (v2Bytes + size > V2_CACHE_MAX_CHARS && shardCache.size > 0) {
    const oldest = shardCache.keys().next().value;
    shardCache.delete(oldest);
    v2Bytes -= v2Sizes.get(oldest) || 0;
    v2Sizes.delete(oldest);
  }
  const parsed = JSON.parse(text);
  v2Sizes.set(key, size);
  v2Bytes += size;
  shardCache.set(key, parsed);
  return parsed;
}

const UF_SIGLAS = new Set(["ac","al","ap","am","ba","ce","df","es","go","ma","mt","ms","mg","pa","pb","pr","pe","pi","rj","rn","rs","ro","rr","sc","sp","se","to"]);

/** "Rua X, 123, Bairro, Cidade, RJ" -> rua, numero, bairro, cidades possiveis (codigos) e UF. */
export function parseQueryV2(q, munis) {
  const segs = String(q || "").split(",").map((s) => s.trim()).filter(Boolean);
  if (!segs.length) return null;
  let uf = null;
  let cityCodes = null;
  while (segs.length > 1) {
    const last = normalizeLoose(segs[segs.length - 1]);
    if (last === "brasil" || last === "brazil") { segs.pop(); continue; }
    if (UF_SIGLAS.has(last)) { uf = last.toUpperCase(); segs.pop(); continue; }
    if (!cityCodes && munis.byName.has(last)) {
      const codes = munis.byName.get(last).filter((c) => !uf || munis.byCode[c].uf === uf);
      if (codes.length) { cityCodes = codes; segs.pop(); continue; }
    }
    break;
  }
  if (!segs.length) return null;
  let streetPart = segs[0];
  let num = null;
  let restStart = 1;
  const inline = streetPart.match(/^(.*?\D)[\s]+(\d{1,5})[a-zA-Z]?$/);
  if (inline && inline[1].trim().split(/\s+/).length >= 2) {
    streetPart = inline[1].trim();
    num = parseInt(inline[2], 10);
  }
  if (num === null && segs.length > 1) {
    const m = normalizeLoose(segs[1]).match(/^(?:n[o°ºp9]?\s*)?(\d{1,5})\s*[a-z]?$/);
    if (m) { num = parseInt(m[1], 10); restStart = 2; }
  }
  const key = streetKeyOf(streetPart);
  if (!key) return null;
  const bairro = segs.slice(restStart).reverse().find((s) => normalizeLoose(s).length >= 3) || null;
  return { key, num, bairro, uf, cityCodes };
}

/** Cidades onde procurar: as do texto (a mais perto se o nome se repete) ou as mais perto da posicao. */
function chooseMunicipiosV2(parsed, near, munis) {
  const hasNear = Array.isArray(near) && near.length === 2 && near.every(Number.isFinite);
  const dist = (c) => (hasNear ? haversineKm(near[0], near[1], munis.byCode[c].lat, munis.byCode[c].lng) : 0);
  if (parsed.cityCodes) {
    return [...parsed.cityCodes].sort((a, b) => dist(a) - dist(b)).slice(0, 2);
  }
  if (!hasNear) return [];
  return Object.keys(munis.byCode)
    .filter((c) => !parsed.uf || munis.byCode[c].uf === parsed.uf)
    .map((c) => [c, dist(c)])
    .filter(([, d]) => d <= 50)
    .sort((a, b) => a[1] - b[1])
    .slice(0, 12)
    .map(([c]) => c);
}

async function lookupCnefeV2(q, near, munis) {
  const parsed = parseQueryV2(q, munis);
  if (!parsed) return { hits: [], strong: false };
  const codes = chooseMunicipiosV2(parsed, near, munis);
  if (!codes.length) return { hits: [], strong: false };
  const bucket = fnv1aBucket(parsed.key.core, V2_SHARDS);
  const wanted = new Set(codes.map(Number));
  const candidates = [];
  for (const uf of [...new Set(codes.map((c) => munis.byCode[c].uf))]) {
    const shard = await loadShardV2(uf, bucket);
    const entries = shard && shard[parsed.key.core];
    if (!Array.isArray(entries)) continue;
    for (const e of entries) {
      if (!wanted.has(e.c)) continue;
      const bb = e.b;
      if (!Array.isArray(bb) || bb.length !== 4) continue;
      const city = munis.byCode[String(e.c)];
      const bCompat = parsed.bairro && e.d ? bairroCompatible(parsed.bairro, e.d) : null;
      const sameType = !parsed.key.type || !e.t || parsed.key.type === e.t;
      const numHit = parsed.num != null ? findNumberInEntry(e.p, parsed.num) : null;
      let lat, lng, type, number, bbox, precisionRank;
      if (numHit) {
        [number, lat, lng] = [String(numHit.pt[0]), numHit.pt[1], numHit.pt[2]];
        type = "PointAddress"; bbox = null;
        precisionRank = numHit.gap === 0 ? 0 : 1 + numHit.gap / 200;
      } else {
        lat = Number(((bb[1] + bb[3]) / 2).toFixed(5));
        lng = Number(((bb[0] + bb[2]) / 2).toFixed(5));
        type = "Street"; number = null; bbox = bb; precisionRank = 3;
      }
      const distKm = Array.isArray(near) && near.length === 2 ? haversineKm(near[0], near[1], lat, lng) : 0;
      candidates.push({
        hit: { lat, lng, type, street: e.s, number, district: e.d || null, subDistrict: null,
          locality: city ? city.n : null, region: city ? city.uf : null,
          score: numHit ? (numHit.gap === 0 ? 1.0 : 0.85) : 0.7, bbox, src: "cnefe" },
        rank: [bCompat === true ? 0 : bCompat === null ? 1 : 2, precisionRank, sameType ? 0 : 1, distKm],
        hasNumberMatch: !!numHit
      });
    }
  }
  if (!candidates.length) return { hits: [], strong: false };
  candidates.sort((a, b) => {
    for (let i = 0; i < a.rank.length; i++) if (a.rank[i] !== b.rank[i]) return a.rank[i] - b.rank[i];
    return 0;
  });
  const top = candidates.slice(0, 5);
  const bairroOkTop = !parsed.bairro || top[0].rank[0] === 0;
  const strong = bairroOkTop && (parsed.num == null ? top.length > 0 : top[0].hasNumberMatch);
  return { hits: top.map((c) => c.hit), strong };
}

/**
 * Busca na base do IBGE (CNEFE 2022). Usa o indice do Brasil todo (v2) quando ele existe; senao o antigo
 * (so Rio e Duque de Caxias). Retorna { hits, strong }: strong = achou o numero (ou a rua, sem numero) no
 * bairro certo, e a AWS nem precisa ser consultada.
 */
export async function lookupCnefe(q, near = null) {
  if (!process.env.CNEFE_DIR && !BUCKET()) return { hits: [], strong: false };
  const munis = await loadMunicipios().catch(() => null);
  if (munis) return lookupCnefeV2(q, near, munis);
  return lookupCnefeV1(q, near);
}
