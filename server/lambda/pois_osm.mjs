// Micro-base aberta de POIs do OpenStreetMap (estacoes BRT/Trem/Metro, passarelas, UPAs, hospitais,
// shoppings, mercados, universidades e pracas) em pois_osm.json.gz. Custo zero, nao gasta cota AWS.
import fs from "node:fs";
import path from "node:path";
import zlib from "node:zlib";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const STOP = new Set([
  "de", "da", "do", "dos", "das", "em", "na", "no", "e", "a", "o",
  "estacao", "parada", "terminal", "brt", "trem", "metro", "onibus",
  "ponto", "final", "entrada", "saida", "acesso", "rua", "avenida", "av",
  "estrada", "travessa", "praca", "rio", "janeiro", "rj", "brasil", "sn", "s",
  "shopping", "hospital", "clinica", "mercado", "supermercado", "escola", "colegio", "igreja", "posto", "loja"
]);

const GENERIC_ONLY_TOKS = new Set([
  "municipal", "estadual", "federal", "familia", "geral", "central", "regional",
  "centro", "unidade", "educacional", "publico", "comunitario"
]);

const DIGIT_WORDS = {
  um: "1", uma: "1", dois: "2", duas: "2", tres: "3", quatro: "4",
  cinco: "5", seis: "6", sete: "7", oito: "8", nove: "9", dez: "10"
};

export function normPoi(s) {
  return String(s || "")
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
}

function tokensOf(s) {
  return normPoi(s)
    .split(" ")
    .map((w) => DIGIT_WORDS[w] || w.replace(/^0+(?=\d)/, ""))
    .filter((w) => (w.length >= 2 || /^\d+$/.test(w)) && !STOP.has(w));
}

function editDistAtMost1(a, b) {
  if (a === b) return true;
  const la = a.length, lb = b.length;
  if (Math.abs(la - lb) > 1) return false;
  let i = 0, j = 0, diffs = 0;
  while (i < la && j < lb) {
    if (a[i] === b[j]) { i++; j++; continue; }
    if (++diffs > 1) return false;
    if (la > lb) i++;
    else if (lb > la) j++;
    else { i++; j++; }
  }
  return diffs + (la - i) + (lb - j) <= 1;
}

function distKm(lat1, lng1, lat2, lng2) {
  const dLat = (lat2 - lat1) * 111.32;
  const dLng = (lng2 - lng1) * 111.32 * Math.cos(((lat1 + lat2) * Math.PI) / 360);
  return Math.hypot(dLat, dLng);
}

let cachedIndex = null;
let loadedPath = null;

export function clearOsmPoiCache() {
  cachedIndex = null;
  loadedPath = null;
}

function loadIndex() {
  const p = process.env.OSM_POIS_FILE || path.join(HERE, "pois_osm.json.gz");
  if (cachedIndex && loadedPath === p) return cachedIndex;
  if (!fs.existsSync(p)) {
    cachedIndex = { rows: [], byToken: new Map() };
    loadedPath = p;
    return cachedIndex;
  }
  const raw = JSON.parse(zlib.gunzipSync(fs.readFileSync(p)).toString("utf8"));
  const rows = [];
  const byToken = new Map();
  for (const r of raw) {
    // [name, alt, suburb, street, lat, lng, cat]
    const [name, alt, suburb, street, lat, lng, cat] = r;
    const normName = normPoi(name);
    const normAlt = normPoi(alt);
    const toks = new Set([...tokensOf(name), ...tokensOf(alt)]);
    const item = {
      name, alt, suburb: suburb || null, street: street || null,
      lat, lng, cat, normName, normAlt, toks,
      compact: normName.replace(/ /g, "")
    };
    const idx = rows.length;
    rows.push(item);
    for (const t of toks) {
      let arr = byToken.get(t);
      if (!arr) { arr = []; byToken.set(t, arr); }
      arr.push(idx);
    }
  }
  cachedIndex = { rows, byToken };
  loadedPath = p;
  return cachedIndex;
}

/**
 * Procura POI na micro-base do OpenStreetMap.
 * Devolve `{ hits, strong }` no mesmo formato do `/v1/geocode`.
 * `strong = true` so quando ha match nitido de nome (e tipo de transporte coerente quando pedido).
 */
export function lookupOsmPoi(query, near = null) {
  const idx = loadIndex();
  if (!idx.rows.length) return { hits: [], strong: false };

  // Pega o segmento principal do POI (antes da primeira virgula, ou inteiro se nao houver)
  const parts = String(query || "").split(",").map((x) => x.trim()).filter(Boolean);
  const head = parts[0] || query;
  const restText = parts.slice(1).join(" ");
  const normHead = normPoi(head);
  const wantTransit = /\b(?:brt|metro|trem|supervia|estacao|terminal|parada)\b/.test(normHead);
  const wantPassarela = /\bpassarela\b/.test(normHead);
  const wantTrem = /\b(?:trem|supervia)\b/.test(normHead);
  const wantBrt = /\bbrt\b/.test(normHead);
  const qToks = tokensOf(head);
  if (!qToks.length) return { hits: [], strong: false, nameStrong: false, wantPassarela };
  const qNums = new Set(qToks.filter((t) => /^\d+$/.test(t)));

  // Coleta candidatos pelo indice invertido (para estacoes/passarelas, tolera 1 erro de OCR em token >= 5 letras, ex.: "Pernha" -> "Penha")
  const candCounts = new Map();
  for (const t of qToks) {
    let list = idx.byToken.get(t);
    if (!list && (wantTransit || wantPassarela) && t.length >= 5 && !/^\d+$/.test(t)) {
      const fuzzySet = new Set();
      for (const [k, arr] of idx.byToken.entries()) {
        if (k.length >= 4 && !/^\d+$/.test(k) && editDistAtMost1(t, k)) {
          for (const id of arr) fuzzySet.add(id);
        }
      }
      if (fuzzySet.size) list = [...fuzzySet];
    }
    if (!list) continue;
    for (const i of list) candCounts.set(i, (candCounts.get(i) || 0) + 1);
  }
  if (!candCounts.size) return { hits: [], strong: false };

  const restNorm = normPoi(restText);
  const compactHead = normHead.replace(/ /g, "");
  const scored = [];

  for (const [i, matchCount] of candCounts.entries()) {
    const it = idx.rows[i];
    if (wantTransit && it.cat !== "transit" && !/\b(?:brt|estacao|terminal|metro|trem|supervia)\b/.test(it.normName)) continue;
    if (wantPassarela && !it.normName.includes("passarela")) continue;

    // Se a busca pede numero especifico (ex.: "Penha 1", "Passarela 9"), nunca casa outro numero ("Penha 2", "Passarela 8")
    const itNums = [...it.toks].filter((t) => /^\d+$/.test(t));
    if (qNums.size > 0 && itNums.length > 0 && !itNums.some((n) => qNums.has(n))) continue;
    if (wantPassarela && qNums.size > 0 && !itNums.some((n) => qNums.has(n))) continue;

    // Precisa casar TODOS os tokens quando so ha 1-2 tokens, ou >= 65% quando ha 3+
    const ratio = matchCount / qToks.length;
    const itHasSpecificTok = [...it.toks].some((t) => !GENERIC_ONLY_TOKS.has(t));
    const exactCompact = compactHead.length >= 5 && it.toks.size > 0 && itHasSpecificTok && (
      it.compact.includes(compactHead) ||
      (it.compact.length >= 12 && compactHead.includes(it.compact))
    );
    if (!exactCompact && (qToks.length <= 2 ? matchCount < qToks.length : ratio < 0.65)) continue;

    // Bonus se nome bate quase 1:1, se bairro/rua da query aparece no registro OSM, e se esta perto de `near`
    let score = ratio * 10 + (exactCompact ? 5 : 0);
    if (it.normName === normHead || it.normAlt === normHead) score += 8;
    if (wantTransit && it.cat === "transit") score += 4;
    if (qNums.size > 0 && itNums.some((n) => qNums.has(n))) score += 5;
    // Se pediu Estacao de Trem (sem numero) e o candidato OSM e estacao numerada (ex.: BRT "Penha 1"/"Penha 2"), penaliza
    if (wantTrem && !wantBrt && qNums.size === 0 && itNums.length > 0) score -= 8;
    if (it.suburb && restNorm.includes(normPoi(it.suburb))) score += 4;
    if (it.street && restNorm.includes(normPoi(it.street))) score += 4;
    // Penaliza titulos muito maiores que a busca (evita "Olaria" casar em "Clinica X de Olaria")
    const extraToks = Math.max(0, it.toks.size - matchCount);
    score -= extraToks * 1.2;

    if (Array.isArray(near) && near.length === 2) {
      const d = distKm(near[0], near[1], it.lat, it.lng);
      if (d > 60) continue; // fora da regiao metropolitana
      score += Math.max(0, 4 - d * 0.15);
    }
    scored.push({ it, score, matchCount, extraToks });
  }

  if (!scored.length) return { hits: [], strong: false };
  scored.sort((a, b) => b.score - a.score);
  const top = scored.slice(0, 3);
  const best = top[0];
  // Se a busca trouxe bairro/rua extras (que nao sao o proprio nome do POI), mas o registro OSM nao tem suburb
  // (ex.: "Passarela 9, Bonsucesso" ou "BRT Ibiapina, Rua Ibiapina, Olaria"), nao trava em `strong=true`:
  // deixa a AWS complementar o bairro/rua e junta o hit do OSM como apoio.
  const qTokSet = new Set(qToks);
  const restToks = tokensOf(restText);
  const restExtraToks = restToks.filter((t) => !qTokSet.has(t));
  const restCoveredByOsm = !restExtraToks.length || restExtraToks.some((t) =>
    best.it.toks.has(t) ||
    (best.it.suburb && normPoi(best.it.suburb).includes(t)) ||
    (best.it.street && normPoi(best.it.street).includes(t))
  );
  // Estacao de transporte com nome especifico multi-token (ex.: "Olaria (Cacique de Ramos)",
  // "Piscinao de Ramos") que domina o ranking e ja confirma o bairro/apelido na query,
  // mesmo quando o registro do OSM nao guarda o nome da rua do card da 99.
  const uniqueTransitStation = wantTransit && best.it.cat === "transit" &&
    best.matchCount >= 2 &&
    (top.length === 1 || best.score - top[1].score >= 3 ||
      distKm(best.it.lat, best.it.lng, top[1].it.lat, top[1].it.lng) <= 0.35) &&
    (!restToks.length || restToks.some((t) => best.it.toks.has(t)) || best.matchCount >= 3);
  // Match forte: cobriu os tokens essenciais, nao tem excesso de ruido e cobre bairro/rua quando pedidos
  const nameStrong = best.score >= 10.5 && (best.matchCount >= qToks.length || best.score >= 14);
  const strong = nameStrong && (restCoveredByOsm || Boolean(best.it.suburb) || uniqueTransitStation);
  const hits = top.map(({ it }) => ({
    lat: it.lat,
    lng: it.lng,
    type: "PointOfInterest",
    title: it.name,
    street: it.street,
    number: null,
    district: it.suburb,
    subDistrict: null,
    locality: "Rio de Janeiro",
    region: "RJ",
    score: 0.95,
    bbox: null,
    src: "osm-poi"
  }));
  return { hits, strong, nameStrong, wantPassarela };
}
