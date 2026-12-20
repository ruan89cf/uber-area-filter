// Servidor do Ligeirinho (AWS Lambda, Node.js 22, sa-east-1).
// Conta (e-mail e senha, Google ou codigo), teste gratis (conta E celular novos), licenca assinada, cupons, bloqueio,
// atualizacao obrigatoria, transito (Amazon Location), leads/site publico, RTDN Play Billing e painel de administracao.
// Sem dependencias externas: crypto/fetch do Node + AWS SDK v3 que ja vem no runtime da Lambda.
import crypto from "node:crypto";
import { readFileSync } from "node:fs";
import { brotliCompressSync, gzipSync, constants as zlibConstants } from "node:zlib";
import { store } from "./store.mjs";
import { presign, headObject, deleteObject, deleteObjectsBatch, listKeys, listObjects } from "./s3.mjs";
import { loadSecrets } from "./secrets.mjs";
import { sendCode } from "./mail.mjs";
import { lookupCnefe, normalizeLoose as normalizeGeoQuery, warmupCnefe } from "./cnefe.mjs";
import { lookupOsmPoi } from "./pois_osm.mjs";
import { parseOfferLinesWithAi, DEFAULT_AI_PARSE_TIMEOUT_MS } from "./ai_parse.mjs";

export const AI_PARSE_TIMEOUT_MS = DEFAULT_AI_PARSE_TIMEOUT_MS;

const DAY = 86_400_000;
const TRIAL_DAYS = 7;
const SESSION_TTL = 30 * DAY;
const WEB_SESSION_TTL = 7 * DAY;
const ADMIN_SESSION_TTL = 2 * 3_600_000;
const LICENSE_TTL = 6 * 3_600_000;
const MAX_SYNC_BYTES = 20 * 1024 * 1024; // 20 MB por arquivo enviado pelo app
const MAX_PASSWORD_LEN = 128;
const REFERRAL_COMMISSION_PCT = 30;
const REFERRAL_FRIEND_BONUS_DAYS = 3;
const REFERRAL_MIN_PAYOUT_CENTS = 2500;
const REFERRAL_HOLD_DAYS_PLAY_PIX = 15;
const REFERRAL_HOLD_DAYS_CARD = 30;
const REFERRAL_CLAIM_WINDOW_MS = 72 * 3_600_000;
const REFERRAL_DAYS_OPTIONS = [
  { id: "pro_15", label: "+15 dias Profissional", days: 15, plan: "plano_pro", costCents: 897 },
  { id: "ess_15", label: "+15 dias Essencial", days: 15, plan: "plano_mensal", costCents: 447 },
  { id: "pro_7", label: "+7 dias Profissional", days: 7, plan: "plano_pro", costCents: 447 }
];
const PAID_SUB_PLANS = new Set(["plano_pro", "plano_profissional", "plano_mensal", "plano_trimestral", "plano_anual"]);
const COMMISSION_ELIGIBLE_PLANS = new Set(["plano_mensal", "plano_pro", "plano_profissional", "plano_trimestral", "plano_anual"]);
const DISCOUNT_ALLOWED_PLANS = ["plano_mensal", "plano_pro", "plano_trimestral", "plano_anual"];
const env = process.env;

// ---------------------------------------------------------------- tokens (ES256, assinatura DER)
const b64u = (buf) => Buffer.from(buf).toString("base64url");
const fromB64u = (s) => Buffer.from(s, "base64url");

export function signToken(payload, privateKeyPem) {
  const body = b64u(JSON.stringify(payload));
  const sig = crypto.sign("sha256", Buffer.from(body), { key: privateKeyPem, dsaEncoding: "der" });
  return `${body}.${b64u(sig)}`;
}

/**
 * Assina pelo KMS (a chave privada nunca sai da AWS) quando LICENSE_SIGNER=kms; senao, pela chave local.
 * Mesmo formato nos dois casos: corpo base64url + assinatura ECDSA P-256 (DER) em base64url.
 */
let kmsClient = null;
export async function signTokenAsync(payload, privateKeyPem) {
  if (env.LICENSE_SIGNER !== "kms" || !env.LICENSE_KMS_KEY) return signToken(payload, privateKeyPem);
  const body = b64u(JSON.stringify(payload));
  const { KMSClient, SignCommand } = await import("@aws-sdk/client-kms");
  kmsClient ||= new KMSClient({});
  const out = await kmsClient.send(new SignCommand({
    KeyId: env.LICENSE_KMS_KEY, Message: Buffer.from(body), MessageType: "RAW", SigningAlgorithm: "ECDSA_SHA_256"
  }));
  return `${body}.${b64u(out.Signature)}`;
}

/** Confere com uma chave publica ou com uma lista (durante a troca valem a antiga e a do KMS). */
export function verifyToken(token, publicKeyPem, typ, now = Date.now()) {
  if (typeof token !== "string" || !token.includes(".")) return null;
  const [body, sig] = token.split(".");
  let ok = false;
  for (const key of [].concat(publicKeyPem).filter(Boolean)) {
    try {
      ok = crypto.verify("sha256", Buffer.from(body), { key, dsaEncoding: "der" }, fromB64u(sig));
    } catch { ok = false; }
    if (ok) break;
  }
  if (!ok) return null;
  let p;
  try { p = JSON.parse(fromB64u(body).toString("utf8")); } catch { return null; }
  if (p.typ !== typ || typeof p.exp !== "number" || p.exp < now) return null;
  return p;
}

// ---------------------------------------------------------------- regras de plano
export function computeStatus(user, now = Date.now()) {
  if (!user) return { status: "none" };
  if (user.blocked) return { status: "blocked", reason: user.blockReason || "Conta bloqueada" };
  if (user.pending) return { status: "none", plan: "aguardando confirmação" };
  if (user.lifetime) return { status: "active", plan: "vitalicio", until: null };
  if ((user.paidUntil || 0) > now) return { status: "active", plan: user.plan || "assinatura", until: user.paidUntil };
  if ((user.trialEndsAt || 0) > now) return { status: "trial", plan: "teste", until: user.trialEndsAt };
  return { status: "expired", plan: user.plan || null, until: Math.max(user.paidUntil || 0, user.trialEndsAt || 0) || null };
}

/** Teste gratis: so para conta que nunca testou E celular que nunca testou. */
export function trialDecision(user, device) {
  if (user?.trialUsed) return { grant: false, why: "conta já usou o teste" };
  if (device?.trialUsed) return { grant: false, why: "celular já usou o teste" };
  return { grant: true };
}

const PLAY_STORE_URL = "https://play.google.com/store/apps/details?id=com.ligeirinho.filtrocorridas";

const ALLOWED_PLATFORM_RULE_KEYS = new Set([
  "IFOOD",
  "INDRIVE",
  "KEETA",
  "URBANO_NORTE",
  "LADY_DRIVER",
  "MACHINE_WL",
  "FABRICA704_WL"
]);
const SAFE_VIEW_ID_RE = /^[a-zA-Z0-9._:/-]{3,120}$/;
const UNSAFE_REGEX_BACKREF_RE = /\\[1-9]/;
const UNSAFE_REGEX_NESTED_RE = /(?:\([^)]*[+*][^)]*\)[+*?{]|[+*]\)[+*?]|\)[+*]\{|\{[^}]+\}\)[+*]|\.\*\.\*)/;

function sanitizeSafeRegexList(list) {
  if (!Array.isArray(list)) return undefined;
  const out = [];
  const seen = new Set();
  for (const item of list) {
    if (out.length >= 4) break;
    const p = String(item || "").trim();
    if (p.length < 3 || p.length > 80) continue;
    if (!p.includes("(") || !p.includes(")")) continue;
    if (p.includes("(?<=") || p.includes("(?<!")) continue;
    if (UNSAFE_REGEX_BACKREF_RE.test(p) || UNSAFE_REGEX_NESTED_RE.test(p)) continue;
    try {
      new RegExp(p, "i");
    } catch {
      continue;
    }
    if (!seen.has(p)) {
      seen.add(p);
      out.push(p);
    }
  }
  return out.length > 0 ? out : undefined;
}

export function sanitizePlatformRules(raw) {
  const out = {};
  if (!raw || typeof raw !== "object") return out;
  const src = raw.overrides && typeof raw.overrides === "object" ? raw.overrides : raw;
  for (const [k, v] of Object.entries(src)) {
    const key = String(k || "").trim().toUpperCase();
    if (!ALLOWED_PLATFORM_RULE_KEYS.has(key) || !v || typeof v !== "object") continue;
    const entry = {};
    if (Array.isArray(v.triggerViewIds)) {
      entry.triggerViewIds = [...new Set(
        v.triggerViewIds
          .map((x) => String(x || "").trim())
          .filter((x) => SAFE_VIEW_ID_RE.test(x))
      )].slice(0, 20);
    }
    if (Array.isArray(v.extraPositiveMarkers)) {
      entry.extraPositiveMarkers = [...new Set(
        v.extraPositiveMarkers
          .map((x) => String(x || "").trim().slice(0, 40))
          .filter((x) => x.length >= 2)
      )].slice(0, 25);
    }
    if (Array.isArray(v.extraNegativeMarkers)) {
      entry.extraNegativeMarkers = [...new Set(
        v.extraNegativeMarkers
          .map((x) => String(x || "").trim().slice(0, 40))
          .filter((x) => x.length >= 2)
      )].slice(0, 25);
    }
    for (const rxField of ["extraPriceRegexes", "extraDistanceRegexes", "extraDurationRegexes"]) {
      const cleaned = sanitizeSafeRegexList(v[rxField]);
      if (cleaned) entry[rxField] = cleaned;
    }
    // O servidor não pode incluir aplicativos novos no conjunto de pacotes autorizados.
    if (v.sadThreshold !== undefined) {
      const n = Number(v.sadThreshold);
      if (Number.isFinite(n)) entry.sadThreshold = Math.min(20.0, Math.max(1.0, n));
    }
    if (v.forceRefreshMs !== undefined) {
      const n = Math.floor(Number(v.forceRefreshMs));
      if (Number.isFinite(n)) entry.forceRefreshMs = Math.min(60000, Math.max(3000, n));
    }
    if (Object.keys(entry).length > 0) out[key] = entry;
  }
  return out;
}

export function normalizeChannel(raw, fallback = "") {
  const c = String(raw || "").trim().toLowerCase();
  if (c === "play" || c === "sideload") return c;
  const f = String(fallback || "").trim().toLowerCase();
  if (f === "play" || f === "sideload") return f;
  return "";
}

/**
 * Atualizacao por canal (sideload vs Google Play):
 * - sideload / legado: considera versoes APK ativas marcadas "obrigatoria" + minVersionCodeSideload / minVersionCode.
 * - play: NUNCA e travado por APK sideload obrigatorio; usa apenas minVersionCodePlay (ou fallback legado minVersionCode)
 *   e aponta sempre para a Google Play (apk=false).
 */
export function versionGate(appVersion, cfg, versions = [], downloadUrl = (v) => "", channel = "") {
  const v = Number(appVersion) || 0;
  const ch = normalizeChannel(channel);
  const live = versions.filter((x) => x.active && x.uploaded).sort((a, b) => b.versionCode - a.versionCode);
  const newest = live[0];
  if (ch === "play") {
    const min = Number(cfg?.minVersionCodePlay ?? cfg?.minVersionCode) || 0;
    const latest = Math.max(Number(cfg?.latestVersionCodePlay ?? cfg?.latestVersionCode) || 0, min);
    return {
      mustUpdate: min > 0 && v < min,
      hasUpdate: latest > 0 && v < latest,
      minVersionCode: min,
      latestVersionCode: latest,
      latestVersionName: cfg?.latestVersionNamePlay || (newest && newest.versionCode === latest ? newest.versionName || "" : ""),
      updateUrl: cfg?.playUpdateUrl || PLAY_STORE_URL,
      apk: false,
      sha256: "",
      size: 0,
      message: cfg?.message || "",
      channel: "play"
    };
  }
  const min = Math.max(
    Number(cfg?.minVersionCodeSideload ?? cfg?.minVersionCode) || 0,
    ...live.filter((x) => x.mandatory).map((x) => x.versionCode)
  );
  const latest = Math.max(Number(cfg?.latestVersionCode) || 0, newest?.versionCode || 0, min);
  const useApk = newest && newest.versionCode === latest && v < latest;
  return {
    mustUpdate: min > 0 && v < min,
    hasUpdate: latest > 0 && v < latest,
    minVersionCode: min,
    latestVersionCode: latest,
    latestVersionName: newest?.versionName || "",
    updateUrl: useApk ? downloadUrl(newest) : (cfg?.updateUrl || ""),
    apk: !!useApk,
    sha256: useApk ? newest.sha256 || "" : "",
    size: useApk ? newest.size || 0 : 0,
    message: (useApk ? newest.notes : "") || cfg?.message || "",
    channel: "sideload"
  };
}

/** Aplica um cupom ao usuario (dias somam a partir do maior entre hoje e o fim atual; nunca rebaixa plano pago). */
export function applyCoupon(user, coupon, now = Date.now()) {
  const u = { ...user };
  if (coupon.type === "lifetime") {
    u.lifetime = true;
    u.plan = "vitalicio";
  } else if (coupon.type === "trial_ext") {
    const days = Number(coupon.days) || 0;
    const base = Math.max(now, u.trialEndsAt || 0);
    u.trialEndsAt = base + days * DAY;
    u.trialUsed = true;
    u.trialExtUsed = true;
  } else {
    const days = Number(coupon.days) || 0;
    const base = Math.max(now, u.paidUntil || 0, u.trialEndsAt || 0);
    u.paidUntil = base + days * DAY;
    if (u.plan === "vitalicio") {
      u.plan = "vitalicio";
    } else if (coupon.plan === "plano_pro") {
      u.plan = "plano_pro";
    } else if (PAID_SUB_PLANS.has(u.plan)) {
      // Mantem o plano pago ativo intacto (nunca rebaixa para "cupom")
    } else {
      u.plan = coupon.plan || "cupom";
    }
  }
  return u;
}

/** Assinou durante o teste: os dias de teste que sobraram e bonus de indicacao acompanham o vencimento. */
export function applyPurchase(user, expiry, productId, now = Date.now()) {
  const u = { ...user };
  if (!u.trialBonusMs && !u.trialBonusUsed && (u.trialEndsAt || 0) > now) {
    u.trialBonusMs = u.trialEndsAt - now;
    u.trialBonusUsed = true;
  }
  u.paidUntil = Math.max(u.paidUntil || 0, expiry + (u.trialBonusMs || 0) + (u.referralBonusMs || 0));
  u.plan = productId || "assinatura";
  return u;
}

// ---------------------------------------------------------------- senha e perfil
export function hashPassword(pw) {
  const s = String(pw).slice(0, MAX_PASSWORD_LEN);
  const salt = crypto.randomBytes(16);
  const h = crypto.scryptSync(s, salt, 32, { N: 16384, r: 8, p: 1 });
  return `s1$${salt.toString("base64")}$${h.toString("base64")}`;
}

export function checkPassword(pw, stored) {
  if (typeof pw !== "string" || pw.length === 0 || pw.length > MAX_PASSWORD_LEN) return false;
  if (typeof stored !== "string" || !stored.startsWith("s1$")) return false;
  const parts = stored.split("$");
  if (parts.length !== 3 || !parts[1] || !parts[2]) return false;
  const [, salt, hash] = parts;
  const h = crypto.scryptSync(pw, Buffer.from(salt, "base64"), 32, { N: 16384, r: 8, p: 1 });
  const want = Buffer.from(hash, "base64");
  return want.length === h.length && crypto.timingSafeEqual(want, h);
}

const GENDERS = ["masculino", "feminino", "outro", "nao_informar"];
const LEAD_STATUSES = ["novo", "contatado", "convertido", "descartado"];
const cleanEmail = (v) => String(v || "").trim().toLowerCase().slice(0, 120);
const emailOk = (e) => /^[^@\s'"<>()`;\\]+@[^@\s'"<>()`;\\]+\.[^@\s'"<>()`;\\]+$/.test(e);
const cleanName = (v) => String(v || "").replace(/[<>"'`\\]/g, "").replace(/\s+/g, " ").trim().slice(0, 40);
const cleanText = (v, max = 120) => String(v || "").replace(/[<>"'`\\]/g, "").replace(/\s+/g, " ").trim().slice(0, max);
const cleanPhone = (v) => String(v || "").replace(/[^0-9+\-() ]/g, "").trim().slice(0, 24);
const cleanRefCode = (v) => String(v || "").toUpperCase().replace(/[^A-Z0-9]/g, "").slice(0, 16);
const cleanSafeUrl = (v) => {
  const s = String(v || "").trim().slice(0, 400);
  if (!s) return "";
  return /^https?:\/\/[^\s<>"'`]+$/i.test(s) ? s : "";
};

const DISPOSABLE_EMAIL_DOMAINS = new Set([
  "mailinator.com", "guerrillamail.com", "guerrillamailblock.com", "guerrillamail.net", "guerrillamail.org",
  "sharklasers.com", "grr.la", "10minutemail.com", "10minutemail.net", "tempmail.com", "temp-mail.org",
  "temp-mail.io", "tmpmail.org", "tmpmail.net", "yopmail.com", "yopmail.fr", "yopmail.net",
  "trashmail.com", "trashmail.me", "getnada.com", "nada.email", "dispostable.com", "maildrop.cc",
  "mohmal.com", "throwawaymail.com", "fakeinbox.com", "minutemail.com", "tempmailo.com",
  "emailondeck.com", "burnermail.io", "mailnesia.com", "discard.email", "inboxbear.com",
  "getairmail.com", "spam4.me", "crazymailing.com", "mytemp.email", "dropmail.me", "tempr.email",
  "tempinbox.com", "mailcatch.com", "mintemail.com", "moakt.com", "guerrillamail.de", "spamgourmet.com"
]);

/** Normaliza e-mail para deteccao de multi-conta/autoindicacao: remove +alias e pontos no Gmail/Googlemail. */
export function canonicalEmail(raw) {
  const e = cleanEmail(raw);
  const at = e.indexOf("@");
  if (at <= 0) return e;
  let local = e.slice(0, at);
  let domain = e.slice(at + 1);
  if (domain === "googlemail.com") domain = "gmail.com";
  const plusIdx = local.indexOf("+");
  if (plusIdx > 0) local = local.slice(0, plusIdx);
  if (domain === "gmail.com") local = local.replace(/\./g, "");
  return `${local}@${domain}`;
}

export function isDisposableEmail(raw) {
  const e = cleanEmail(raw);
  const at = e.lastIndexOf("@");
  if (at <= 0) return false;
  const domain = e.slice(at + 1);
  if (DISPOSABLE_EMAIL_DOMAINS.has(domain)) return true;
  for (const d of DISPOSABLE_EMAIL_DOMAINS) {
    if (domain.endsWith("." + d)) return true;
  }
  return false;
}

/** Recria conta autoexcluida preservando historico antifraude (indicacao, 1a compra, codigo e extensao de teste). */
function reviveDeletedUser(existing, now) {
  return {
    sub: existing.sub,
    createdAt: now,
    trialUsed: true,
    sessionVersion: (existing.sessionVersion || 0) + 1,
    ...(existing.referredBy ? { referredBy: existing.referredBy } : {}),
    ...(existing.referredByCode ? { referredByCode: existing.referredByCode } : {}),
    ...(existing.referredAt ? { referredAt: existing.referredAt } : {}),
    ...(existing.referredSource ? { referredSource: existing.referredSource } : {}),
    ...(existing.firstPaidAt ? { firstPaidAt: existing.firstPaidAt } : {}),
    ...(existing.referralCode ? { referralCode: existing.referralCode } : {}),
    ...(existing.trialExtUsed ? { trialExtUsed: true } : {}),
    ...(existing.referralTrialBonusApplied ? { referralTrialBonusApplied: true } : {})
  };
}

/** Confere nome, sobrenome, nascimento e genero. Devolve { profile } ou { error }. */
export function validateProfile(b, now = Date.now()) {
  const firstName = cleanName(b?.firstName);
  const lastName = cleanName(b?.lastName);
  const birthDate = String(b?.birthDate || "").trim();
  const gender = String(b?.gender || "").trim();
  if (!firstName) return { error: "Informe seu nome" };
  if (!lastName) return { error: "Informe seu sobrenome" };
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(birthDate);
  const t = m ? Date.UTC(+m[1], +m[2] - 1, +m[3]) : NaN;
  if (!m || Number.isNaN(t) || new Date(t).getUTCDate() !== +m[3]) return { error: "Data de nascimento inválida" };
  const age = (now - t) / (365.25 * DAY);
  if (age < 18) return { error: "É preciso ter 18 anos ou mais" };
  if (age > 100) return { error: "Data de nascimento inválida" };
  if (!GENDERS.includes(gender)) return { error: "Escolha o gênero" };
  return { profile: { firstName, lastName, birthDate, gender } };
}

export function validateWebProfile(b, now = Date.now()) {
  const firstName = cleanName(b?.firstName);
  const lastName = cleanName(b?.lastName);
  const birthDate = String(b?.birthDate || "").trim();
  const gender = String(b?.gender || "").trim();
  if (!firstName) return { error: "Informe seu nome" };
  if (!lastName) return { error: "Informe seu sobrenome" };
  if (birthDate) {
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(birthDate);
    const t = m ? Date.UTC(+m[1], +m[2] - 1, +m[3]) : NaN;
    if (!m || Number.isNaN(t) || new Date(t).getUTCDate() !== +m[3]) return { error: "Data de nascimento inválida" };
    const age = (now - t) / (365.25 * DAY);
    if (age < 18) return { error: "É preciso ter 18 anos ou mais" };
    if (age > 100) return { error: "Data de nascimento inválida" };
  }
  if (gender && !GENDERS.includes(gender)) return { error: "Escolha o gênero" };
  return { profile: { firstName, lastName, birthDate, gender } };
}

const profileComplete = (u) => !!(u?.firstName && u?.lastName && u?.birthDate && u?.gender);

// ---------------------------------------------------------------- Google
async function verifyGoogleIdToken(idToken) {
  const r = await fetch("https://oauth2.googleapis.com/tokeninfo?id_token=" + encodeURIComponent(idToken), {
    signal: AbortSignal.timeout(4500)
  }).catch(() => null);
  if (!r || !r.ok) return null;
  const t = await r.json();
  const allowed = (env.GOOGLE_CLIENT_IDS || "").split(",").map((s) => s.trim()).filter(Boolean);
  if (!allowed.includes(t.aud)) return null;
  if (t.iss !== "https://accounts.google.com" && t.iss !== "accounts.google.com") return null;
  if (String(t.email_verified) !== "true") return null;
  return { sub: t.sub, email: (t.email || "").toLowerCase(), name: t.name || "" };
}

// Play Billing: conta de servico (JSON em base64 na variavel GOOGLE_SA_JSON_B64), com cache de 50 min
let googleOAuthCache = { token: "", exp: 0 };
async function googleAccessToken() {
  if (!env.GOOGLE_SA_JSON_B64) return null;
  if (googleOAuthCache.token && Date.now() < googleOAuthCache.exp) return googleOAuthCache.token;
  const sa = JSON.parse(Buffer.from(env.GOOGLE_SA_JSON_B64, "base64").toString("utf8"));
  const now = Math.floor(Date.now() / 1000);
  const head = b64u(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claim = b64u(JSON.stringify({
    iss: sa.client_email, scope: "https://www.googleapis.com/auth/androidpublisher",
    aud: "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600
  }));
  const sig = b64u(crypto.sign("sha256", Buffer.from(`${head}.${claim}`), sa.private_key));
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    signal: AbortSignal.timeout(4500),
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:jwt-bearer")}&assertion=${head}.${claim}.${sig}`
  }).catch(() => null);
  if (!r || !r.ok) return null;
  const data = await r.json();
  if (data?.access_token) googleOAuthCache = { token: data.access_token, exp: Date.now() + 50 * 60_000 };
  return data?.access_token || null;
}

// ---------------------------------------------------------------- FCM HTTP v1 (Push Notifications, zero deps)
const FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const PUSH_ACTIONS = new Set(["open_app", "community", "referral", "plans"]);
const PUSH_TARGETS = new Set(["all", "trial", "active", "pro", "expired", "play", "sideload", "user"]);
const PLAY_DISALLOWED_URL_RE = /(\/conta\b|mercadopago|pix)/i;
const FCM_CONCURRENCY = 15;

let fcmOAuthCache = { token: "", projectId: "", saHash: "", exp: 0 };

export function resetFcmCacheForTest() {
  fcmOAuthCache = { token: "", projectId: "", saHash: "", exp: 0 };
}

export function sanitizePushUrl(rawUrl, dist) {
  const url = cleanSafeUrl(rawUrl);
  if (!url) return "";
  if (dist === "play" && PLAY_DISALLOWED_URL_RE.test(url)) return "";
  return url;
}

export async function fcmAccessToken(fetchImpl = fetch) {
  const rawB64 = String(env.FCM_SA_JSON_B64 || "").trim();
  if (!rawB64) return null;
  const saHash = crypto.createHash("sha256").update(rawB64).digest("hex").slice(0, 16);
  if (fcmOAuthCache.token && fcmOAuthCache.saHash === saHash && Date.now() < fcmOAuthCache.exp) {
    return { accessToken: fcmOAuthCache.token, projectId: fcmOAuthCache.projectId };
  }
  let sa;
  try {
    sa = JSON.parse(Buffer.from(rawB64, "base64").toString("utf8"));
  } catch {
    return null;
  }
  if (!sa?.client_email || !sa?.private_key || !sa?.project_id) return null;
  const nowSec = Math.floor(Date.now() / 1000);
  const head = b64u(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claim = b64u(JSON.stringify({
    iss: sa.client_email,
    scope: FCM_SCOPE,
    aud: "https://oauth2.googleapis.com/token",
    iat: nowSec,
    exp: nowSec + 3600
  }));
  let sig;
  try {
    sig = b64u(crypto.sign("sha256", Buffer.from(`${head}.${claim}`), sa.private_key));
  } catch {
    return null;
  }
  const r = await fetchImpl("https://oauth2.googleapis.com/token", {
    method: "POST",
    signal: AbortSignal.timeout(4500),
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: `grant_type=${encodeURIComponent("urn:ietf:params:oauth:grant-type:jwt-bearer")}&assertion=${head}.${claim}.${sig}`
  }).catch(() => null);
  if (!r || !r.ok) return null;
  const data = await r.json().catch(() => null);
  if (!data?.access_token) return null;
  fcmOAuthCache = {
    token: data.access_token,
    projectId: String(sa.project_id),
    saHash,
    exp: Date.now() + 50 * 60_000
  };
  return { accessToken: data.access_token, projectId: String(sa.project_id) };
}

function isFcmUnregistered(status, errData, rawText = "") {
  if (status === 404) return true;
  const details = Array.isArray(errData?.error?.details) ? errData.error.details : [];
  if (details.some((d) => String(d?.errorCode || "").toUpperCase() === "UNREGISTERED")) return true;
  const errCode = String(errData?.error?.errorCode || errData?.errorCode || errData?.code || "").toUpperCase();
  if (errCode === "UNREGISTERED" || errCode === "REGISTRATION-TOKEN-NOT-REGISTERED") return true;
  const errStr = typeof errData?.error === "string" ? errData.error : "";
  const blob = `${errData?.error?.message || ""} ${errData?.error?.status || ""} ${errStr} ${rawText}`.toLowerCase();
  return blob.includes("unregistered") || blob.includes("registration-token-not-registered");
}

async function mapConcurrent(items, concurrency, fn) {
  const results = new Array(items.length);
  let next = 0;
  const count = Math.min(Math.max(1, concurrency), items.length);
  const workers = Array.from({ length: count }, async () => {
    while (true) {
      const idx = next++;
      if (idx >= items.length) break;
      results[idx] = await fn(items[idx], idx);
    }
  });
  await Promise.all(workers);
  return results;
}

function buildFcmMessage({ fcmToken, pushId, title, body, action, url, dist }) {
  return {
    message: {
      token: fcmToken,
      notification: { title, body },
      data: {
        pushId: String(pushId),
        title: String(title),
        body: String(body),
        action: String(action),
        url: sanitizePushUrl(url, dist)
      },
      android: {
        priority: "HIGH",
        notification: {
          channel_id: "ligeirinho_avisos",
          sound: "default"
        }
      }
    }
  };
}

async function loadLivePushTokens(now = Date.now()) {
  const [rawTokens, users] = await Promise.all([
    store.listPushTokens(),
    store.listUsers()
  ]);
  const userBySub = new Map(users.map((u) => [u.sub, u]));
  const active = [];
  for (const t of rawTokens) {
    if (!t?.fcmToken || !t?.sub || !t?.did) continue;
    const u = userBySub.get(t.sub);
    if (u && (u.deleted || u.blocked)) continue;
    const st = u ? computeStatus(u, now) : { status: t.status || "none", plan: t.plan || "" };
    const dist = t.dist === "play" ? "play" : "sideload";
    active.push({
      ...t,
      dist,
      status: st.status,
      plan: st.plan || "",
      isPro: st.status === "active" && isProPlan(st.plan),
      email: cleanEmail(u?.email || "")
    });
  }
  return active;
}

function computePushStats(tokens) {
  let play = 0, sideload = 0, trial = 0, active = 0, pro = 0, expired = 0;
  for (const t of tokens) {
    if (t.dist === "play") play++;
    else sideload++;
    if (t.status === "trial") trial++;
    else if (t.status === "active") {
      active++;
      if (t.isPro) pro++;
    } else if (t.status === "expired") expired++;
  }
  return { total: tokens.length, play, sideload, trial, active, pro, expired };
}

// ---------------------------------------------------------------- respostas
/** Ids que aparecem no painel: so letras, numeros, _ e - (evita injecao no site de administracao). */
export const cleanId = (v) => String(v || "").replace(/[^A-Za-z0-9_-]/g, "").slice(0, 80);
const cleanCode = (v) => String(v || "").toUpperCase().replace(/[^A-Z0-9_-]/g, "").slice(0, 40);

const json = (status, body) => ({
  statusCode: status,
  headers: {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    "Strict-Transport-Security": "max-age=31536000; includeSubDomains"
  },
  body: JSON.stringify(body)
});
const fail = (status, code, message) => json(status, { ok: false, code, message });
const htmlHeaders = {
  "Content-Type": "text/html; charset=utf-8",
  "Cache-Control": "no-store",
  "X-Content-Type-Options": "nosniff",
  "X-Frame-Options": "DENY",
  "Strict-Transport-Security": "max-age=31536000; includeSubDomains",
  "Referrer-Policy": "no-referrer",
  "Content-Security-Policy": "default-src 'self'; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com https://accounts.google.com; font-src 'self' https://fonts.gstatic.com data:; script-src 'self' 'unsafe-inline' https://accounts.google.com; img-src 'self' data: https:; connect-src 'self' https://*.s3.sa-east-1.amazonaws.com https://accounts.google.com; frame-src https://accounts.google.com; frame-ancestors 'none'"
};

function publicCachedResponse(event, contentType, body, extraHeaders = {}, cacheControl = "public, max-age=300, stale-while-revalidate=86400") {
  const etag = '"' + crypto.createHash("sha256").update(body).digest("base64url").slice(0, 16) + '"';
  const reqHeaders = Object.fromEntries(Object.entries(event?.headers || {}).map(([k, v]) => [k.toLowerCase(), String(v || "")]));
  const inm = reqHeaders["if-none-match"] || "";
  if (inm) {
    const tags = inm.split(",").map((s) => s.trim().replace(/^W\//, ""));
    if (tags.includes("*") || tags.includes(etag)) {
      return {
        statusCode: 304,
        headers: { ETag: etag, "Cache-Control": cacheControl, Vary: "Accept-Encoding" },
        body: ""
      };
    }
  }
  return {
    statusCode: 200,
    headers: {
      "Content-Type": contentType,
      "Cache-Control": cacheControl,
      ETag: etag,
      Vary: "Accept-Encoding",
      "X-Content-Type-Options": "nosniff",
      "Strict-Transport-Security": "max-age=31536000; includeSubDomains",
      ...extraHeaders
    },
    body
  };
}

function compressResponse(resp, event) {
  if (!resp || resp.statusCode !== 200 || resp.isBase64Encoded || typeof resp.body !== "string" || resp.body.length < 1024) {
    return resp;
  }
  const h = resp.headers || {};
  const ct = String(h["Content-Type"] || h["content-type"] || "").toLowerCase();
  const compressible = ct.startsWith("text/") || ct.startsWith("application/json") || ct.startsWith("application/xml") || ct.startsWith("application/manifest+json") || ct.startsWith("image/svg+xml");
  if (!compressible) return resp;
  const reqHeaders = Object.fromEntries(Object.entries(event?.headers || {}).map(([k, v]) => [k.toLowerCase(), String(v || "")]));
  const ae = reqHeaders["accept-encoding"] || "";
  if (!ae) return resp;
  if (/\bbr\b/i.test(ae)) {
    const buf = brotliCompressSync(Buffer.from(resp.body, "utf8"), { params: { [zlibConstants.BROTLI_PARAM_QUALITY]: 5 } });
    return {
      ...resp,
      isBase64Encoded: true,
      headers: { ...h, "Content-Encoding": "br", Vary: "Accept-Encoding" },
      body: buf.toString("base64")
    };
  }
  if (/\bgzip\b/i.test(ae)) {
    const buf = gzipSync(Buffer.from(resp.body, "utf8"), { level: 6 });
    return {
      ...resp,
      isBase64Encoded: true,
      headers: { ...h, "Content-Encoding": "gzip", Vary: "Accept-Encoding" },
      body: buf.toString("base64")
    };
  }
  return resp;
}

function keys() {
  const priv = Buffer.from(env.SIGNING_PRIVATE_KEY_B64 || "", "base64").toString("utf8");
  // Chaves que valem para conferir: a antiga e a do KMS (assim ninguem perde a sessao na troca)
  const pub = [env.SIGNING_PUBLIC_KEY_B64, env.LICENSE_KMS_PUBLIC_B64]
    .filter(Boolean).map((k) => Buffer.from(k, "base64").toString("utf8"));
  return { priv, pub };
}

async function issueLicense(user, did, priv, now = Date.now()) {
  const st = computeStatus(user, now);
  if (st.status !== "trial" && st.status !== "active") return null;
  const exp = Math.min(now + LICENSE_TTL, st.until || Number.MAX_SAFE_INTEGER);
  return await signTokenAsync({ typ: "lic", sub: user.sub, did, st: st.status, plan: st.plan, until: st.until, iat: now, exp }, priv);
}

/** Valores dos planos e dias de teste (definidos no painel, aba Configuracoes). */
export function pricing(cfg) {
  const daily = Number(cfg?.priceDaily) > 0 ? Number(cfg.priceDaily) : 2.0;
  const monthly = Number(cfg?.priceMonthly) > 0 ? Number(cfg.priceMonthly) : 14.9;
  const proMonthly = Number(cfg?.priceProMonthly) > 0 ? Number(cfg.priceProMonthly) : 29.9;
  const quarterlyMonthly = Number(cfg?.priceQuarterlyMonthly) > 0 ? Number(cfg.priceQuarterlyMonthly) : 24.9;
  return {
    trialDays: Number(cfg?.trialDays) > 0 ? Number(cfg.trialDays) : TRIAL_DAYS,
    daily,
    monthly,
    essentialMonthly: monthly,
    proMonthly,
    quarterlyMonthly,
    quarterlyTotal: Math.round(quarterlyMonthly * 3 * 100) / 100
  };
}

/** Planos Profissional/Trimestral/Anual/Vitalicio recebem cota maior; Essencial/Trial recebem cota enxuta (margem >= 70%). */
export function isProPlan(plan) {
  const p = String(plan || "").toLowerCase();
  return p === "plano_pro" || p === "plano_profissional" || p === "plano_trimestral" || p === "plano_anual" || p === "vitalicio";
}

export function planLimits(cfg, plan) {
  const pro = isProPlan(plan);
  const pos = (v) => (Number(v) > 0 ? Number(v) : 0);
  if (pro) {
    return {
      tier: "pro",
      geocodeDailyLimit: pos(cfg?.geocodeDailyLimitPro) || pos(cfg?.geocodeDailyLimit) || pos(env.GEOCODE_DAILY_LIMIT) || 30,
      trafficDailyLimit: pos(cfg?.trafficDailyLimitPro) || pos(cfg?.trafficDailyLimit) || pos(env.TRAFFIC_DAILY_LIMIT) || 60,
      aiParseDailyLimit: pos(cfg?.aiParseDailyLimitPro) || pos(env.AI_PARSE_DAILY_LIMIT_PRO) || 150
    };
  }
  return {
    tier: "essential",
    geocodeDailyLimit: pos(cfg?.geocodeDailyLimitEssential) || pos(env.GEOCODE_DAILY_LIMIT_ESSENTIAL) || 10,
    trafficDailyLimit: pos(cfg?.trafficDailyLimitEssential) || pos(env.TRAFFIC_DAILY_LIMIT_ESSENTIAL) || 40,
    aiParseDailyLimit: pos(cfg?.aiParseDailyLimitEssential) || pos(env.AI_PARSE_DAILY_LIMIT_ESSENTIAL) || 60
  };
}

const apkUrl = (v, expires = 6 * 3600) => (v?.s3Key ? presign("GET", v.s3Key, expires, new Date(), process.env, `ligeirinho-${v.versionName || v.versionCode}.apk`) : "");

async function updateInfo(appVersion, channel = "") {
  const [cfg, versions] = await Promise.all([store.getAppConfig(), store.listVersions()]);
  return { cfg, gate: versionGate(appVersion, cfg, versions, apkUrl, channel) };
}

async function statusPayload(user, did, appVersion, priv, channel = "") {
  const ch = normalizeChannel(channel, user?.lastChannel || user?.lastDist);
  const { cfg, gate } = await updateInfo(appVersion, ch);
  const st = computeStatus(user);
  const admin = adminEmails().includes(String(user.email || "").toLowerCase());
  // Modo manutencao: o filtro para para todo mundo (menos o dono) ate desligar no painel
  const maintenance = cfg.maintenance?.on && !admin ? (cfg.maintenance.message || "App em manutenção. Volta em instantes.") : "";
  // Aviso: o da pessoa (mandado pelo painel) tem prioridade sobre o aviso para todos
  const notice = user.notice?.text ? user.notice : (cfg.notice?.text ? cfg.notice : null);
  return {
    ok: true,
    account: {
      email: user.email, name: [user.firstName, user.lastName].filter(Boolean).join(" ") || user.name || "",
      firstName: user.firstName || "", lastName: user.lastName || "", birthDate: user.birthDate || "", gender: user.gender || "",
      hasPassword: !!user.passwordHash, profileComplete: profileComplete(user), isAdmin: admin
    },
    notice: notice ? { id: String(notice.id || notice.at || ""), text: String(notice.text).slice(0, 500) } : null,
    commands: Array.isArray(user.commands) ? user.commands.slice(0, 10) : [],
    maintenance,
    status: st.status,
    plan: st.plan || null,
    until: st.until || null,
    trialUsed: !!user.trialUsed,
    pricing: pricing(cfg),
    update: gate,
    license: gate.mustUpdate || maintenance ? null : await issueLicense(user, did, priv),
    message: maintenance || undefined
  };
}

/** APK modificado (assinado por outra chave) nao recebe licenca. Aceita lista separada por virgula em APK_CERT_SHA256. */
function certOk(body) {
  const allowed = (env.APK_CERT_SHA256 || "")
    .split(",")
    .map((s) => s.toLowerCase().replace(/[^0-9a-f]/g, ""))
    .filter(Boolean);
  if (!allowed.length) return true;
  const got = String(body?.cert || "").toLowerCase().replace(/[^0-9a-f]/g, "");
  return allowed.includes(got);
}

async function sessionFrom(body, pub) {
  if (!certOk(body)) return { err: fail(403, "APP_MODIFIED", "Este app foi modificado. Baixe a versão oficial.") };
  const s = verifyToken(body?.session, pub, "ses");
  if (!s) return { err: fail(401, "SESSION_INVALID", "Faça login de novo") };
  // Confere se o deviceId do aparelho bate com a sessao (evita loop de sessao restaurada pelo Auto Backup em celular novo)
  const reqDid = cleanId(body?.deviceId);
  if (reqDid && reqDid !== s.did) {
    return { err: fail(409, "OTHER_DEVICE", "Esta sessão pertence a outro celular. Faça login de novo.") };
  }
  const user = await store.getUser(s.sub);
  if (!user || user.deleted) return { err: fail(401, "SESSION_INVALID", "Faça login de novo") };
  if ((s.sv || 0) !== (user.sessionVersion || 0)) return { err: fail(401, "SESSION_INVALID", "Sua sessão foi encerrada. Entre de novo.") };
  if (user.blocked) return { err: fail(403, "ACCOUNT_BLOCKED", user.blockReason || "Conta bloqueada") };
  const device = await store.getDevice(s.did);
  if (device?.blocked) return { err: fail(403, "DEVICE_BLOCKED", device.blockReason || "Este celular foi bloqueado") };
  if (user.activeDevice && user.activeDevice !== s.did) {
    return { err: fail(409, "OTHER_DEVICE", "Sua conta entrou em outro celular. Faça login de novo para usar neste.") };
  }
  return { s, user, device };
}

/** Conta ligada ao e-mail (Google, senha e codigo de acesso caem na mesma conta; tambem consulta e-mail canonico). */
async function subForEmail(email) {
  const sub = await store.subForEmail(email);
  if (sub) return sub;
  const canon = canonicalEmail(email);
  if (canon && canon !== email) {
    const canonSub = await store.subForCanonicalEmail(canon);
    if (canonSub) return canonSub;
  }
  for (const [prefix, n] of [["code-", 20], ["teste-", 16]]) {
    const legacy = prefix + crypto.createHash("sha256").update(email).digest("hex").slice(0, n);
    if (await store.getUser(legacy)) { await store.linkEmail(email, legacy); return legacy; }
  }
  return null;
}

// ---------------------------------------------------------------- indicacao unificada (regras + quarentena + clawback)
const REF_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

async function isSelfReferralDevice(referrerSub, buyerSub, did = "") {
  if (!referrerSub || !buyerSub) return false;
  if (referrerSub === buyerSub) return true;
  if (did) {
    const usersOnDev = await store.getUsersForDevice(did);
    if (usersOnDev.includes(referrerSub)) return true;
    const refUser = await store.getUser(referrerSub);
    if (refUser?.activeDevice && refUser.activeDevice === did) return true;
  }
  return await store.haveSharedDevice(referrerSub, buyerSub);
}

async function ensureUserReferralCode(user, now = Date.now()) {
  if (user.referralCode) {
    const existing = await store.getReferralCode(user.referralCode);
    if (!existing) await store.claimReferralCodeAtomic(user.referralCode, user.sub, now);
    return user.referralCode;
  }
  const baseName = String(user.firstName || "")
    .normalize("NFD").replace(/[\u0300-\u036f]/g, "")
    .toUpperCase().replace(/[^A-Z]/g, "").slice(0, 4);
  const prefix = baseName.length >= 2 ? baseName : "LG";
  const randLen = Math.max(3, Math.min(4, 8 - prefix.length));
  for (let attempt = 0; attempt < 12; attempt++) {
    let suffix = "";
    const bytes = crypto.randomBytes(randLen + 2);
    for (let i = 0; i < randLen; i++) suffix += REF_ALPHABET[bytes[i] % REF_ALPHABET.length];
    const code = (attempt < 8 ? prefix + suffix : suffix + REF_ALPHABET[bytes[randLen] % REF_ALPHABET.length] + REF_ALPHABET[bytes[randLen + 1] % REF_ALPHABET.length]).slice(0, 8);
    const ok = await store.claimReferralCodeAtomic(code, user.sub, now);
    if (ok) {
      user.referralCode = code;
      await store.putUser(user);
      return code;
    }
  }
  const fallback = "LG" + crypto.randomBytes(3).toString("hex").toUpperCase();
  await store.claimReferralCodeAtomic(fallback, user.sub, now);
  user.referralCode = fallback;
  await store.putUser(user);
  return fallback;
}

async function tryAttributeReferral(user, rawCode, refSource, did, now = Date.now()) {
  const code = cleanRefCode(rawCode);
  if (!code) return { ok: false, code: "EMPTY" };
  if (user.referredBy) return { ok: false, code: "ALREADY_REFERRED" };
  if (user.firstPaidAt) return { ok: false, code: "ALREADY_PAID" };
  const rc = await store.getReferralCode(code);
  if (!rc || !rc.sub) return { ok: false, code: "REF_NOT_FOUND" };
  if (rc.sub === user.sub) return { ok: false, code: "SELF_REFERRAL" };
  const referrer = await store.getUser(rc.sub);
  if (!referrer || referrer.deleted || referrer.blocked) return { ok: false, code: "REF_NOT_FOUND" };
  if (user.email && referrer.email && canonicalEmail(user.email) === canonicalEmail(referrer.email)) {
    return { ok: false, code: "SELF_REFERRAL" };
  }
  if (await isSelfReferralDevice(rc.sub, user.sub, did)) {
    return { ok: false, code: "SELF_REFERRAL" };
  }
  user.referredBy = rc.sub;
  user.referredByCode = rc.code;
  user.referredAt = now;
  user.referredSource = cleanText(refSource || "manual", 30);
  const existingRec = await store.getReferralByPair(rc.sub, user.sub);
  if (!existingRec) {
    await store.putReferralRecord({
      id: "ref-" + crypto.randomBytes(6).toString("hex"),
      referrerSub: rc.sub,
      buyerSub: user.sub,
      code: rc.code,
      source: user.referredSource,
      status: "signup",
      plan: null,
      paymentSource: null,
      txId: null,
      grossCents: 0,
      netPaidCents: 0,
      commissionCents: 0,
      createdAt: now,
      paidAt: null,
      availableAt: null
    });
  }
  return { ok: true, referrerSub: rc.sub, code: rc.code };
}

export function computeCommissionCents({
  originalCents, discountCents = 0, netPaidCents,
  couponDiscountPct = 0, couponAllowReferralStack = false, gatewayFeeRate = 0.01
}) {
  const paid = Math.max(0, Math.round(Number(netPaidCents) || 0));
  if (paid <= 0) return 0;
  const orig = Math.max(paid, Math.round(Number(originalCents) || paid));
  const disc = Math.max(0, Math.round(Number(discountCents) || 0));
  const pct = Number(couponDiscountPct) || 0;
  let raw = 0;
  if (pct > 0) {
    if (!couponAllowReferralStack || pct > 15) return 0;
    const envelopeMax = Math.max(0, Math.floor(orig * 0.35) - disc);
    raw = Math.min(Math.floor(paid * (REFERRAL_COMMISSION_PCT / 100)), envelopeMax);
  } else {
    raw = Math.floor(paid * (REFERRAL_COMMISSION_PCT / 100));
  }
  const netRevenueAfterGatewayCents = Math.floor(paid * (1 - (Number(gatewayFeeRate) || 0)));
  const hardCap = Math.floor(netRevenueAfterGatewayCents * 0.40);
  return Math.max(0, Math.min(raw, hardCap));
}

async function creditReferralCommission({
  buyer, source, txId, playToken = "", productId,
  originalCents, discountCents = 0, netPaidCents,
  couponDiscountPct = 0, couponAllowReferralStack = false,
  holdDays = REFERRAL_HOLD_DAYS_PLAY_PIX, gatewayFeeRate = 0.01,
  paymentSource = source, now = Date.now()
}) {
  if (!buyer?.referredBy) return { credited: false, reason: "NO_REFERRER" };
  if (!COMMISSION_ELIGIBLE_PLANS.has(productId)) return { credited: false, reason: "PLAN_EXCLUDED" };
  if ((Number(netPaidCents) || 0) <= 0) return { credited: false, reason: "ZERO_PAID" };
  const referrer = await store.getUser(buyer.referredBy);
  if (!referrer || referrer.deleted || referrer.blocked) return { credited: false, reason: "REFERRER_INVALID" };
  if (referrer.sub === buyer.sub) return { credited: false, reason: "SELF_REFERRAL" };
  if (buyer.email && referrer.email && canonicalEmail(buyer.email) === canonicalEmail(referrer.email)) {
    return { credited: false, reason: "SELF_REFERRAL" };
  }
  if (await isSelfReferralDevice(referrer.sub, buyer.sub, buyer.activeDevice || "")) {
    return { credited: false, reason: "SELF_REFERRAL" };
  }
  const commissionCents = computeCommissionCents({
    originalCents, discountCents, netPaidCents,
    couponDiscountPct, couponAllowReferralStack, gatewayFeeRate
  });
  if (commissionCents <= 0) return { credited: false, reason: "ZERO_COMMISSION" };

  const availableAt = now + holdDays * DAY;
  const holdSk = `${String(availableAt).padStart(13, "0")}#${source}:${txId}`;
  const txClaimed = await store.claimCommissionTx(source, txId, {
    source, txId, referrerSub: referrer.sub, buyerSub: buyer.sub,
    productId, originalCents, discountCents, netPaidCents, commissionCents,
    paymentSource, status: "pending_hold", availableAt, holdSk, createdAt: now
  });
  if (!txClaimed) return { credited: false, reason: "DUPLICATE_TX" };

  const buyerClaimed = await store.claimReferralBuyerOnce(buyer.sub, {
    source, txId, referrerSub: referrer.sub, productId, commissionCents, at: now
  });
  if (!buyerClaimed) {
    await store.transitionCommissionTxStatus(source, txId, "pending_hold", "skipped_repeat", { skippedAt: now });
    return { credited: false, reason: "BUYER_ALREADY_CREDITED" };
  }

  if (source === "play" && playToken) {
    await store.setPlayCommTxForToken(playToken, txId);
  }
  await store.putPendingHold(holdSk, {
    source, txId, referrerSub: referrer.sub, buyerSub: buyer.sub,
    commissionCents, availableAt, createdAt: now
  });
  await store.walletAddPending(referrer.sub, commissionCents, now);
  const existingRec = await store.getReferralByPair(referrer.sub, buyer.sub);
  await store.putReferralRecord({
    ...(existingRec || {
      id: "ref-" + crypto.randomBytes(6).toString("hex"),
      referrerSub: referrer.sub,
      buyerSub: buyer.sub,
      code: buyer.referredByCode || referrer.referralCode || "",
      source: buyer.referredSource || "unknown",
      createdAt: buyer.referredAt || now
    }),
    status: "pending_hold",
    plan: productId,
    paymentSource,
    txId,
    grossCents: originalCents,
    netPaidCents,
    commissionCents,
    paidAt: now,
    availableAt
  });
  await store.logFinancialAudit("commission_credited", {
    referrerSub: referrer.sub, buyerSub: buyer.sub, source, txId,
    productId, netPaidCents, commissionCents, holdDays, availableAt
  }, now);
  return { credited: true, commissionCents, availableAt };
}

async function clawbackReferralCommission(source, txId, reason, now = Date.now()) {
  if (!source || !txId) return { clawedBack: false };
  const tx = await store.getCommissionTx(source, txId);
  if (!tx || tx.status === "clawed_back" || tx.status === "skipped_repeat") return { clawedBack: false };

  const fromPending = await store.transitionCommissionTxStatus(source, txId, "pending_hold", "clawed_back", {
    clawedBackAt: now, clawbackReason: String(reason || "")
  });
  if (fromPending) {
    if (tx.holdSk) await store.delPendingHold(tx.holdSk);
    await store.walletClawbackPending(tx.referrerSub, tx.commissionCents, now);
    const rec = await store.getReferralByPair(tx.referrerSub, tx.buyerSub);
    if (rec) {
      await store.putReferralRecord({ ...rec, status: "clawed_back", clawedBackAt: now, clawbackReason: String(reason || "") });
    }
    await store.logFinancialAudit("commission_clawed_back", {
      referrerSub: tx.referrerSub, buyerSub: tx.buyerSub, source, txId,
      commissionCents: tx.commissionCents, from: "pending_hold", reason: String(reason || "")
    }, now);
    return { clawedBack: true, from: "pending_hold", commissionCents: tx.commissionCents };
  }

  const fromAvail = await store.transitionCommissionTxStatus(source, txId, "available", "clawed_back", {
    clawedBackAt: now, clawbackReason: String(reason || "")
  });
  if (fromAvail) {
    const w = await store.walletClawbackAvailable(tx.referrerSub, tx.commissionCents, now);
    const rec = await store.getReferralByPair(tx.referrerSub, tx.buyerSub);
    if (rec) {
      await store.putReferralRecord({ ...rec, status: "clawed_back", clawedBackAt: now, clawbackReason: String(reason || "") });
    }
    await store.logFinancialAudit("commission_clawed_back", {
      referrerSub: tx.referrerSub, buyerSub: tx.buyerSub, source, txId,
      commissionCents: tx.commissionCents, from: "available", reason: String(reason || ""),
      newAvailableCents: w?.availableCents ?? 0, locked: !!w?.locked
    }, now);
    return { clawedBack: true, from: "available", commissionCents: tx.commissionCents, locked: !!w?.locked };
  }
  return { clawedBack: false };
}

function estimatePlayPaidCents(sub, productId, cfg) {
  if (!sub || sub.testPurchase) return 0;
  if (sub.subscriptionState !== "SUBSCRIPTION_STATE_ACTIVE") return 0;
  if (!COMMISSION_ELIGIBLE_PLANS.has(productId)) return 0;
  if (Number(sub.paymentState) === 2) return 0; // Play free trial
  const li = sub.lineItems?.[0] || {};
  if (li.signupPromotion) return 0; // Play promo code
  const offerId = String(li.offerDetails?.offerId || "");
  const offerTags = Array.isArray(li.offerDetails?.offerTags) ? li.offerDetails.offerTags.map((t) => String(t).toLowerCase()) : [];
  if (offerTags.some((t) => t.includes("trial") || t.includes("free") || t.includes("promo"))) return 0;
  if (/trial|free|gratis|promo/i.test(offerId)) return 0;
  if (sub.priceAmountMicros !== undefined && Number(sub.priceAmountMicros) <= 0) return 0;
  if (li.offerDetails?.priceAmountMicros !== undefined && Number(li.offerDetails.priceAmountMicros) <= 0) return 0;
  const rp = li.autoRenewingPlan?.recurringPrice;
  if (rp && (rp.units !== undefined || rp.nanos !== undefined)) {
    const cents = Math.round((Number(rp.units || 0) + Number(rp.nanos || 0) / 1e9) * 100);
    return cents > 0 ? cents : 0;
  }
  if (Number(sub.priceAmountMicros) > 0) {
    return Math.round(Number(sub.priceAmountMicros) / 10_000);
  }
  const catalog = mpPlanCatalog(cfg);
  const plan = catalog[productId];
  return plan ? Math.round(plan.amount * 100) : 0;
}

function maskBuyerLabel(u) {
  if (!u) return "Motorista";
  if (u.firstName) {
    const lastInit = u.lastName ? ` ${u.lastName.charAt(0).toUpperCase()}.` : "";
    return `${u.firstName}${lastInit}`;
  }
  const em = String(u.email || "");
  const at = em.indexOf("@");
  if (at > 1) return `${em.slice(0, 2)}***${em.slice(at)}`;
  return "Motorista";
}

function maskPixKey(key, type) {
  const s = String(key || "");
  if (s.length <= 4) return "****";
  if (type === "email" && s.includes("@")) {
    const [l, d] = s.split("@");
    return `${l.slice(0, 2)}***@${d}`;
  }
  return `${s.slice(0, 3)}***${s.slice(-3)}`;
}

// ---------------------------------------------------------------- login e cadastro
const reqIpKey = (event) => {
  const raw = String(event?.requestContext?.http?.sourceIp || "").trim();
  if (!raw) return "";
  return crypto.createHash("sha256").update(raw).digest("hex").slice(0, 16);
};

export async function finishLogin(g, did, body, now = Date.now()) {
  const { priv } = keys();
  if (!certOk(body)) return fail(403, "APP_MODIFIED", "Este app foi modificado. Baixe a versão oficial.");
  let device = await store.getDevice(did);
  if (device?.blocked) return fail(403, "DEVICE_BLOCKED", device.blockReason || "Este celular foi bloqueado");
  const sub = (await subForEmail(g.email)) || g.sub;
  let user = await store.getUser(sub);
  // Conta bloqueada ou apagada pelo admin NAO pode renascer via Google ou codigo
  if (user && (user.adminBanned || (user.blocked && !user.selfDeleted))) {
    return fail(403, "ACCOUNT_BLOCKED", user.blockReason || "Conta bloqueada");
  }
  // Autoexclusao: volta como conta nova, mas preserva historico antifraude (sem novo teste gratis)
  if (user?.deleted) user = reviveDeletedUser(user, now);
  const isNew = !user;
  user = user || { sub, createdAt: now, trialUsed: false };
  user.email = g.email;
  user.canonicalEmail = canonicalEmail(g.email);
  const reqChannel = normalizeChannel(body?.channel || body?.dist, user.lastChannel || user.lastDist);
  if (reqChannel) {
    user.lastDist = reqChannel;
    user.lastChannel = reqChannel;
  }
  if (g.name && !user.firstName) {
    const parts = cleanName(g.name).split(" ");
    user.firstName = parts.shift() || "";
    user.lastName = user.lastName || parts.join(" ");
  }
  // Protecao contra pre-cadastro malicioso antes do Google Sign-In: se estava pendente (nao verificado),
  // o dono real do e-mail via Google limpa a senha nao confirmada, invalida sessoes antigas e libera a conta.
  if (g.google) {
    const wasUnverified = user.pending || user.emailVerified === false;
    user.google = true;
    user.pending = false;
    user.emailVerified = true;
    if (wasUnverified) {
      user.passwordHash = undefined;
      user.sessionVersion = (user.sessionVersion || 0) + 1;
    }
  }
  if (user.blocked) return fail(403, "ACCOUNT_BLOCKED", user.blockReason || "Conta bloqueada");

  // Registra vinculo aparelho <-> conta para deteccao anti-autoindicacao multi-canal
  await store.recordDeviceUser(did, sub, now);

  // Atribuicao opcional de indicacao (silenciosa: codigo invalido nunca bloqueia login)
  if (body?.refCode && !user.referredBy && !user.firstPaidAt && (isNew || (now - (user.createdAt || now)) <= REFERRAL_CLAIM_WINDOW_MS)) {
    const src = body?.refSource || (body?.dist === "play" ? "play_referrer" : "manual");
    await tryAttributeReferral(user, body.refCode, src, did, now).catch(() => {});
  }

  const cfg = await store.getAppConfig();
  const baseDays = pricing(cfg).trialDays;
  let grantedDays = baseDays;
  let trial = trialDecision(user, device);
  if (trial.grant) {
    const claimed = await store.claimDeviceTrialAtomic(did, sub, now);
    if (claimed) {
      const refSharedDev = user.referredBy ? await isSelfReferralDevice(user.referredBy, sub, did) : false;
      const bonusDays = (user.referredBy && !refSharedDev && !user.referralTrialBonusApplied) ? REFERRAL_FRIEND_BONUS_DAYS : 0;
      grantedDays = baseDays + bonusDays;
      user.trialUsed = true;
      user.trialEndsAt = now + grantedDays * DAY;
      if (bonusDays > 0) user.referralTrialBonusApplied = true;
      device = { ...(device || {}), trialUsed: true, trialBy: sub, trialAt: now };
    } else {
      trial = { grant: false, why: "Este celular já usou o período grátis em outra conta" };
    }
  }
  const prevActiveDevice = user.activeDevice || "";
  const prevDeviceUser = device?.lastUser || "";
  user.activeDevice = did;
  user.lastSeenAt = now;
  user.androidLoginCount = (user.androidLoginCount || 0) + 1;
  user.lastAppVersion = Number(body?.appVersion) || 0;
  device = {
    ...(device || {}), did, firstSeen: device?.firstSeen || now, lastSeen: now, lastUser: sub,
    model: String(body?.deviceModel || "").slice(0, 60)
  };
  await store.putUser(user);
  await store.linkEmail(g.email, sub);
  await store.linkCanonicalEmail(user.canonicalEmail, sub);
  await store.putDevice(device);
  if (prevActiveDevice && prevActiveDevice !== did) {
    await store.deletePushToken(sub, prevActiveDevice).catch(() => {});
  }
  if (prevDeviceUser && prevDeviceUser !== sub) {
    await store.deletePushToken(prevDeviceUser, did).catch(() => {});
  }
  await store.log(sub, isNew ? "conta criada" : "login", { did, via: g.via || "", trial: trial.grant ? `${grantedDays} dias` : trial.why });
  const session = await signTokenAsync({ typ: "ses", sub, did, sv: user.sessionVersion || 0, iat: now, exp: now + SESSION_TTL }, priv);
  return json(200, {
    ...(await statusPayload(user, did, body?.appVersion, priv, reqChannel)), session,
    trialGranted: trial.grant, trialDays: trial.grant ? grantedDays : 0, trialNote: trial.grant ? "" : trial.why
  });
}

async function routeGoogle(body, now = Date.now()) {
  const did = cleanId(body?.deviceId);
  if (!did || !body?.idToken) return fail(400, "BAD_REQUEST", "Dados de login incompletos");
  const g = await verifyGoogleIdToken(body.idToken);
  if (!g) return fail(401, "GOOGLE_INVALID", "Não foi possível confirmar sua conta Google");
  return finishLogin({ ...g, google: true, via: "google" }, did, body, now);
}

/** Entrar com codigo de acesso (criado no painel, vale 1 vez, ligado a um e-mail). Testes e suporte. */
async function routeLoginCode(body, event, now = Date.now()) {
  if (!certOk(body)) return fail(403, "APP_MODIFIED", "Este app foi modificado. Baixe a versão oficial.");
  const did = cleanId(body?.deviceId);
  const code = cleanCode(body?.code);
  const ip = reqIpKey(event);
  if (!did || !code) return fail(400, "BAD_REQUEST", "Digite o código de acesso");
  if (await tooManyFailures("lcode:" + did, now) || (ip && await tooManyFailures("lcodeip:" + ip, now, 15))) {
    return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora.");
  }
  const device = await store.getDevice(did);
  if (device?.blocked) return fail(403, "DEVICE_BLOCKED", device.blockReason || "Este celular foi bloqueado");
  const lc = await store.claimLoginCodeAtomic(code, did, now);
  if (!lc) {
    await store.countFailure(failKey("lcode:" + did, now));
    if (ip) await store.countFailure(failKey("lcodeip:" + ip, now));
    return fail(401, "CODE_INVALID", "Código inválido ou já usado");
  }
  const sub = "code-" + crypto.createHash("sha256").update(lc.email).digest("hex").slice(0, 20);
  const u = await store.getUser((await subForEmail(lc.email)) || sub);
  if (u?.pending) { u.pending = false; u.emailVerified = true; await store.putUser(u); }
  return finishLogin({ sub, email: lc.email, via: "codigo" }, did, body, now);
}

/** Exigir codigo de confirmacao por e-mail no cadastro? Desligado por padrao enquanto o AWS SES aguarda liberacao; liga pelo painel (Config). */
const emailVerifyRequired = (cfg) => cfg?.requireEmailVerify === true;

/** Codigo de 6 digitos por e-mail. Sem SES liberado ou com verificacao desligada, fica visivel no painel (aba Codigos). */
async function issueCode(email, purpose, now = Date.now(), skipEmail = false) {
  const old = await store.getCode(email, purpose);
  if (old && old.createdAt > now - 60_000 && old.exp > now) return { sent: !!old.sent, again: true };
  const code = String(crypto.randomInt(0, 1_000_000)).padStart(6, "0");
  const sent = skipEmail ? false : await sendCode(email, code, purpose);
  await store.putCode(email, purpose, {
    hash: crypto.createHash("sha256").update(`${email}:${code}`).digest("hex"),
    exp: now + 15 * 60_000, attempts: 0, createdAt: now, sent,
    plain: sent ? undefined : code, ttl: Math.floor(now / 1000) + 86400
  });
  return { sent, code: env.STORE === "memory" ? code : undefined };
}

async function checkCode(email, purpose, code, now = Date.now()) {
  const c = await store.getCode(email, purpose);
  if (!c || c.exp < now) return "Código vencido. Peça um novo.";
  if ((c.attempts || 0) >= 5) return "Muitas tentativas. Peça um novo código.";
  const got = crypto.createHash("sha256").update(`${email}:${String(code || "").replace(/\D/g, "")}`).digest("hex");
  if (got !== c.hash) {
    const inc = await store.incrementCodeAttemptsAtomic(email, purpose, 5);
    if (!inc.ok) return "Muitas tentativas. Peça um novo código.";
    return "Código errado";
  }
  await store.delCode(email, purpose);
  return null;
}

const failKey = (who, now = Date.now()) => `${who}#${new Date(now).toISOString().slice(0, 13)}`;
async function tooManyFailures(who, now = Date.now(), max = 10) {
  const b = await store._backend();
  const it = await b.get(`FAIL#${failKey(who, now)}`, "N");
  return (it?.n || 0) >= max;
}

async function routeRegister(body, event) {
  const email = cleanEmail(body?.email);
  const ip = reqIpKey(event);
  if (!emailOk(email)) return fail(400, "BAD_EMAIL", "E-mail inválido");
  if (isDisposableEmail(email)) return fail(400, "DISPOSABLE_EMAIL", "Use um e-mail pessoal válido (e-mails temporários não são permitidos).");
  if (await tooManyFailures("reg:" + email) || (ip && await tooManyFailures("regip:" + ip, Date.now(), 15))) {
    return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora.");
  }
  const pw = String(body?.password || "");
  if (pw.length < 8) return fail(400, "WEAK_PASSWORD", "A senha precisa ter 8 caracteres ou mais");
  if (pw.length > MAX_PASSWORD_LEN) return fail(400, "WEAK_PASSWORD", "Senha muito longa (máx. 128 caracteres)");
  const v = validateProfile(body);
  if (v.error) return fail(400, "BAD_PROFILE", v.error);
  const canon = canonicalEmail(email);
  const existingSub = await subForEmail(email);
  const existing = existingSub ? await store.getUser(existingSub) : null;
  if (existing && (existing.adminBanned || (existing.blocked && !existing.selfDeleted))) {
    return fail(403, "ACCOUNT_BLOCKED", existing.blockReason || "Conta bloqueada");
  }
  if (existing && !existing.pending && !existing.deleted) {
    return fail(409, "EMAIL_EXISTS", "Já existe uma conta com este e-mail. Entre com sua senha, com o Google ou use \"Esqueci a senha\".");
  }
  const cfg = await store.getAppConfig();
  // Contas na lista ADMIN_EMAILS exigem confirmacao de e-mail mesmo quando verificacao geral esta desligada (evita squatting)
  const mustVerify = emailVerifyRequired(cfg) || adminEmails().includes(email);
  const now = Date.now();
  const isFresh = !existing;
  const user = existing?.deleted
    ? reviveDeletedUser(existing, now)
    : (existing || { sub: "u-" + crypto.randomBytes(8).toString("hex"), createdAt: now, trialUsed: false });
  if (isFresh) {
    const claimed = await store.claimEmailLink(email, user.sub);
    if (!claimed) {
      return fail(409, "EMAIL_EXISTS", "Já existe uma conta com este e-mail. Entre com sua senha, com o Google ou use \"Esqueci a senha\".");
    }
    const canonClaimed = await store.claimCanonicalEmailLink(canon, user.sub);
    if (!canonClaimed) {
      return fail(409, "EMAIL_EXISTS", "Já existe uma conta com este e-mail. Entre com sua senha, com o Google ou use \"Esqueci a senha\".");
    }
  }
  const regCh = normalizeChannel(body?.channel || body?.dist);
  Object.assign(user, v.profile, {
    email, canonicalEmail: canon, pending: mustVerify, emailVerified: false, deleted: false, selfDeleted: false, blocked: false, blockReason: "",
    passwordHash: hashPassword(pw),
    ...(regCh ? { lastDist: regCh, lastChannel: regCh } : {})
  });
  const did = cleanId(body?.deviceId);
  if (body?.refCode && !user.referredBy && !user.firstPaidAt) {
    const src = body?.refSource || (body?.dist === "play" ? "play_referrer" : "manual");
    await tryAttributeReferral(user, body.refCode, src, did, now).catch(() => {});
  }
  await store.putUser(user);
  if (!isFresh) {
    await store.linkEmail(email, user.sub);
    await store.linkCanonicalEmail(canon, user.sub);
  }
  await store.countFailure(failKey("reg:" + email));
  if (ip) await store.countFailure(failKey("regip:" + ip));
  if (!mustVerify) {
    await store.log(user.sub, "cadastro", { emailVerifySkipped: true });
    if (did) return finishLogin({ sub: user.sub, email, via: "cadastro" }, did, body, now);
    return json(200, { ok: true, needVerify: false, email, emailSent: false });
  }
  const r = await issueCode(email, "verify");
  await store.log(user.sub, "cadastro", { emailSent: r.sent });
  return json(200, { ok: true, needVerify: true, email, emailSent: r.sent, testCode: r.code });
}

async function routeVerify(body) {
  const email = cleanEmail(body?.email);
  const did = cleanId(body?.deviceId);
  if (!did) return fail(400, "BAD_REQUEST", "Dados incompletos");
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  if (!user || user.deleted) return fail(404, "NOT_FOUND", "Conta não encontrada");
  const err = await checkCode(email, "verify", body?.code);
  if (err) return fail(401, "CODE_INVALID", err);
  user.pending = false; user.emailVerified = true;
  await store.putUser(user);
  return finishLogin({ sub, email, via: "senha" }, did, body);
}

async function routePasswordLogin(body, event) {
  const email = cleanEmail(body?.email);
  const did = cleanId(body?.deviceId);
  const ip = reqIpKey(event);
  if (!emailOk(email) || !did || !body?.password) return fail(400, "BAD_REQUEST", "Informe e-mail e senha");
  if (await tooManyFailures(email) || (ip && await tooManyFailures("loginip:" + ip, Date.now(), 25))) {
    return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora ou use \"Esqueci a senha\".");
  }
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  if (!user || user.deleted || !user.passwordHash || !checkPassword(body.password, user.passwordHash)) {
    await store.countFailure(failKey(email));
    if (ip) await store.countFailure(failKey("loginip:" + ip));
    const hint = user && !user.deleted && !user.passwordHash ? " Sua conta foi criada sem senha: entre com Google ou crie uma senha em \"Esqueci a senha\"." : "";
    return fail(401, "BAD_LOGIN", "E-mail ou senha incorretos." + hint);
  }
  if (user.pending || user.emailVerified === false) {
    const cfg = await store.getAppConfig();
    if (emailVerifyRequired(cfg)) {
      const r = await issueCode(email, "verify");
      return json(403, { ok: false, code: "EMAIL_NOT_VERIFIED", message: "Confirme seu e-mail com o código que enviamos.", email, emailSent: r.sent, testCode: r.code });
    }
    if (user.pending) {
      user.pending = false;
      await store.putUser(user);
    }
  }
  return finishLogin({ sub, email, via: "senha" }, did, body);
}

async function routeForgot(body, event) {
  const email = cleanEmail(body?.email);
  const ip = reqIpKey(event);
  if (!emailOk(email)) return fail(400, "BAD_EMAIL", "E-mail inválido");
  if (await tooManyFailures("forgot:" + email, Date.now(), 6) || (ip && await tooManyFailures("forgotip:" + ip, Date.now(), 15))) {
    return fail(429, "TOO_MANY", "Muitos pedidos de código. Espere um pouco.");
  }
  await store.countFailure(failKey("forgot:" + email));
  if (ip) await store.countFailure(failKey("forgotip:" + ip));
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  let r = { sent: false };
  // Troca de senha sempre tenta enviar via SES (quando configurado), mesmo com verificacao de cadastro desligada
  if (user && !user.deleted && !user.blocked) r = await issueCode(email, "reset", Date.now(), false);
  return json(200, { ok: true, email, emailSent: r.sent, testCode: r.code, message: "Se houver conta com este e-mail, enviamos um código." });
}

async function routeReset(body) {
  const email = cleanEmail(body?.email);
  const did = cleanId(body?.deviceId);
  if (!did) return fail(400, "BAD_REQUEST", "Dados incompletos");
  const pw = String(body?.password || "");
  if (pw.length < 8) return fail(400, "WEAK_PASSWORD", "A senha precisa ter 8 caracteres ou mais");
  if (pw.length > MAX_PASSWORD_LEN) return fail(400, "WEAK_PASSWORD", "Senha muito longa (máx. 128 caracteres)");
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  if (!user || user.deleted) return fail(401, "CODE_INVALID", "Código errado");
  if (user.blocked) return fail(403, "ACCOUNT_BLOCKED", user.blockReason || "Conta bloqueada");
  const err = await checkCode(email, "reset", body?.code);
  if (err) return fail(401, "CODE_INVALID", err);
  user.passwordHash = hashPassword(pw);
  user.pending = false; user.emailVerified = true;
  user.sessionVersion = (user.sessionVersion || 0) + 1;
  await store.putUser(user);
  await store.log(sub, "senha trocada", {});
  return finishLogin({ sub, email, via: "senha" }, did, body);
}

async function routeResend(body, event) {
  const email = cleanEmail(body?.email);
  const ip = reqIpKey(event);
  if (await tooManyFailures("resend:" + email, Date.now(), 6) || (ip && await tooManyFailures("resendip:" + ip, Date.now(), 15))) {
    return fail(429, "TOO_MANY", "Muitos pedidos de código. Espere um pouco.");
  }
  await store.countFailure(failKey("resend:" + email));
  if (ip) await store.countFailure(failKey("resendip:" + ip));
  const purpose = body?.purpose === "reset" ? "reset" : "verify";
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  if (!user || user.deleted || user.blocked) return json(200, { ok: true, emailSent: false });
  const cfg = await store.getAppConfig();
  const skipEmail = purpose === "verify" && !emailVerifyRequired(cfg) && !adminEmails().includes(email);
  const r = await issueCode(email, purpose, Date.now(), skipEmail);
  return json(200, { ok: true, emailSent: r.sent, again: !!r.again, testCode: r.code });
}

async function routeProfile(body) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const v = validateProfile(body);
  if (v.error) return fail(400, "BAD_PROFILE", v.error);
  const ch = normalizeChannel(body?.channel || body?.dist, r.user.lastChannel || r.user.lastDist);
  const user = { ...r.user, ...v.profile, ...(ch ? { lastChannel: ch, lastDist: ch } : {}) };
  await store.putUser(user);
  return json(200, await statusPayload(user, r.s.did, body?.appVersion, priv, ch));
}

/** Autoexclusao de conta pelo proprio motorista (exigencia Play Store / LGPD). */
/** Apaga do S3 e da tabela todas as copias e registros de uma conta. Devolve quantos arquivos saíram. */
async function deleteUserFiles(sub) {
  const keysToDelete = [];
  const backups = await store.listBackups(sub);
  for (const b of backups) {
    if (b.key) keysToDelete.push(b.key);
    await store.delBackup(sub, b.kind);
  }
  const logFiles = await store.listLogFiles(sub, 1000);
  for (const f of logFiles) {
    if (f.key) keysToDelete.push(f.key);
    await store.delLogFile(sub, f.at);
  }
  if (sub && !String(sub).includes("/")) {
    for (const prefix of [`users/${sub}/`, `logs/${sub}/`]) {
      const listed = await listKeys(prefix).catch(() => []);
      keysToDelete.push(...listed);
    }
  }
  const { deleted, failed } = await deleteObjectsBatch(keysToDelete);
  if (failed.length) {
    await store.markPendingPurge(sub, failed).catch(() => {});
  }
  return deleted;
}

async function routeDeleteOwnAccount(body, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const u = {
    ...r.user,
    deleted: true,
    selfDeleted: true,
    deletedAt: now,
    blocked: true,
    blockReason: "Conta excluída pelo usuário",
    firstName: "",
    lastName: "",
    birthDate: "",
    gender: "",
    name: "",
    passwordHash: undefined,
    lastPurchaseToken: undefined,
    activeDevice: "",
    adminNote: "",
    notice: null,
    commands: [],
    lastUsageAt: undefined,
    lastUsageSummary: undefined,
    trialUsed: true,
    sessionVersion: (r.user.sessionVersion || 0) + 1
  };
  await store.putUser(u);
  await store.deletePushTokensForUser(u.sub).catch(() => 0);
  await store.deleteAllUsage(u.sub);
  if (r.user.email) {
    await store.delCode(r.user.email, "verify").catch(() => {});
    await store.delCode(r.user.email, "reset").catch(() => {});
  }
  // Apaga tambem os arquivos da conta (zonas, ganhos, favoritos, ajustes e registros) do armazenamento
  const removed = await deleteUserFiles(u.sub);
  await store.log(u.sub, "conta excluida pelo usuario", { did: r.s.did, arquivos: removed });
  return json(200, { ok: true, deleted: true });
}

// ---------------------------------------------------------------- leads (site publico)
async function routePublicLead(body, event, now = Date.now()) {
  const name = cleanText(body?.name, 60);
  const whatsapp = cleanPhone(body?.whatsapp || body?.phone);
  const email = cleanEmail(body?.email);
  const city = cleanText(body?.city, 60);
  const vehicle = body?.vehicle === "carro" ? "carro" : "moto";
  const apps = cleanText(body?.apps || "99 e Uber", 40);
  const source = cleanText(body?.source || "site", 30);
  if (!name) return fail(400, "BAD_REQUEST", "Informe seu nome");
  if (!whatsapp && !emailOk(email)) return fail(400, "BAD_REQUEST", "Informe seu WhatsApp ou e-mail");
  const ip = reqIpKey(event) || cleanId(whatsapp || email || "anon");
  if (await tooManyFailures("lead:" + ip, now)) return fail(429, "TOO_MANY", "Muitos envios seguidos. Tente mais tarde.");
  await store.countFailure(failKey("lead:" + ip, now));
  const id = "ld-" + crypto.randomBytes(6).toString("hex");
  const lead = {
    id, name, whatsapp, email: emailOk(email) ? email : "", city, vehicle, apps, source,
    status: "novo", note: "", createdAt: now, updatedAt: now
  };
  await store.putLead(lead);
  return json(200, { ok: true, id, message: "Recebemos seu contato! Você já pode baixar o app e testar 7 dias grátis." });
}

// ---------------------------------------------------------------- plano
async function routeLicense(body) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const ch = normalizeChannel(body?.channel || body?.dist, r.user.lastChannel || r.user.lastDist);
  const user = {
    ...r.user,
    lastSeenAt: Date.now(),
    lastAppVersion: Number(body?.appVersion) || r.user.lastAppVersion || 0,
    ...(ch ? { lastChannel: ch, lastDist: ch } : {})
  };
  await store.putUser(user);
  return json(200, await statusPayload(user, r.s.did, body?.appVersion, priv, ch));
}

async function redeemCouponForUser(user, rawCode, event, now = Date.now(), did = "") {
  const ip = reqIpKey(event);
  const countFail = async () => {
    await store.countFailure(failKey("coupon:" + user.sub, now));
    if (ip) await store.countFailure(failKey("couponip:" + ip, now));
  };
  if (await tooManyFailures("coupon:" + user.sub, now, 10) || (ip && await tooManyFailures("couponip:" + ip, now, 20))) {
    return { err: fail(429, "TOO_MANY", "Muitas tentativas de cupom. Tente mais tarde.") };
  }
  const code = cleanCode(rawCode);
  if (!code) {
    await countFail();
    return { err: fail(400, "COUPON_INVALID", "Digite o cupom") };
  }
  const c = await store.getCoupon(code);
  if (!c || c.active === false) {
    await countFail();
    return { err: fail(404, "COUPON_INVALID", "Cupom inválido") };
  }
  if (c.expiresAt && c.expiresAt < now) {
    await countFail();
    return { err: fail(410, "COUPON_EXPIRED", "Cupom vencido") };
  }
  if (c.type === "discount_pct") {
    await countFail();
    return { err: fail(400, "COUPON_CHECKOUT_ONLY", "Este cupom de desconto deve ser aplicado na tela de pagamento do plano.") };
  }
  const effDid = did || user.activeDevice || "";
  const device = effDid ? await store.getDevice(effDid) : null;
  const isAcquisition = c.type === "trial_ext" || !!c.firstPurchaseOnly;
  if (isAcquisition && user.firstPaidAt) {
    await countFail();
    return { err: fail(409, "COUPON_FIRST_PURCHASE_ONLY", "Este cupom vale apenas para quem ainda não assinou.") };
  }
  if (c.type === "trial_ext") {
    if (user.trialExtUsed || device?.trialExtUsed) {
      await countFail();
      return { err: fail(409, "COUPON_ALREADY", "Esta conta ou aparelho já usou uma extensão de teste.") };
    }
  }
  const claim = await store.markCouponUsedAtomic(code, user.sub, c.maxUses || 0, now, effDid, isAcquisition);
  if (!claim.ok) {
    await countFail();
    return {
      err: (claim.code === "COUPON_ALREADY" || claim.code === "COUPON_DEVICE_ALREADY")
        ? fail(409, "COUPON_ALREADY", claim.code === "COUPON_DEVICE_ALREADY" ? "Este aparelho já usou este cupom" : "Você já usou este cupom")
        : fail(410, "COUPON_USED_UP", "Cupom esgotado")
    };
  }
  const updated = applyCoupon(user, c, now);
  await store.putUser(updated);
  if (c.type === "trial_ext" && effDid) {
    await store.putDevice({ ...(device || { did: effDid, firstSeen: now }), trialExtUsed: true, trialExtAt: now });
  }
  await store.log(user.sub, "cupom", { code, type: c.type, days: c.days || 0, did: effDid });
  const couponMessage = c.type === "lifetime"
    ? "Acesso vitalício liberado"
    : c.type === "trial_ext"
      ? `+${c.days} dias extras de teste liberados`
      : `+${c.days} dias liberados`;
  return { user: updated, coupon: c, couponMessage };
}

async function routeRedeem(body, event, now = Date.now()) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const res = await redeemCouponForUser(r.user, body?.code, event, now, r.s.did);
  if (res.err) return res.err;
  const ch = normalizeChannel(body?.channel || body?.dist, res.user.lastChannel || res.user.lastDist);
  return json(200, { ...(await statusPayload(res.user, r.s.did, body?.appVersion, priv, ch)), couponMessage: res.couponMessage });
}

async function validateDiscountCoupon(user, device, productId, rawCode, cfg, now = Date.now()) {
  const catalog = mpPlanCatalog(cfg);
  const plan = catalog[productId];
  if (!plan) return { err: fail(400, "INVALID_PRODUCT", "Plano inválido") };
  if (productId === "plano_diario") {
    return { err: fail(400, "COUPON_PLAN_NOT_ALLOWED", "Cupons de desconto não se aplicam ao plano diário.") };
  }
  const code = cleanCode(rawCode);
  if (!code) return { err: fail(400, "COUPON_INVALID", "Digite o código do cupom") };
  const c = await store.getCoupon(code);
  if (!c || c.active === false) return { err: fail(404, "COUPON_INVALID", "Cupom inválido") };
  if (c.type !== "discount_pct") return { err: fail(400, "COUPON_NOT_DISCOUNT", "Este cupom não é de desconto para checkout.") };
  if (c.expiresAt && c.expiresAt < now) return { err: fail(410, "COUPON_EXPIRED", "Cupom vencido") };
  const pct = Math.round(Number(c.discountPct) || 0);
  if (pct < 1 || pct > 30) return { err: fail(400, "COUPON_INVALID", "Cupom de desconto inválido") };
  const allowed = Array.isArray(c.allowedPlans) && c.allowedPlans.length
    ? c.allowedPlans.filter((p) => p !== "plano_diario")
    : ["plano_mensal", "plano_pro", "plano_trimestral"];
  if (!allowed.includes(productId)) {
    return { err: fail(400, "COUPON_PLAN_NOT_ALLOWED", "Este cupom não vale para o plano selecionado.") };
  }
  const firstOnly = c.firstPurchaseOnly !== false;
  if (firstOnly && (user.firstPaidAt || device?.firstPaidAt)) {
    return { err: fail(409, "COUPON_FIRST_PURCHASE_ONLY", "Este cupom vale apenas para a primeira assinatura.") };
  }
  if (await store.couponUsedBy(code, user.sub)) {
    return { err: fail(409, "COUPON_ALREADY", "Você já usou este cupom") };
  }
  const did = device?.did || user.activeDevice || "";
  if (did && await store.couponUsedByDevice(code, did)) {
    return { err: fail(409, "COUPON_ALREADY", "Este aparelho já usou este cupom") };
  }
  if (Number(c.maxUses) > 0) {
    const activeRes = await store.listCouponReservations(code, now);
    const otherActive = activeRes.filter((r) => r.sub !== user.sub).length;
    if ((Number(c.uses) || 0) + otherActive >= Number(c.maxUses)) {
      return { err: fail(410, "COUPON_USED_UP", "Cupom esgotado") };
    }
  }
  const origCents = Math.round(plan.amount * 100);
  const discountCents = Math.round(origCents * pct / 100);
  const finalCents = Math.max(100, origCents - discountCents);
  const allowReferralStack = !!(c.allowReferralStack && pct <= 15);
  return {
    coupon: c,
    code: c.code,
    productId,
    discountPct: pct,
    origCents,
    discountCents,
    finalCents,
    originalAmount: round2(origCents / 100),
    discountAmount: round2(discountCents / 100),
    finalAmount: round2(finalCents / 100),
    allowReferralStack,
    label: `${pct}% OFF no 1º pagamento`
  };
}

const VALID_BILLING_PRODUCTS = new Set(["plano_diario", "plano_mensal", "plano_pro", "plano_trimestral", "plano_anual"]);

async function fetchGoogleSubscription(token) {
  const access = await googleAccessToken();
  if (!access || !env.PLAY_PACKAGE_NAME) return { err: "BILLING_NOT_READY", transient: true };
  const url = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${env.PLAY_PACKAGE_NAME}/purchases/subscriptionsv2/tokens/${encodeURIComponent(token)}`;
  const g = await fetch(url, { headers: { Authorization: `Bearer ${access}` }, signal: AbortSignal.timeout(4500) }).catch(() => null);
  if (!g) return { err: "GOOGLE_UNAVAILABLE", transient: true };
  if (g.status >= 500 || g.status === 429) return { err: "GOOGLE_UNAVAILABLE", transient: true };
  if (!g.ok) return { err: "PURCHASE_INVALID", transient: false };
  const sub = await g.json();
  const etag = String(sub?.etag || g.headers?.get?.("etag") || "");
  return { sub, etag };
}

async function deferGoogleSubscription(token, days) {
  if (!token || !days || !env.PLAY_PACKAGE_NAME) return { ok: false, reason: "NOT_CONFIGURED" };
  const cur = await fetchGoogleSubscription(token);
  if (cur.err || !cur.sub) return { ok: false, reason: cur.err || "FETCH_FAILED" };
  const sub = cur.sub;
  const li = sub.lineItems?.[0];
  if (sub.subscriptionState !== "SUBSCRIPTION_STATE_ACTIVE" || !li?.autoRenewingPlan) {
    return { ok: false, reason: "NOT_AUTO_RENEWING" };
  }
  const etag = cur.etag || String(sub.etag || "");
  if (!etag) return { ok: false, reason: "NO_ETAG" };
  const access = await googleAccessToken();
  if (!access) return { ok: false, reason: "NO_ACCESS_TOKEN" };
  const url = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${env.PLAY_PACKAGE_NAME}/purchases/subscriptionsv2/tokens/${encodeURIComponent(token)}:defer`;
  const r = await fetch(url, {
    method: "POST",
    headers: { Authorization: `Bearer ${access}`, "Content-Type": "application/json" },
    body: JSON.stringify({ deferralContext: { etag, deferDuration: `${Number(days) * 86400}s` } }),
    signal: AbortSignal.timeout(4500)
  }).catch(() => null);
  if (!r || !r.ok) return { ok: false, reason: "DEFER_FAILED" };
  const data = await r.json().catch(() => ({}));
  const newExpiryRaw = data?.itemExpiryTimeDetails?.[0]?.expiryTime || data?.newExpiryTime || "";
  const curExpiry = Math.max(...(sub.lineItems || []).map((x) => Date.parse(x.expiryTime) || 0), 0);
  const newExpiryMs = Date.parse(newExpiryRaw) || (curExpiry > 0 ? curExpiry + Number(days) * DAY : 0);
  return { ok: true, newExpiryMs };
}

async function routeBilling(body, now = Date.now()) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const token = String(body?.purchaseToken || "");
  if (!token) return fail(400, "BAD_REQUEST", "Compra sem comprovante");
  const res = await fetchGoogleSubscription(token);
  if (res.err === "BILLING_NOT_READY" || res.transient) return fail(503, "BILLING_NOT_READY", "Pagamento temporariamente indisponível");
  if (res.err) return fail(402, "PURCHASE_INVALID", "O Google não confirmou a compra");
  const sub = res.sub;
  if (sub.testPurchase && env.AWS_LAMBDA_FUNCTION_NAME && env.ALLOW_TEST_PURCHASE !== "1") {
    return fail(402, "TEST_PURCHASE_REJECTED", "Compras de teste não são aceitas em produção");
  }
  const active = ["SUBSCRIPTION_STATE_ACTIVE", "SUBSCRIPTION_STATE_IN_GRACE_PERIOD"].includes(sub.subscriptionState);
  const expiry = Math.max(...(sub.lineItems || []).map((li) => Date.parse(li.expiryTime) || 0), 0);
  const productId = String(sub.lineItems?.[0]?.productId || "");
  const latestOrderId = String(sub.latestOrderId || sub.lineItems?.[0]?.latestSuccessfulOrderId || "");
  const offerId = String(sub.lineItems?.[0]?.offerDetails?.offerId || "");
  const obfuscatedExternalAccountId = String(sub.externalAccountIdentifiers?.obfuscatedExternalAccountId || "");
  if (!active || expiry <= now) {
    return fail(402, "PURCHASE_INACTIVE", "Esta assinatura não está ativa no Google Play");
  }
  if (productId && !VALID_BILLING_PRODUCTS.has(productId)) {
    return fail(400, "INVALID_PRODUCT", "Plano não reconhecido");
  }
  const claim = await store.claimPurchaseOwner(token, r.user.sub);
  if (!claim.ok) return fail(409, "PURCHASE_OTHER_ACCOUNT", "Esta compra pertence a outra conta");
  const cfg = await store.getAppConfig();
  const paidCents = estimatePlayPaidCents(sub, productId, cfg);
  const user = applyPurchase({
    ...r.user,
    lastPurchaseToken: token,
    ...(latestOrderId ? { lastPlayOrderId: latestOrderId } : {}),
    ...(offerId ? { lastPlayOfferId: offerId } : {}),
    ...(paidCents > 0 && !r.user.firstPaidAt ? { firstPaidAt: now } : {})
  }, expiry, productId || "assinatura", now);
  await store.putUser(user);
  if (paidCents > 0 && r.s.did) {
    const dev = await store.getDevice(r.s.did);
    if (dev && !dev.firstPaidAt) await store.putDevice({ ...dev, firstPaidAt: now });
  }
  if (paidCents > 0) {
    const txId = latestOrderId || crypto.createHash("sha256").update(token).digest("hex").slice(0, 32);
    await creditReferralCommission({
      buyer: user,
      source: "play",
      txId,
      playToken: token,
      productId,
      originalCents: paidCents,
      discountCents: 0,
      netPaidCents: paidCents,
      holdDays: REFERRAL_HOLD_DAYS_PLAY_PIX,
      gatewayFeeRate: 0.15,
      paymentSource: "play",
      now
    }).catch((e) => console.error("referral credit play err", e));
  }
  await store.log(r.user.sub, "assinatura", {
    state: sub.subscriptionState, productId, expiry, latestOrderId, offerId, obfuscatedExternalAccountId
  });
  const ch = normalizeChannel(body?.channel || body?.dist, user.lastChannel || user.lastDist || "play");
  return json(200, await statusPayload(user, r.s.did, body?.appVersion, priv, ch));
}

/** Webhook RTDN (Google Play Pub/Sub): atualiza renovacoes, cancelamentos e estornos em tempo real. */
async function routeBillingRtdn(body, event, now = Date.now()) {
  if (env.AWS_LAMBDA_FUNCTION_NAME && !env.RTDN_SECRET) {
    return fail(503, "RTDN_NOT_CONFIGURED", "Webhook RTDN sem segredo configurado");
  }
  if (env.RTDN_SECRET) {
    const got = Buffer.from(String(event?.headers?.["x-rtdn-secret"] || event?.queryStringParameters?.secret || ""));
    const want = Buffer.from(String(env.RTDN_SECRET));
    if (got.length !== want.length || !crypto.timingSafeEqual(got, want)) {
      return fail(403, "FORBIDDEN", "Segredo inválido");
    }
  }
  const b64 = body?.message?.data;
  if (!b64) return json(200, { ok: true, ignored: true });
  let msg;
  try { msg = JSON.parse(Buffer.from(b64, "base64").toString("utf8")); } catch { return fail(400, "BAD_JSON", "Dados inválidos"); }
  const notif = msg?.subscriptionNotification;
  const token = notif?.purchaseToken;
  if (!token) return json(200, { ok: true, ignored: true });

  const res = await fetchGoogleSubscription(token);
  if (res.transient) return fail(503, "RTDN_RETRY", "Falha temporária ao consultar Google Play");
  if (res.err) return json(200, { ok: true, deferred: res.err });
  const sub = res.sub;
  if (sub.testPurchase && env.AWS_LAMBDA_FUNCTION_NAME && env.ALLOW_TEST_PURCHASE !== "1") {
    return json(200, { ok: true, ignored: "test_purchase" });
  }

  let ownerSub = await store.getPurchaseOwner(token);
  const obfuscatedExternalAccountId = String(sub.externalAccountIdentifiers?.obfuscatedExternalAccountId || "");
  if (!ownerSub && obfuscatedExternalAccountId) {
    const candidate = await store.getUser(obfuscatedExternalAccountId);
    if (candidate && !candidate.deleted) {
      const claimed = await store.claimPurchaseOwner(token, candidate.sub);
      if (claimed.ok) ownerSub = candidate.sub;
    }
  }
  if (!ownerSub) return json(200, { ok: true, unknownOwner: true });
  const user = await store.getUser(ownerSub);
  if (!user || user.deleted) return json(200, { ok: true, missingUser: true });

  const state = sub.subscriptionState || "";
  const expiry = Math.max(...(sub.lineItems || []).map((li) => Date.parse(li.expiryTime) || 0), 0);
  const productId = String(sub.lineItems?.[0]?.productId || "");
  const latestOrderId = String(sub.latestOrderId || sub.lineItems?.[0]?.latestSuccessfulOrderId || "");
  const offerId = String(sub.lineItems?.[0]?.offerDetails?.offerId || "");
  let updated = { ...user, lastPurchaseToken: token };
  if (latestOrderId) updated.lastPlayOrderId = latestOrderId;
  if (offerId) updated.lastPlayOfferId = offerId;

  if (["SUBSCRIPTION_STATE_ACTIVE", "SUBSCRIPTION_STATE_IN_GRACE_PERIOD"].includes(state) && expiry > now) {
    const cfg = await store.getAppConfig();
    const paidCents = estimatePlayPaidCents(sub, productId, cfg);
    if (paidCents > 0 && !updated.firstPaidAt) updated.firstPaidAt = now;
    updated = applyPurchase(updated, expiry, productId, now);
    await store.putUser(updated);
    if (paidCents > 0) {
      const txId = latestOrderId || crypto.createHash("sha256").update(token).digest("hex").slice(0, 32);
      await creditReferralCommission({
        buyer: updated,
        source: "play",
        txId,
        playToken: token,
        productId,
        originalCents: paidCents,
        discountCents: 0,
        netPaidCents: paidCents,
        holdDays: REFERRAL_HOLD_DAYS_PLAY_PIX,
        gatewayFeeRate: 0.15,
        paymentSource: "play",
        now
      }).catch((e) => console.error("referral credit rtdn err", e));
    }
  } else if (["SUBSCRIPTION_STATE_EXPIRED", "SUBSCRIPTION_STATE_ON_HOLD", "SUBSCRIPTION_STATE_PAUSED", "SUBSCRIPTION_STATE_REVOKED"].includes(state)) {
    // Protege APENAS vitalicio ou cortesia pura sem assinatura paga (cupom NUNCA bloqueia revogacao de assinatura paga!)
    const pureCourtesy = updated.plan === "cortesia" && !user.lastPurchaseToken && !user.firstPaidAt;
    if (!updated.lifetime && !pureCourtesy) {
      if (state === "SUBSCRIPTION_STATE_REVOKED" || state === "SUBSCRIPTION_STATE_ON_HOLD") {
        updated.paidUntil = now - 1;
        updated.trialBonusMs = 0;
        if (state === "SUBSCRIPTION_STATE_REVOKED") {
          updated.trialEndsAt = Math.min(updated.trialEndsAt || 0, now - 1);
        }
      } else {
        updated.paidUntil = Math.min(updated.paidUntil || now - 1, expiry || now - 1);
      }
    }
    await store.putUser(updated);
    if (state === "SUBSCRIPTION_STATE_REVOKED" || state === "SUBSCRIPTION_STATE_ON_HOLD") {
      const byTok = await store.getPlayCommTxForToken(token);
      const txId = byTok?.txId || latestOrderId || crypto.createHash("sha256").update(token).digest("hex").slice(0, 32);
      await clawbackReferralCommission("play", txId, state, now).catch((e) => console.error("clawback rtdn err", e));
    }
  } else {
    await store.putUser(updated);
  }
  await store.log(ownerSub, "rtdn", { type: notif.notificationType, state, expiry, latestOrderId, offerId });
  return json(200, { ok: true, state });
}

// ---------------------------------------------------------------- Mercado Pago (exclusivo APK sideload)
const MP_API_BASE = "https://api.mercadopago.com";
const round2 = (v) => Math.round((Number(v) || 0) * 100) / 100;

function mpPlanCatalog(cfg) {
  const p = pricing(cfg);
  return {
    plano_diario: { productId: "plano_diario", title: "Ligeirinho — Plano Diário (24h)", amount: round2(p.daily), durationDays: 1 },
    plano_mensal: { productId: "plano_mensal", title: "Ligeirinho — Plano Essencial (30 dias)", amount: round2(p.monthly), durationDays: 30 },
    plano_pro: { productId: "plano_pro", title: "Ligeirinho — Plano Profissional (30 dias)", amount: round2(p.proMonthly), durationDays: 30 },
    plano_trimestral: { productId: "plano_trimestral", title: "Ligeirinho — Plano Trimestral (90 dias)", amount: round2(p.quarterlyTotal), durationDays: 90 }
  };
}

/** Soma os dias do plano ao maior vencimento atual (preserva dias gratis restantes sem duplicar em renovacoes). */
export function applyMpPurchase(user, durationDays, productId, now = Date.now()) {
  const u = { ...user };
  const base = Math.max(now, u.paidUntil || 0, u.trialEndsAt || 0);
  u.paidUntil = base + Number(durationDays) * DAY;
  u.plan = productId || "assinatura";
  u.paymentProvider = "mercadopago";
  return u;
}

const mpPayerEmail = (user) => {
  const em = cleanEmail(user?.email);
  return emailOk(em) && !em.endsWith(".local")
    ? em
    : `motorista-${cleanId(user?.sub).slice(0, 16) || "app"}@ligeirinho.app`;
};

const publicBaseUrl = (event) => {
  const pinned = String(env.PUBLIC_BASE_URL || "").trim().replace(/\/+$/, "");
  if (pinned) return pinned;
  const h = event?.headers || {};
  const host = h.host || h.Host || event?.requestContext?.domainName || "d07z412uu9.execute-api.sa-east-1.amazonaws.com";
  return `https://${String(host).replace(/[^A-Za-z0-9.:-]/g, "")}`;
};

const formatBrtIso = (ms) => new Date(ms - 3 * 3_600_000).toISOString().replace("Z", "-03:00");

async function mpFetch(path, opts = {}) {
  const token = String(env.MERCADOPAGO_ACCESS_TOKEN || "").trim();
  let r;
  try {
    r = await fetch(`${MP_API_BASE}${path}`, {
      ...opts,
      headers: {
        Authorization: `Bearer ${token}`,
        "Content-Type": "application/json",
        ...(opts.headers || {})
      },
      signal: AbortSignal.timeout(7000)
    });
  } catch {
    return { ok: false, status: 0, data: null, networkError: true };
  }
  const data = await r.json().catch(() => null);
  return { ok: r.ok, status: r.status, data, networkError: false };
}

async function reconcileMpPayment(mpPayment, now = Date.now()) {
  const externalRef = String(mpPayment?.external_reference || "");
  // Conta Mercado Pago compartilhada: ignora pagamentos que nao comecam com "lg-" ou nao existem aqui
  if (!externalRef.startsWith("lg-")) return { ignored: true };
  const order = await store.getMpOrder(externalRef);
  if (!order) return { ignored: true };

  const mpPaymentId = String(mpPayment?.id || "");
  const currency = String(mpPayment?.currency_id || "").toUpperCase();
  const paidAmount = Number(mpPayment?.transaction_amount);
  if (currency !== "BRL" || !Number.isFinite(paidAmount) || Math.abs(paidAmount - Number(order.amount)) > 0.02) {
    console.warn("mp: valor/moeda divergente", { orderId: order.id, mpPaymentId, currency, paidAmount, expected: order.amount });
    return { error: "AMOUNT_MISMATCH" };
  }
  const isTestToken = String(env.MERCADOPAGO_ACCESS_TOKEN || "").startsWith("TEST-");
  if (!isTestToken && mpPayment?.live_mode === false) {
    console.warn("mp: live_mode=false com token de producao", { orderId: order.id, mpPaymentId });
    return { error: "MODE_MISMATCH" };
  }

  const status = String(mpPayment?.status || "").toLowerCase();
  if (status === "approved") {
    if (!mpPaymentId) return { error: "MISSING_PAYMENT_ID" };
    const claim = await store.claimMpOrderApproval(order.id, mpPaymentId, order.sub, now);
    if (!claim.ok) return { error: "OTHER_ACCOUNT" };
    if (claim.newlyApproved) {
      if (order.couponCode) {
        await store.delCouponReservation(order.couponCode, order.id).catch(() => {});
      }
      const user = await store.getUser(order.sub);
      let updatedUser = user;
      if (user && !user.deleted) {
        updatedUser = applyMpPurchase(user, order.durationDays, order.productId, now);
        if (!updatedUser.firstPaidAt) updatedUser.firstPaidAt = now;
        await store.putUser(updatedUser);
        const effDid = order.did || user.activeDevice || "";
        if (order.couponCode) {
          await store.commitCouponUsedForOrder(order.couponCode, order.sub, effDid, now).catch(() => {});
        }
        if (effDid) {
          const dev = await store.getDevice(effDid);
          if (dev && !dev.firstPaidAt) await store.putDevice({ ...dev, firstPaidAt: now });
        }
      }
      const pmId = String(mpPayment?.payment_method_id || "").toLowerCase();
      const pmType = String(mpPayment?.payment_type_id || "").toLowerCase();
      const isPix = pmId === "pix" || pmType === "bank_transfer" || (!pmId && !pmType && order.method === "pix");
      const holdDays = isPix ? REFERRAL_HOLD_DAYS_PLAY_PIX : REFERRAL_HOLD_DAYS_CARD;
      const gatewayFeeRate = isPix ? 0.01 : 0.05;
      const nextOrder = {
        ...order,
        status: "APPROVED",
        mpPaymentId,
        paymentMethodId: pmId || order.method,
        approvedAt: now
      };
      await store.putMpOrder(nextOrder);
      if (updatedUser && !updatedUser.deleted) {
        const originalCents = Math.round(Number(order.originalAmount ?? order.amount) * 100);
        const discountCents = Math.round(Number(order.discountAmount || 0) * 100);
        const netPaidCents = Math.round(Number(order.finalAmount ?? order.amount) * 100);
        await creditReferralCommission({
          buyer: updatedUser,
          source: "mp",
          txId: order.id,
          productId: order.productId,
          originalCents,
          discountCents,
          netPaidCents,
          couponDiscountPct: Number(order.couponDiscountPct) || 0,
          couponAllowReferralStack: !!order.couponAllowReferralStack,
          holdDays,
          gatewayFeeRate,
          paymentSource: isPix ? "mp_pix" : "mp_card",
          now
        }).catch((e) => console.error("referral credit mp err", e));
      }
      await store.log(order.sub, "pagamento_mp", {
        orderId: order.id, mpPaymentId, productId: order.productId, amount: order.amount,
        couponCode: order.couponCode || "", method: order.method, durationDays: order.durationDays
      });
      return { status: "APPROVED", order: nextOrder };
    }
    return { status: "APPROVED", order: { ...order, status: "APPROVED", mpPaymentId } };
  }

  if (status === "refunded" || status === "charged_back" || status === "in_mediation") {
    // So marca sentinela de estorno se o pedido ja foi aprovado (evita travar estorno em corrida com aprovacao)
    if (order.status !== "APPROVED") return { status: order.status, order };
    const ref = await store.claimMpOrderRefund(order.id, mpPaymentId || "0", now);
    if (ref.newlyRefunded) {
      const user = await store.getUser(order.sub);
      // Protege APENAS vitalicio ou cortesia pura sem pagamento (cupom NUNCA protege contra estorno/mediacao!)
      const pureCourtesy = user && user.plan === "cortesia" && !user.firstPaidAt && user.paymentProvider !== "mercadopago";
      if (user && !user.deleted && !user.lifetime && !pureCourtesy) {
        const reduced = (user.paidUntil || 0) - Number(order.durationDays) * DAY;
        user.paidUntil = reduced > now ? reduced : now - 1;
        // Reverte o plano para o anterior se o estorno for do plano atual (impede manter cotas do Pro apos estorno)
        if (user.plan === order.productId || user.plan === "cupom") {
          user.plan = reduced > now ? (order.prevPlan || "") : "";
        }
        await store.putUser(user);
      }
      await clawbackReferralCommission("mp", order.id, status, now).catch((e) => console.error("clawback mp err", e));
      const nextOrder = {
        ...order,
        status: "REFUNDED",
        refundReason: status,
        mpPaymentId: mpPaymentId || order.mpPaymentId,
        refundedAt: now
      };
      await store.putMpOrder(nextOrder);
      await store.log(order.sub, "estorno_mp", { orderId: order.id, mpPaymentId, status });
      return { status: "REFUNDED", order: nextOrder };
    }
    return { status: "REFUNDED", order };
  }

  if (status === "rejected" || status === "cancelled") {
    if (order.status === "PENDING") {
      if (order.couponCode) await store.delCouponReservation(order.couponCode, order.id).catch(() => {});
      const nextOrder = { ...order, status: "REJECTED", mpPaymentId: mpPaymentId || order.mpPaymentId, updatedAt: now };
      await store.putMpOrder(nextOrder);
      return { status: "REJECTED", order: nextOrder };
    }
    return { status: order.status, order };
  }

  if (mpPaymentId && !order.mpPaymentId) {
    const nextOrder = { ...order, mpPaymentId };
    await store.putMpOrder(nextOrder);
    return { status: order.status, order: nextOrder };
  }
  return { status: order.status, order };
}

async function reconcileMpPaymentById(paymentId, now = Date.now()) {
  const id = String(paymentId || "").trim();
  if (!/^\d{1,20}$/.test(id)) return { ignored: true };
  const res = await mpFetch(`/v1/payments/${id}`, { method: "GET" });
  if (res.networkError || res.status >= 500 || res.status === 429) return { transient: true };
  if (!res.ok || !res.data) return { ignored: true };
  return reconcileMpPayment(res.data, now);
}

async function previewMpCouponForUser(user, body, event, now = Date.now(), did = "") {
  const ip = reqIpKey(event);
  if (await tooManyFailures("coupon:" + user.sub, now, 10) || (ip && await tooManyFailures("couponip:" + ip, now, 20))) {
    return fail(429, "TOO_MANY", "Muitas tentativas de cupom. Tente mais tarde.");
  }
  const productId = String(body?.planId || body?.productId || "");
  const rawCode = body?.couponCode || body?.code || "";
  const cfg = await store.getAppConfig();
  const effDid = did || user.activeDevice || "";
  const device = effDid ? await store.getDevice(effDid) : null;
  const v = await validateDiscountCoupon(user, device, productId, rawCode, cfg, now);
  if (v.err) {
    await store.countFailure(failKey("coupon:" + user.sub, now));
    if (ip) await store.countFailure(failKey("couponip:" + ip, now));
    return v.err;
  }
  return json(200, {
    ok: true,
    code: v.code,
    productId: v.productId,
    discountPct: v.discountPct,
    originalAmount: v.originalAmount,
    discountAmount: v.discountAmount,
    finalAmount: v.finalAmount,
    label: v.label,
    allowReferralStack: v.allowReferralStack
  });
}

async function routeMpPreview(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  return previewMpCouponForUser(r.user, body, event, now, r.s.did);
}

async function createMpOrderForUser(user, body, event, now = Date.now(), opts = { fromWeb: false, did: "" }) {
  if (!String(env.MERCADOPAGO_ACCESS_TOKEN || "").trim()) {
    return fail(503, "MP_NOT_READY", "Pagamento pelo Mercado Pago temporariamente indisponível");
  }
  if (await tooManyFailures("mp:" + user.sub, now)) {
    return fail(429, "TOO_MANY", "Muitas tentativas de pagamento. Aguarde um pouco.");
  }
  const cfg = await store.getAppConfig();
  const catalog = mpPlanCatalog(cfg);
  const plan = catalog[String(body?.productId || "")];
  if (!plan) return fail(400, "INVALID_PRODUCT", "Plano inválido");
  const method = body?.method === "checkout" ? "checkout" : "pix";
  const effDid = opts?.did || user.activeDevice || "";

  let discount = null;
  const rawCoupon = cleanCode(body?.couponCode || "");
  if (rawCoupon) {
    const device = effDid ? await store.getDevice(effDid) : null;
    const v = await validateDiscountCoupon(user, device, plan.productId, rawCoupon, cfg, now);
    if (v.err) return v.err;
    discount = v;
  }

  await store.countFailure(failKey("mp:" + user.sub, now));

  const orderId = "lg-" + crypto.randomBytes(8).toString("hex");
  const baseUrl = publicBaseUrl(event);
  const notifUrl = `${baseUrl}/v1/billing/mp/webhook`;
  const finalAmount = discount ? discount.finalAmount : plan.amount;
  const originalAmount = discount ? discount.originalAmount : plan.amount;
  const discountAmount = discount ? discount.discountAmount : 0;
  const couponFields = discount ? {
    couponCode: discount.code,
    couponDiscountPct: discount.discountPct,
    couponAllowReferralStack: discount.allowReferralStack,
    originalAmount,
    discountAmount,
    finalAmount
  } : {
    originalAmount,
    discountAmount: 0,
    finalAmount
  };

  if (discount) {
    await store.putCouponReservation(discount.code, orderId, {
      orderId, sub: user.sub, did: effDid, createdAt: now, expiresAt: now + 30 * 60_000
    });
  }
  const releaseRes = async () => {
    if (discount) await store.delCouponReservation(discount.code, orderId).catch(() => {});
  };

  if (method === "pix") {
    const expiresAt = now + 30 * 60_000;
    const pendingOrder = {
      id: orderId, sub: user.sub, did: effDid, productId: plan.productId, prevPlan: user.plan || "",
      durationDays: plan.durationDays, amount: finalAmount, ...couponFields, currency: "BRL", method: "pix",
      status: "PENDING", mpPaymentId: "", createdAt: now, expiresAt
    };
    // Salva ANTES de chamar o Mercado Pago para que um webhook rapido nunca perca um pedido pago
    await store.putMpOrder(pendingOrder);
    const res = await mpFetch("/v1/payments", {
      method: "POST",
      headers: { "X-Idempotency-Key": orderId },
      body: JSON.stringify({
        transaction_amount: finalAmount,
        description: discount ? `${plan.title} (${discount.code})` : plan.title,
        payment_method_id: "pix",
        external_reference: orderId,
        notification_url: notifUrl,
        date_of_expiration: formatBrtIso(expiresAt),
        payer: {
          email: mpPayerEmail(user),
          first_name: user.firstName || "Motorista",
          last_name: user.lastName || "Ligeirinho"
        }
      })
    });
    if (!res.ok) {
      await releaseRes();
      await store.putMpOrder({ ...pendingOrder, status: "FAILED" }).catch(() => {});
      const msg = String(res.data?.message || "");
      const cause = JSON.stringify(res.data?.cause || "");
      if (/yourself/i.test(msg) || cause.includes("2067")) {
        return fail(400, "MP_SELF_PAY", "O Mercado Pago não permite pagar com a própria conta vendedora. Use outra conta ou e-mail.");
      }
      console.error("mp: erro ao criar pix", { status: res.status, msg });
      return fail(502, "MP_ERROR", "Não foi possível gerar o PIX agora. Tente novamente.");
    }
    const txData = res.data?.point_of_interaction?.transaction_data || {};
    if (!txData.qr_code) {
      await releaseRes();
      await store.putMpOrder({ ...pendingOrder, status: "FAILED" }).catch(() => {});
      return fail(502, "MP_ERROR", "Mercado Pago não retornou o código PIX");
    }
    await store.putMpOrder({ ...pendingOrder, mpPaymentId: String(res.data.id || "") });
    return json(200, {
      ok: true, orderId, method: "pix", productId: plan.productId, title: plan.title, amount: finalAmount,
      ...(discount ? { originalAmount, discountAmount, couponCode: discount.code } : {}),
      pixCopiaECola: txData.qr_code, pixQrCodeBase64: txData.qr_code_base64 || "",
      ticketUrl: txData.ticket_url || "", expiresAt
    });
  }

  const pendingCheckout = {
    id: orderId, sub: user.sub, did: effDid, productId: plan.productId, prevPlan: user.plan || "",
    durationDays: plan.durationDays, amount: finalAmount, ...couponFields, currency: "BRL", method: "checkout",
    status: "PENDING", preferenceId: "", checkoutUrl: "", createdAt: now
  };
  await store.putMpOrder(pendingCheckout);
  const fromSuffix = opts?.fromWeb ? "&from=web" : "";
  const res = await mpFetch("/checkout/preferences", {
    method: "POST",
    headers: { "X-Idempotency-Key": orderId },
    body: JSON.stringify({
      items: [{ id: plan.productId, title: discount ? `${plan.title} (${discount.code})` : plan.title, quantity: 1, currency_id: "BRL", unit_price: finalAmount }],
      payer: {
        email: mpPayerEmail(user),
        name: user.firstName || undefined,
        surname: user.lastName || undefined
      },
      external_reference: orderId,
      notification_url: notifUrl,
      back_urls: {
        success: `${baseUrl}/pagamento/retorno?status=approved&order=${orderId}${fromSuffix}`,
        pending: `${baseUrl}/pagamento/retorno?status=pending&order=${orderId}${fromSuffix}`,
        failure: `${baseUrl}/pagamento/retorno?status=failure&order=${orderId}${fromSuffix}`
      },
      auto_return: "approved",
      statement_descriptor: "LIGEIRINHO"
    })
  });
  if (!res.ok || !res.data?.init_point) {
    await releaseRes();
    await store.putMpOrder({ ...pendingCheckout, status: "FAILED" }).catch(() => {});
    console.error("mp: erro ao criar preferencia", { status: res.status, msg: res.data?.message });
    return fail(502, "MP_ERROR", "Não foi possível abrir o checkout do Mercado Pago agora.");
  }
  await store.putMpOrder({
    ...pendingCheckout, preferenceId: String(res.data.id || ""), checkoutUrl: res.data.init_point
  });
  return json(200, {
    ok: true, orderId, method: "checkout", productId: plan.productId, title: plan.title, amount: finalAmount,
    ...(discount ? { originalAmount, discountAmount, couponCode: discount.code } : {}),
    checkoutUrl: res.data.init_point, preferenceId: res.data.id || ""
  });
}

async function routeMpCreate(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  return createMpOrderForUser(r.user, body, event, now, { fromWeb: false, did: r.s.did });
}

const mpStatusRank = (s) => ({ approved: 3, pending: 2, in_process: 2, authorized: 2, rejected: 1, cancelled: 1 }[String(s || "").toLowerCase()] || 0);

async function reconcileMpOrderForUser(user, rawOrderId, now = Date.now()) {
  const orderId = cleanId(rawOrderId);
  let order = orderId ? await store.getMpOrder(orderId) : null;
  if (!order || order.sub !== user.sub) return { err: fail(404, "ORDER_NOT_FOUND", "Pedido não encontrado") };

  if (order.status === "PENDING" && String(env.MERCADOPAGO_ACCESS_TOKEN || "").trim()) {
    if (order.mpPaymentId) {
      await reconcileMpPaymentById(order.mpPaymentId, now);
    } else {
      const search = await mpFetch(`/v1/payments/search?external_reference=${encodeURIComponent(order.id)}&sort=date_created&criteria=desc&limit=5`);
      const list = Array.isArray(search.data?.results) ? [...search.data.results] : [];
      if (list.length) {
        list.sort((a, b) => mpStatusRank(b.status) - mpStatusRank(a.status));
        await reconcileMpPayment(list[0], now);
      }
    }
    order = (await store.getMpOrder(order.id)) || order;
  }

  const orderStatus = order.status === "PENDING" && order.expiresAt && order.expiresAt < now ? "EXPIRED" : order.status;
  const freshUser = (await store.getUser(user.sub)) || user;
  return { order, orderStatus, freshUser };
}

async function routeMpStatus(body, now = Date.now()) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const res = await reconcileMpOrderForUser(r.user, body?.orderId, now);
  if (res.err) return res.err;
  const ch = normalizeChannel(body?.channel || body?.dist, res.freshUser.lastChannel || res.freshUser.lastDist);
  return json(200, {
    ...(await statusPayload(res.freshUser, r.s.did, body?.appVersion, priv, ch)),
    orderId: res.order.id,
    orderStatus: res.orderStatus
  });
}

async function routeMpWebhook(body, event, now = Date.now()) {
  const headers = Object.fromEntries(Object.entries(event?.headers || {}).map(([k, v]) => [k.toLowerCase(), v]));
  const qp = event?.queryStringParameters || {};
  const secret = String(env.MERCADOPAGO_WEBHOOK_SECRET || "").trim();
  const hasRealSecret = !!secret && !secret.startsWith("change_me");
  // Fail-closed em producao (Lambda): nunca aceita webhook sem segredo valido configurado
  if (env.AWS_LAMBDA_FUNCTION_NAME && !hasRealSecret) {
    return fail(503, "MP_WEBHOOK_NOT_READY", "Webhook do Mercado Pago sem segredo configurado");
  }
  if (hasRealSecret) {
    const sigHeader = String(headers["x-signature"] || "");
    const parts = Object.fromEntries(sigHeader.split(",").map((s) => s.trim().split("=", 2)));
    const ts = parts.ts || "";
    const v1 = (parts.v1 || "").toLowerCase();
    const dataId = qp["data.id"] || qp.id || body?.data?.id || body?.id || "";
    const reqId = headers["x-request-id"] || "";
    if (!ts || !v1) return fail(403, "FORBIDDEN", "Assinatura ausente");
    const tsNum = Number(ts);
    const tsMs = tsNum < 1e12 ? tsNum * 1000 : tsNum;
    if (!Number.isFinite(tsMs) || Math.abs(now - tsMs) > 10 * 60_000) {
      return fail(403, "FORBIDDEN", "Assinatura expirada");
    }
    const manifest = `${dataId ? `id:${String(dataId).toLowerCase()};` : ""}${reqId ? `request-id:${reqId};` : ""}ts:${ts};`;
    const expected = crypto.createHmac("sha256", secret).update(manifest).digest("hex");
    const gotBuf = Buffer.from(v1, "utf8");
    const wantBuf = Buffer.from(expected, "utf8");
    if (gotBuf.length !== wantBuf.length || !crypto.timingSafeEqual(gotBuf, wantBuf)) {
      return fail(403, "FORBIDDEN", "Assinatura inválida");
    }
  }

  let topic = String(body?.type || body?.topic || body?.action || qp.type || qp.topic || "").toLowerCase();
  if (topic.startsWith("payment")) topic = "payment";
  const paymentId = body?.data?.id ?? qp["data.id"] ?? (topic === "payment" ? (body?.id ?? qp.id) : "");
  if (topic !== "payment" || !/^\d{1,20}$/.test(String(paymentId || ""))) {
    return json(200, { ok: true, ignored: true });
  }
  const res = await reconcileMpPaymentById(String(paymentId), now);
  if (res.transient) return fail(503, "MP_RETRY", "Falha temporária ao consultar Mercado Pago");
  return json(200, { ok: true, status: res.status || (res.ignored ? "ignored" : res.error || "ok") });
}

async function routeTraffic(body, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const st = computeStatus(r.user, now);
  if (st.status !== "trial" && st.status !== "active") return fail(402, "NO_PLAN", "Plano vencido");
  const p = (v) => (Array.isArray(v) && v.length === 2 && v.every(Number.isFinite) ? v : null);
  const driver = p(body?.driver), pickup = p(body?.pickup), dropoff = p(body?.dropoff); // [lat, lng]
  if (!driver || !pickup || !dropoff) return fail(400, "BAD_REQUEST", "Coordenadas incompletas");
  const routesKey = String(env.AWS_ROUTES_KEY || "").trim();
  if (!routesKey && env.AWS_LAMBDA_FUNCTION_NAME) return fail(503, "TRAFFIC_UNAVAILABLE", "Trânsito temporariamente indisponível");
  const day = new Date(now - 3 * 3_600_000).toISOString().slice(0, 10);
  const cfg = await store.getAppConfig();
  const limit = planLimits(cfg, st.plan).trafficDailyLimit;
  const globalCap = Number(cfg?.globalTrafficDailyCap) || Number(env.GLOBAL_TRAFFIC_DAILY_CAP) || 10_000;
  // Reserva atomica de cota antes de chamar a AWS (evita corrida TOCTOU e explosao de custo)
  const reserved = await store.reserveTrafficQuota(r.user.sub, day, limit);
  if (!reserved.ok) return fail(429, "QUOTA", "Limite diário de consultas de trânsito atingido");
  const gCap = await store.reserveGlobalCap("traffic", day, globalCap);
  if (!gCap.ok) return fail(503, "TRAFFIC_UNAVAILABLE", "Trânsito temporariamente indisponível");
  // 21/11: sempre "Car". O "Scooter" da AWS e scooter de 50 cc: foge da Av. Brasil/Linhas e anda devagar
  // (+15 min nas corridas longas). Teste com 110 corridas: o carro bate com a 99 (moto anda na via expressa).
  const mode = "Car";
  const ll = (x) => [x[1], x[0]];
  const resp = await fetch(`https://routes.geo.sa-east-1.amazonaws.com/v2/routes?key=${encodeURIComponent(routesKey)}`, {
    method: "POST", signal: AbortSignal.timeout(1400), headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      Origin: ll(driver),
      Destination: ll(dropoff),
      Waypoints: [{ Position: ll(pickup) }],
      TravelMode: mode,
      DepartNow: true,
      LegGeometryFormat: "Simple",
      LegAdditionalFeatures: ["Summary"]
    })
  }).catch(() => null);
  if (!resp || !resp.ok) return fail(502, "TRAFFIC_UNAVAILABLE", "Trânsito indisponível");
  const data = await resp.json();
  const summary = data?.Routes?.[0]?.Summary;
  if (!summary) return fail(502, "TRAFFIC_UNAVAILABLE", "Trânsito indisponível");
  const used = reserved.n;
  const rawLegs = data.Routes[0].Legs || [];
  const legs = rawLegs.map((l) => l?.VehicleLegDetails?.Summary?.Overview?.Distance).filter(Number.isFinite);
  const sampleLegPath = (leg, maxPts = 36) => {
    const ls = leg?.Geometry?.LineString;
    if (!Array.isArray(ls) || ls.length < 2) return [];
    const out = [];
    const step = ls.length <= maxPts ? 1 : (ls.length - 1) / (maxPts - 1);
    for (let i = 0; i < Math.min(ls.length, maxPts); i++) {
      const idx = i === maxPts - 1 ? ls.length - 1 : Math.round(i * step);
      const pt = ls[idx];
      if (Array.isArray(pt) && pt.length >= 2 && Number.isFinite(pt[0]) && Number.isFinite(pt[1])) {
        out.push([Math.round(pt[1] * 1e5) / 1e5, Math.round(pt[0] * 1e5) / 1e5]);
      }
    }
    return out;
  };
  return json(200, {
    ok: true, minutes: summary.Duration / 60, meters: summary.Distance, mode, used, limit,
    pickupMeters: legs.length === 2 ? legs[0] : null,
    rideMeters: legs.length === 2 ? legs[1] : null,
    pickupPath: rawLegs.length === 2 ? sampleLegPath(rawLegs[0]) : [],
    ridePath: rawLegs.length === 2 ? sampleLegPath(rawLegs[1]) : []
  });
}

// Normaliza "BRT Penha, ..." -> "Estação Penha BRT, ..." para o Places v2 /v2/search-text achar a estacao (Bus Stop) em vez do bairro
export function buildPoiSearchQuery(q) {
  const m = q.match(/^\s*brt\s+([^,]+)(.*)$/i);
  if (!m) return q;
  const name = m[1].trim();
  const rest = m[2] || "";
  if (!name || /^(estacao|estação|terminal|parada)\b/i.test(name)) return q;
  return `Estação ${name} BRT${rest}`;
}

// ---------------------------------------------------------------- busca de endereco (reserva do mapa do celular)
// Ordem: 1) base aberta IBGE CNEFE 2022 (custo zero e nao conta na cota, so para ruas);
// 2) se geocodeIntendedUse === "Storage": cache compartilhado (DynamoDB, nao conta na cota);
// 3) Amazon Location Places v2 (padrao "SingleUse" = US$ 0,50/1k, 8x mais barato; "Storage" opcional para escala).
async function routeGeocode(body, now = Date.now()) {
  const startedAt = Date.now();
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const st = computeStatus(r.user, now);
  if (st.status !== "trial" && st.status !== "active") return fail(402, "NO_PLAN", "Plano vencido");
  const q = String(body?.q || "").replace(/\s+/g, " ").trim().slice(0, 200);
  if (q.length < 4) return fail(400, "BAD_REQUEST", "Endereço vazio");
  const mode = body?.mode === "poi" ? "poi" : "address";
  const near = Array.isArray(body?.near) && body.near.length === 2 && body.near.every(Number.isFinite) ? body.near : null; // [lat, lng]
  const day = new Date(now - 3 * 3_600_000).toISOString().slice(0, 10);
  const cfg = await store.getAppConfig();
  const limit = planLimits(cfg, st.plan).geocodeDailyLimit;
  const intendedUse = (cfg.geocodeIntendedUse === "Storage" || (!cfg.geocodeIntendedUse && env.GEOCODE_INTENDED_USE === "Storage")) ? "Storage" : "SingleUse";
  const useCache = intendedUse === "Storage";

  // Chave de cache normalizada (usada apenas quando intendedUse === "Storage", conforme termos AWS 82.4)
  const nearGrid = near ? `${(Math.floor(near[0] * 20) / 20).toFixed(2)},${(Math.floor(near[1] * 20) / 20).toFixed(2)}` : "none";
  const cachePrefix = mode === "poi" ? "poi|" : "";
  const cacheKey = crypto.createHash("sha256").update(`${cachePrefix}${normalizeGeoQuery(q)}|${nearGrid}`).digest("hex").slice(0, 32);

  // 1) Cache no servidor (somente modo Storage): nao conta no limite diario
  if (useCache) {
    const cached = await store.getGeoCache(cacheKey).catch(() => null);
    if (cached && Array.isArray(cached.results)) {
      const used = await store.getGeoQuota(r.user.sub, day).catch(() => 0);
      return json(200, { ok: true, results: cached.results, cached: true, source: cached.source || "cache", used, limit });
    }
  }

  // 2a) Micro-base aberta de POIs do OpenStreetMap (estacoes BRT/Trem/Metro, passarelas, UPAs, hospitais, shoppings): custo R$ 0
  const osmPoi = mode === "poi" ? lookupOsmPoi(q, near) : { hits: [], strong: false };
  if (osmPoi.strong && osmPoi.hits.length) {
    const used = await store.getGeoQuota(r.user.sub, day).catch(() => 0);
    return json(200, { ok: true, results: osmPoi.hits, cached: false, source: "osm-poi", used, limit });
  }

  // 2b) Base oficial do IBGE (CNEFE 2022, NV_GEO_COORD 1 e 2, Rio e Duque de Caxias): so para ruas (nao tem POIs)
  const cnefe = mode === "poi" ? { hits: [], strong: false } : await lookupCnefe(q, near).catch(() => ({ hits: [], strong: false }));
  if (cnefe.strong && cnefe.hits.length) {
    const used = await store.getGeoQuota(r.user.sub, day).catch(() => 0);
    return json(200, { ok: true, results: cnefe.hits, cached: false, source: "cnefe", used, limit });
  }

  // Orcamento de tempo: o app espera ate 3,0 s — CNEFE tem teto curto (650 ms no S3) para sempre sobrar folga
  // real para o fallback da AWS Places v2, mesmo em cold start da Lambda!
  const elapsedMs = Date.now() - startedAt;
  const routesKey = String(env.AWS_ROUTES_KEY || "").trim();
  if ((env.AWS_LAMBDA_FUNCTION_NAME && !routesKey) || elapsedMs > 2200) {
    if (osmPoi.hits.length) return json(200, { ok: true, results: osmPoi.hits, cached: false, source: "osm-poi", used: 0, limit });
    if (cnefe.hits.length) return json(200, { ok: true, results: cnefe.hits, cached: false, source: "cnefe", used: 0, limit });
    return fail(503, "GEOCODE_UNAVAILABLE", "Busca de endereço indisponível");
  }

  // 3) Reserva da AWS (Amazon Location Places v2): conta no limite diario do plano + circuit breaker global
  const reserved = await store.reserveGeoQuota(r.user.sub, day, limit);
  if (!reserved.ok) {
    if (osmPoi.hits.length) return json(200, { ok: true, results: osmPoi.hits, cached: false, source: "osm-poi", used: limit, limit });
    if (cnefe.hits.length) return json(200, { ok: true, results: cnefe.hits, cached: false, source: "cnefe", used: limit, limit });
    return fail(429, "QUOTA", "Limite diário de buscas de endereço atingido");
  }
  const globalGeoCap = Number(cfg?.globalGeocodeDailyCap) || Number(env.GLOBAL_GEOCODE_DAILY_CAP) || 15_000;
  const gCap = await store.reserveGlobalCap("geocode", day, globalGeoCap);
  if (!gCap.ok) {
    if (osmPoi.hits.length) return json(200, { ok: true, results: osmPoi.hits, cached: false, source: "osm-poi", used: reserved.n, limit });
    if (cnefe.hits.length) return json(200, { ok: true, results: cnefe.hits, cached: false, source: "cnefe", used: reserved.n, limit });
    return fail(503, "GEOCODE_UNAVAILABLE", "Busca de endereço temporariamente indisponível");
  }
  const used = reserved.n;
  const awsQuery = mode === "poi" ? buildPoiSearchQuery(q) : q;
  const endpoint = mode === "poi" ? "search-text" : "geocode";
  const payload = { QueryText: awsQuery, MaxResults: mode === "poi" ? 5 : 3, Filter: { IncludeCountries: ["BRA"] }, Language: "pt", IntendedUse: intendedUse };
  if (near) payload.BiasPosition = [near[1], near[0]];
  const remainingTimeout = Math.max(700, Math.min(1800, 2650 - elapsedMs));
  const resp = await fetch(`https://places.geo.sa-east-1.amazonaws.com/v2/${endpoint}?key=${encodeURIComponent(routesKey)}`, {
    method: "POST", signal: AbortSignal.timeout(remainingTimeout), headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload)
  }).catch(() => null);
  if (!resp || !resp.ok) {
    if (osmPoi.hits.length) return json(200, { ok: true, results: osmPoi.hits, cached: false, source: "osm-poi", used, limit });
    if (cnefe.hits.length) return json(200, { ok: true, results: cnefe.hits, cached: false, source: "cnefe", used, limit });
    return fail(502, "GEOCODE_UNAVAILABLE", "Busca de endereço indisponível");
  }
  const data = await resp.json().catch(() => null);
  let results = (data?.ResultItems || [])
    .filter((it) => Array.isArray(it?.Position) && it.Position.length === 2)
    .map((it) => {
      const a = it.Address || {};
      return {
        lat: it.Position[1], lng: it.Position[0], type: it.PlaceType || null,
        title: it.Title || null,
        street: a.Street || null, number: a.AddressNumber || null,
        district: a.District || null, subDistrict: a.SubDistrict || null,
        locality: a.Locality || null, region: a.Region?.Code || a.Region?.Name || null,
        score: it.MatchScores?.Overall ?? null,
        // Rua achada sem numero: caixa [oeste, sul, leste, norte] que a rua inteira ocupa ("rua curta dentro da zona")
        bbox: it.PlaceType === "Street" && Array.isArray(it.MapView) && it.MapView.length === 4 && it.MapView.every(Number.isFinite) ? it.MapView : null
      };
    });
  // Junta o que o IBGE / OSM achou (sem repetir o mesmo ponto): para OSM so junta quando o nome bateu forte
  // (evita contaminar resposta limpa da AWS com candidatos genericos de nome fraco do OSM).
  // Se a busca pediu Passarela N e a AWS nao trouxe nenhuma "Passarela" (ex.: Passarela 11 -> Travessa Ramos 11),
  // promove o hit exato da passarela do OSM para o topo!
  const extraLocal = mode === "poi" ? (osmPoi.nameStrong ? osmPoi.hits : []) : cnefe.hits;
  if (extraLocal.length) {
    const promotePassarela = mode === "poi" && osmPoi.wantPassarela && !results.some((x) => /passarela/i.test(String(x.title || "")));
    const seen = new Set(results.map((x) => `${x.lat.toFixed(4)},${x.lng.toFixed(4)}`));
    const fresh = extraLocal.filter((h) => !seen.has(`${h.lat.toFixed(4)},${h.lng.toFixed(4)}`));
    if (promotePassarela) results = [...fresh, ...results];
    else results.push(...fresh);
  }
  // So grava no cache compartilhado quando IntendedUse === "Storage" (termos AWS 82.4)
  const src = mode === "poi" ? "aws-poi" : "aws";
  if (useCache) {
    await store.putGeoCache(cacheKey, results, src, results.length ? 60 : 7).catch(() => {});
  }
  return json(200, { ok: true, results, cached: false, source: src, used, limit });
}

// ---------------------------------------------------------------- pacote de voz offline (Teste gratis 7 dias + Plano Profissional)
const VOICE_MODEL_S3_KEY = "models/vosk-model-small-pt-0.3.zip";
const VOICE_MODEL_SHA256 = "6e1ce909032e1afa7a88e68a3d628ecafff302bdf195befab308826c395e93b7";
const VOICE_MODEL_SIZE_BYTES = 32449704;

async function routeVoiceModel(body, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const st = computeStatus(r.user, now);
  const admin = adminEmails().includes(String(r.user.email || "").toLowerCase());
  const allowed = admin || st.status === "trial" || (st.status === "active" && isProPlan(st.plan));
  if (!allowed) {
    return fail(403, "PRO_ONLY", "Comando por voz é exclusivo do plano Profissional (R$ 29,90/mês) após o teste grátis.");
  }
  const url = presign("GET", VOICE_MODEL_S3_KEY, 3600, new Date(now), process.env);
  if (!url) return fail(503, "VOICE_UNAVAILABLE", "Pacote de voz indisponível no momento.");
  return json(200, {
    ok: true,
    version: "vosk-pt-0.3",
    url,
    sha256: VOICE_MODEL_SHA256,
    sizeBytes: VOICE_MODEL_SIZE_BYTES
  });
}

// ---------------------------------------------------------------- organizacao hibrida de OCR (Amazon Nova Micro / Bedrock)
// Chamada SOMENTE quando o parser local detecta texto baguncado, sem numero ou com vazamento de mapa.
// Cache compartilhado (memoria + DynamoDB) evita custo repetido; a IA nunca decide aceitar/recusar.
async function routeAiParse(body, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const st = computeStatus(r.user, now);
  if (st.status !== "trial" && st.status !== "active") return fail(402, "NO_PLAN", "Plano vencido");
  const lines = Array.isArray(body?.lines) ? body.lines : [];
  if (lines.length === 0) return fail(400, "BAD_REQUEST", "Linhas de OCR ausentes");
  const appSource = String(body?.app || "99").toUpperCase().slice(0, 12);
  const hintCity = String(body?.hintCity || "Rio de Janeiro").slice(0, 60);
  const day = new Date(now - 3 * 3_600_000).toISOString().slice(0, 10);
  const cfg = await store.getAppConfig();
  const limit = planLimits(cfg, st.plan).aiParseDailyLimit;
  const globalAiCap = Number(cfg?.globalAiParseDailyCap) || Number(env.GLOBAL_AI_PARSE_DAILY_CAP) || 50_000;

  // Tenta cache antes de descontar cota
  const cachedTry = await parseOfferLinesWithAi({
    lines,
    appSource,
    hintCity,
    store,
    invoker: async () => null
  }).catch(() => null);
  if (cachedTry?.ok && cachedTry.cached) {
    const used = await store.getAiQuota(r.user.sub, day).catch(() => 0);
    return json(200, { ...cachedTry, used, limit });
  }

  const reserved = await store.reserveAiQuota(r.user.sub, day, limit);
  if (!reserved.ok) return fail(429, "QUOTA", "Limite diário de organização inteligente atingido");
  const gCap = await store.reserveGlobalCap("ai_parse", day, globalAiCap);
  if (!gCap.ok) return fail(503, "AI_UNAVAILABLE", "Organizador inteligente temporariamente indisponível");

  try {
    const res = await parseOfferLinesWithAi({ lines, appSource, hintCity, store, timeoutMs: AI_PARSE_TIMEOUT_MS });
    if (!res.ok) return fail(502, "AI_PARSE_FAILED", "Não foi possível organizar o texto agora");
    console.log(`[AI-RESCUE] app=${appSource} model=${res.model} ms=${res.latencyMs} in=${res.inputTokens} out=${res.outputTokens} cached=${res.cached}`);
    return json(200, { ...res, used: reserved.n, limit });
  } catch (e) {
    console.error("[AI-RESCUE] erro bedrock:", e?.message || e);
    return fail(502, "AI_UNAVAILABLE", "Organizador inteligente indisponível");
  }
}

// ---------------------------------------------------------------- copia na conta (zonas, ganhos, registros)
const SYNC_KINDS = ["zones", "earnings", "log"];

export function syncKey(sub, kind, name, now = Date.now()) {
  if (kind === "log") {
    const stamp = new Date(now - 3 * 3_600_000).toISOString().slice(0, 19).replace(/[-:]/g, "").replace("T", "_");
    return `logs/${sub}/${stamp}-${cleanId(name) || "log"}.txt.gz`;
  }
  return `users/${sub}/backup/${kind === "zones" ? "zones.json.gz" : "earnings.db.gz"}`;
}

async function routeSyncUpload(body, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const st = computeStatus(r.user, now);
  if (st.status !== "trial" && st.status !== "active") return fail(402, "NO_PLAN", "Plano vencido");
  const kind = String(body?.kind || "");
  if (!SYNC_KINDS.includes(kind)) return fail(400, "BAD_REQUEST", "Tipo inválido");
  const hasSize = body?.size !== undefined && body?.size !== null && body?.size !== "";
  const declaredSize = hasSize ? Number(body.size) : 0;
  if (hasSize && (!Number.isInteger(declaredSize) || declaredSize <= 0)) {
    return fail(400, "BAD_REQUEST", "Tamanho de arquivo inválido");
  }
  if (declaredSize > MAX_SYNC_BYTES) return fail(413, "FILE_TOO_LARGE", "Arquivo maior que o limite de 20 MB");
  const day = new Date(now - 3 * 3_600_000).toISOString().slice(0, 10);
  const dailyLimit = kind === "log" ? 25 : 40;
  const uploads = await store.countFailure(`sync_${kind}:${r.user.sub}:${day}`);
  if (uploads > dailyLimit) return fail(429, "TOO_MANY", "Limite diário de envio atingido");
  const key = syncKey(r.user.sub, kind, body?.name);
  // Quando o app envia `size`, assina Content-Length no link S3 (S3 recusa qualquer PUT de tamanho diferente)
  const extraHeaders = declaredSize > 0 ? { "content-length": String(declaredSize) } : {};
  const url = presign("PUT", key, 900, new Date(now), process.env, "", {}, extraHeaders);
  if (!url) return fail(503, "FILES_NOT_READY", "Armazenamento indisponível");
  return json(200, { ok: true, url, key, signedContentLength: declaredSize > 0 });
}

async function routeSyncDone(body, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const kind = String(body?.kind || "");
  const key = String(body?.key || "");
  const own = key.startsWith(`users/${r.user.sub}/`) || (kind === "log" && key.startsWith(`logs/${r.user.sub}/`));
  if (!SYNC_KINDS.includes(kind) || !own || key.includes("..")) return fail(400, "BAD_REQUEST", "Arquivo inválido");
  const head = await headObject(key);
  if (!head) return fail(404, "NOT_FOUND", "Arquivo não chegou");
  if (head.size > MAX_SYNC_BYTES) {
    await deleteObject(key);
    return fail(413, "FILE_TOO_LARGE", "Arquivo maior que o limite de 20 MB");
  }
  const meta = String(body?.meta || "").slice(0, 200);
  if (kind === "log") await store.addLogFile(r.user.sub, { at: now, key, size: head.size, name: cleanId(body?.name), meta });
  else await store.putBackup(r.user.sub, kind, { key, at: now, size: head.size, meta, appVersion: Number(body?.appVersion) || 0 });
  return json(200, { ok: true, at: now });
}

async function routeSyncInfo(body) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const list = await store.listBackups(r.user.sub);
  const out = {};
  for (const b of list) out[b.kind] = { at: b.at, size: b.size, meta: b.meta || "", url: presign("GET", b.key, 900, new Date(), process.env, `${b.kind}.gz`) };
  return json(200, { ok: true, backups: out });
}

// ---------------------------------------------------------------- administracao
const adminEmails = () => (env.ADMIN_EMAILS || "").split(",").map((s) => s.trim().toLowerCase()).filter(Boolean);

async function checkAdmin(event, now = Date.now()) {
  const h = webHeaders(event);
  const rawTok = String(h["x-admin-token"] || "");
  if (rawTok) {
    const ip = reqIpKey(event);
    if (ip && await tooManyFailures("admtokip:" + ip, now, 10)) {
      return { ok: false, rateLimited: true };
    }
    const got = Buffer.from(rawTok);
    const want = Buffer.from(String(env.ADMIN_TOKEN || ""));
    if (want.length >= 24 && got.length === want.length && crypto.timingSafeEqual(got, want)) {
      return { ok: true, who: "senha mestra" };
    }
    if (ip) await store.countFailure(failKey("admtokip:" + ip, now));
    return { ok: false };
  }
  const s = verifyToken(String(h["x-admin-session"] || ""), keys().pub, "adm", now);
  if (!s || !adminEmails().includes(s.email)) return { ok: false };
  // Se a sessao inclui sv, valida contra sessionVersion atual do usuario (revogacao imediata)
  if (s.sub) {
    const u = await store.getUser(s.sub);
    if (!u || u.deleted || u.blocked || (s.sv || 0) !== (u.sessionVersion || 0)) return { ok: false };
  }
  return { ok: true, who: `${s.email}${s.did ? " (app)" : ""}` };
}

/** Painel: entra com e-mail e senha de uma conta do app que esteja na lista ADMIN_EMAILS. */
async function routeAdminLogin(body, event, now = Date.now()) {
  const email = cleanEmail(body?.email);
  const ip = reqIpKey(event);
  if (ip && await tooManyFailures("adminip:" + ip, now, 15)) return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora.");
  if (!adminEmails().includes(email)) {
    if (ip) await store.countFailure(failKey("adminip:" + ip, now));
    return fail(401, "ADMIN_ONLY", "E-mail ou senha incorretos");
  }
  if (await tooManyFailures("admin:" + email, now)) return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora.");
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  // Admin SEMPRE exige e-mail verificado (evita squatting quando requireEmailVerify esta desligado)
  const unverifiedBlock = user?.emailVerified === false;
  if (!user || user.deleted || user.blocked || user.pending || unverifiedBlock || !user.passwordHash || !checkPassword(body?.password, user.passwordHash)) {
    await store.countFailure(failKey("admin:" + email, now));
    if (ip) await store.countFailure(failKey("adminip:" + ip, now));
    return fail(401, "ADMIN_ONLY", "E-mail ou senha incorretos");
  }
  const { priv } = keys();
  const session = await signTokenAsync({ typ: "adm", email, sub: user.sub, sv: user.sessionVersion || 0, iat: now, exp: now + ADMIN_SESSION_TTL }, priv);
  const webSession = await issueWebSession(user, priv, now);
  return json(200, { ok: true, session, webSession, email });
}

const safeUser = (u) => { const { passwordHash, lastPurchaseToken, ...rest } = u; return { ...rest, hasPassword: !!passwordHash }; };

const ADMIN_READ_ONLY = new Set([
  "/admin/api/overview", "/admin/api/users", "/admin/api/user-detail", "/admin/api/user-files",
  "/admin/api/logs", "/admin/api/audit", "/admin/api/coupon-uses", "/admin/api/referrals",
  "/admin/api/push/history"
]);

async function routeAdmin(path, body, who = "admin", method = "POST", opts = {}) {
  const isRead = method === "GET" || ADMIN_READ_ONLY.has(path);
  if (!isRead) {
    const { password, sendReset, ...safe } = body || {};
    await store.log("ADMIN", path.replace("/admin/api/", ""), { who, ...safe });
  }
  return routeAdminInner(path, body, who, method, opts);
}

async function routeAdminInner(path, body, who = "admin", method = "POST", opts = {}) {
  const now = Date.now();
  switch (path) {
    case "/admin/api/overview": {
      const [allUsers, devices, coupons, cfg, rawVersions, codes, loginCodes, leads] = await Promise.all([
        store.listUsers(),
        store.listDevices(),
        store.listCoupons(),
        store.getAppConfig(),
        store.listVersions(),
        store.listCodes(),
        store.listLoginCodes(),
        store.listLeads()
      ]);
      const rows = allUsers.filter((u) => !u.deleted).map((u) => ({ ...safeUser(u), ...computeStatus(u, now) }));
      const count = (s) => rows.filter((x) => x.status === s).length;
      const price = pricing(cfg);
      const dayKey = (t) => new Date(t - 3 * 3_600_000).toISOString().slice(0, 10);
      const signups = {};
      for (let i = 13; i >= 0; i--) signups[dayKey(now - i * DAY)] = 0;
      rows.forEach((u) => { const k = u.createdAt && dayKey(u.createdAt); if (k in signups) signups[k]++; });
      // Serie diaria real dos ultimos 30 dias (fuso America/Sao_Paulo -03:00)
      const dailyMap = new Map();
      for (let i = 29; i >= 0; i--) {
        const dStr = dayKey(now - i * DAY);
        const [, mm, dd] = dStr.split("-");
        dailyMap.set(dStr, { date: dStr, label: `${dd}/${mm}`, newUsers: 0, activeUsers: 0, newDevices: 0 });
      }
      rows.forEach((u) => {
        const ck = u.createdAt && dayKey(u.createdAt);
        if (ck && dailyMap.has(ck)) dailyMap.get(ck).newUsers++;
        const lk = u.lastSeenAt && dayKey(u.lastSeenAt);
        if (lk && dailyMap.has(lk)) dailyMap.get(lk).activeUsers++;
      });
      devices.forEach((d) => {
        const fk = d.firstSeen && dayKey(d.firstSeen);
        if (fk && dailyMap.has(fk)) dailyMap.get(fk).newDevices++;
      });
      const dailySeries = Array.from(dailyMap.values());
      const versions = {};
      const flavorCounts = {};
      rows.forEach((u) => {
        if (u.lastAppVersion) versions[u.lastAppVersion] = (versions[u.lastAppVersion] || 0) + 1;
        const chVal = u.lastChannel || u.lastDist;
        const fl = chVal ? String(chVal).toLowerCase() : "desconhecido";
        flavorCounts[fl] = (flavorCounts[fl] || 0) + 1;
      });
      const totalUsers = rows.length;
      const versionEntries = Object.entries(versions)
        .sort((a, b) => b[1] - a[1] || String(b[0]).localeCompare(String(a[0])))
        .map(([version, cnt]) => ({
          version,
          count: cnt,
          pct: totalUsers > 0 ? Math.round((cnt / totalUsers) * 1000) / 10 : 0
        }));
      const unknownVersionCount = rows.filter((u) => !u.lastAppVersion).length;
      if (unknownVersionCount > 0) {
        versionEntries.push({
          version: "Sem versão",
          count: unknownVersionCount,
          pct: totalUsers > 0 ? Math.round((unknownVersionCount / totalUsers) * 1000) / 10 : 0
        });
      }
      const flavorEntries = Object.entries(flavorCounts)
        .sort((a, b) => b[1] - a[1])
        .map(([flavor, cnt]) => ({
          flavor,
          count: cnt,
          pct: totalUsers > 0 ? Math.round((cnt / totalUsers) * 1000) / 10 : 0
        }));
      const modelCounts = {};
      devices.forEach((d) => {
        const m = String(d.model || "").trim();
        if (m) modelCounts[m] = (modelCounts[m] || 0) + 1;
      });
      const deviceModels = Object.entries(modelCounts)
        .sort((a, b) => b[1] - a[1])
        .slice(0, 8)
        .map(([model, cnt]) => ({ model, count: cnt }));
      // MRR real: somente assinantes pagos (exclui vitalicio, cupom, cortesia, teste)
      const paying = rows.filter((u) => u.status === "active" && u.plan && !["vitalicio", "cupom", "cortesia", "teste"].includes(u.plan));
      const today = dayKey(now);
      const usageDate = (typeof body?.usageDate === "string" && isValidUsageDate(body.usageDate)) ? body.usageDate : today;
      const [rawTraffic, usageRecords] = await Promise.all([
        store.listQuotas(today),
        store.listUsageForDay(usageDate)
      ]);
      const traffic = rawTraffic.map((q) => ({ sub: q.sub, n: q.n, email: rows.find((u) => u.sub === q.sub)?.email || q.sub }));
      const usageSummary = aggregateUsageSummary(usageRecords, rows, usageDate, now);
      const trialsEndedOrConverted = rows.filter((u) => u.trialUsed).length;
      const conversionRate = trialsEndedOrConverted > 0 ? Math.round((paying.length / trialsEndedOrConverted) * 1000) / 10 : 0;
      const recentInstalls = [...rows]
        .sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0))
        .slice(0, 8)
        .map((u) => ({
          sub: u.sub,
          name: [u.firstName, u.lastName].filter(Boolean).join(" ").trim() || u.email || u.sub,
          email: u.email || "",
          status: u.status,
          plan: u.plan || null,
          appVersion: u.lastAppVersion || null,
          dist: u.lastChannel || u.lastDist || null,
          channel: u.lastChannel || u.lastDist || null,
          createdAt: u.createdAt || null,
          lastSeenAt: u.lastSeenAt || null,
          trialDaysLeft: u.status === "trial" && u.until ? Math.max(0, Math.ceil((u.until - now) / DAY)) : null,
          lifetime: !!u.lifetime,
          pending: !!u.pending,
          blocked: !!u.blocked
        }));
      const sortedUsers = rows.sort((a, b) => (b.lastSeenAt || b.createdAt || 0) - (a.lastSeenAt || a.createdAt || 0));
      const userCap = Math.min(Math.max(50, Number(body?.limit) || 500), 2000);
      const devCap = Math.min(Math.max(50, Number(body?.deviceLimit) || 500), 2000);
      const leadCap = Math.min(Math.max(50, Number(body?.leadLimit) || 300), 1000);
      const pendingCount = count("none");
      return json(200, {
        ok: true,
        totals: { users: rows.length, active: count("active"), trial: count("trial"), expired: count("expired"), blocked: count("blocked"), pending: pendingCount },
        stats: {
          seen24h: rows.filter((u) => (u.lastSeenAt || 0) > now - DAY).length,
          seen7d: rows.filter((u) => (u.lastSeenAt || 0) > now - 7 * DAY).length,
          seen30d: rows.filter((u) => (u.lastSeenAt || 0) > now - 30 * DAY).length,
          newToday: rows.filter((u) => (u.createdAt || 0) > now - DAY).length,
          new7d: rows.filter((u) => (u.createdAt || 0) > now - 7 * DAY).length,
          new30d: rows.filter((u) => (u.createdAt || 0) > now - 30 * DAY).length,
          trialsEnding3d: rows.filter((u) => u.status === "trial" && u.until && u.until < now + 3 * DAY).length,
          expiredTrials: rows.filter((u) => u.status === "expired" && u.trialUsed).length,
          paying: paying.length,
          paidActive: paying.length,
          lifetime: rows.filter((u) => u.lifetime).length,
          conversionRate,
          trialToPaidRate: conversionRate,
          devicesTotal: devices.length,
          devicesNew7d: devices.filter((d) => (d.firstSeen || 0) > now - 7 * DAY).length,
          devicesActive24h: devices.filter((d) => (d.lastSeen || 0) > now - DAY).length,
          leadsTotal: leads.length,
          leadsNew: leads.filter((l) => l.status === "novo").length,
          mrr: Math.round(paying.reduce((s, u) => s + (
            (u.plan === "plano_pro" || u.plan === "plano_profissional") ? price.proMonthly
              : u.plan === "plano_trimestral" ? price.quarterlyMonthly
                : u.plan === "plano_diario" ? price.daily
                  : u.plan === "plano_anual" ? (Number(cfg?.priceYearly) > 0 ? Number(cfg.priceYearly) : 299) / 12
                    : price.monthly
          ), 0) * 100) / 100,
          signups, versions, trafficToday: traffic.reduce((s, t) => s + t.n, 0), traffic
        },
        metrics: {
          dailySeries,
          versions: versionEntries,
          flavors: flavorEntries,
          deviceModels,
          recentInstalls
        },
        usageSummary,
        users: sortedUsers.slice(0, userCap),
        usersTruncated: sortedUsers.length > userCap,
        devices: devices.slice(0, devCap),
        devicesTruncated: devices.length > devCap,
        coupons, appConfig: cfg, pricing: price,
        leads: leads.slice(0, leadCap),
        leadsTruncated: leads.length > leadCap,
        versions: rawVersions.map((v) => ({ ...v, url: v.uploaded ? apkUrl(v) : "" })),
        codes: codes.filter((c) => c.plain && c.exp > now).map(({ hash, ...c }) => c),
        loginCodes: loginCodes.filter((c) => !c.used && (c.expiresAt || 0) > now)
      });
    }
    case "/admin/api/users": {
      const q = String(body?.q || "").trim().toLowerCase();
      const statusFilter = String(body?.status || "").trim();
      const page = Math.max(1, Number(body?.page) || 1);
      const pageSize = Math.min(Math.max(10, Number(body?.pageSize) || 50), 200);
      let rows = (await store.listUsers()).filter((u) => !u.deleted).map((u) => ({ ...safeUser(u), ...computeStatus(u, now) }));
      if (statusFilter) rows = rows.filter((u) => u.status === statusFilter);
      if (q) rows = rows.filter((u) => (u.email || "").toLowerCase().includes(q) || (u.firstName || "").toLowerCase().includes(q) || (u.lastName || "").toLowerCase().includes(q) || (u.sub || "").toLowerCase().includes(q));
      rows.sort((a, b) => (b.lastSeenAt || b.createdAt || 0) - (a.lastSeenAt || a.createdAt || 0));
      const start = (page - 1) * pageSize;
      return json(200, { ok: true, total: rows.length, page, pageSize, users: rows.slice(start, start + pageSize) });
    }
    case "/admin/api/lead": {
      if (body.create) {
        const name = cleanText(body.name, 60);
        if (!name) return fail(400, "BAD_REQUEST", "Informe o nome do lead");
        const id = "ld-" + crypto.randomBytes(6).toString("hex");
        const lead = {
          id, name, whatsapp: cleanPhone(body.whatsapp), email: cleanEmail(body.email),
          city: cleanText(body.city, 60), vehicle: body.vehicle === "carro" ? "carro" : "moto",
          apps: cleanText(body.apps || "99 e Uber", 40), source: cleanText(body.source || "manual", 30),
          status: LEAD_STATUSES.includes(body.status) ? body.status : "novo",
          note: cleanText(body.note, 500), createdAt: now, updatedAt: now
        };
        await store.putLead(lead);
        return json(200, { ok: true, lead });
      }
      const id = cleanId(body.id);
      if (!id) return fail(400, "BAD_REQUEST", "ID inválido");
      if (body.remove) {
        await store.delLead(id);
        return json(200, { ok: true, removed: true });
      }
      const lead = await store.getLead(id);
      if (!lead) return fail(404, "NOT_FOUND", "Lead não encontrado");
      if (body.status && LEAD_STATUSES.includes(body.status)) lead.status = body.status;
      if (typeof body.note === "string") lead.note = cleanText(body.note, 500);
      lead.updatedAt = now;
      await store.putLead(lead);
      return json(200, { ok: true, lead });
    }
    case "/admin/api/user-detail": {
      const u = await store.getUser(String(body.sub || ""));
      if (!u) return fail(404, "NOT_FOUND", "Usuário não encontrado");
      const devices = (await store.listDevices()).filter((d) => d.lastUser === u.sub || d.trialBy === u.sub || d.did === u.activeDevice);
      const coupons = [];
      for (const c of await store.listCoupons()) if (await store.couponUsedBy(c.code, u.sub)) coupons.push(c.code);
      return json(200, {
        ok: true, user: { ...safeUser(u), ...computeStatus(u, now) }, devices, coupons,
        events: await store.listLogs(u.sub),
        backups: (await store.listBackups(u.sub)).map((b) => ({ ...b, url: presign("GET", b.key, 3600, new Date(), process.env, `${b.kind}.gz`) })),
        logs: (await store.listLogFiles(u.sub, 50)).map((f) => ({ ...f, url: presign("GET", f.key, 3600, new Date(), process.env, `${f.name || "log"}.txt.gz`) }))
      });
    }
    case "/admin/api/user": {
      const u = await store.getUser(body.sub);
      if (!u) return fail(404, "NOT_FOUND", "Usuário não encontrado");
      const prevActiveDevice = u.activeDevice || "";
      const out = {};
      if (typeof body.blocked === "boolean") { u.blocked = body.blocked; u.blockReason = body.reason || ""; }
      if (Number(body.addDays)) {
        const base = Math.max(now, u.paidUntil || 0, u.trialEndsAt || 0);
        u.paidUntil = base + Number(body.addDays) * DAY;
        if (!u.plan || u.plan === "teste") u.plan = "cortesia";
      }
      if (body.setUntil) {
        const t = Date.parse(String(body.setUntil) + "T23:59:59-03:00");
        if (Number.isNaN(t)) return fail(400, "BAD_REQUEST", "Data inválida");
        u.paidUntil = t; if (!u.plan || u.plan === "teste") u.plan = "cortesia";
      }
      if (body.setTrialUntil) {
        const t = Date.parse(String(body.setTrialUntil) + "T23:59:59-03:00");
        if (Number.isNaN(t)) return fail(400, "BAD_REQUEST", "Data inválida");
        u.trialEndsAt = t;
        u.trialUsed = true;
      }
      if (body.endPlan) { u.paidUntil = now - 1; u.trialEndsAt = Math.min(u.trialEndsAt || 0, now - 1); u.lifetime = false; }
      if (typeof body.lifetime === "boolean") { u.lifetime = body.lifetime; if (body.lifetime) u.plan = "vitalicio"; }
      if (body.resetDevice) u.activeDevice = "";
      if (body.confirmEmail) { u.pending = false; u.emailVerified = true; }
      if (typeof body.note === "string") u.adminNote = body.note.slice(0, 1000);
      if (typeof body.notice === "string") u.notice = body.notice.trim() ? { id: String(now), text: body.notice.trim().slice(0, 500), at: now } : null;
      if (body.revokeSessions) { u.sessionVersion = (u.sessionVersion || 0) + 1; u.activeDevice = ""; }
      if (body.command) {
        const type = String(body.command.type || "");
        if (!["wipe_earnings_before", "sync_now"].includes(type)) return fail(400, "BAD_REQUEST", "Comando desconhecido");
        const cmd = { id: crypto.randomBytes(4).toString("hex"), type, day: String(body.command.day || "").slice(0, 10), at: now };
        u.commands = [...(Array.isArray(u.commands) ? u.commands : []), cmd].slice(-10);
        out.command = cmd;
      }
      if (body.sendReset && u.email) {
        const code = String(crypto.randomInt(0, 1_000_000)).padStart(6, "0");
        await store.putCode(u.email, "reset", {
          hash: crypto.createHash("sha256").update(`${u.email}:${code}`).digest("hex"),
          exp: now + 60 * 60_000, attempts: 0, createdAt: now, sent: false, plain: code, ttl: Math.floor(now / 1000) + 86400
        });
        out.resetCode = code;
      }
      if (body.deleteAccount) {
        Object.assign(u, {
          deleted: true, adminBanned: true, deletedAt: now, blocked: true, blockReason: "Conta apagada",
          firstName: "", lastName: "", birthDate: "", gender: "", name: "", adminNote: "", notice: null,
          activeDevice: "", sessionVersion: (u.sessionVersion || 0) + 1, passwordHash: undefined, commands: []
        });
        await deleteUserFiles(u.sub).catch(() => 0);
      }
      await store.putUser(u);
      if (body.deleteAccount || body.revokeSessions) {
        await store.deletePushTokensForUser(u.sub).catch(() => 0);
      } else if (body.resetDevice && prevActiveDevice) {
        await store.deletePushToken(u.sub, prevActiveDevice).catch(() => {});
      }
      const { sendReset, ...logged } = body;
      await store.log(u.sub, "admin", logged);
      return json(200, { ok: true, user: { ...safeUser(u), ...computeStatus(u, now) }, ...out });
    }
    case "/admin/api/coupon-uses": {
      const code = cleanCode(body.code);
      const users = await store.listUsers();
      const uses = (await store.listCouponUses(code)).map((x) => ({ ...x, email: users.find((u) => u.sub === x.sub)?.email || x.sub }));
      return json(200, { ok: true, uses });
    }
    case "/admin/api/audit":
      return json(200, { ok: true, events: await store.listLogs("ADMIN") });
    case "/admin/api/device": {
      const did = cleanId(body.did);
      if (!did) return fail(400, "BAD_REQUEST", "Informe o ID do aparelho");
      const d = (await store.getDevice(did)) || { did, firstSeen: now };
      d.blocked = !!body.blocked; d.blockReason = body.reason || "";
      if (body.resetTrial) { d.trialUsed = false; await store.clearDeviceTrialClaim(did); }
      await store.putDevice(d);
      return json(200, { ok: true, device: d });
    }
    case "/admin/api/coupon":
    case "/admin/api/coupons": {
      const code = cleanCode(body.code) || crypto.randomBytes(4).toString("hex").toUpperCase();
      const parseExp = (raw) => {
        if (!raw) return null;
        if (typeof raw === "number" && Number.isFinite(raw)) return raw;
        const s = String(raw).trim();
        if (!s) return null;
        const t = /^\d{4}-\d{2}-\d{2}$/.test(s) ? Date.parse(s + "T23:59:59-03:00") : Date.parse(s);
        return Number.isNaN(t) ? null : t;
      };
      const sanitizeAllowedPlans = (arr) => {
        if (!Array.isArray(arr)) return ["plano_mensal", "plano_pro", "plano_trimestral"];
        const clean = arr.map((p) => String(p || "")).filter((p) => DISCOUNT_ALLOWED_PLANS.includes(p));
        return clean.length ? [...new Set(clean)] : ["plano_mensal", "plano_pro", "plano_trimestral"];
      };
      const validTypes = ["days", "lifetime", "trial_ext", "discount_pct"];
      const type = validTypes.includes(body.type) ? body.type : "days";
      const existing = await store.getCoupon(code);
      if (body.update) {
        if (!existing) return fail(404, "NOT_FOUND", "Cupom não encontrado");
        if ("active" in body) existing.active = body.active !== false;
        if ("maxUses" in body) existing.maxUses = Math.max(0, Number(body.maxUses) || 0);
        if ("expiresAt" in body) existing.expiresAt = parseExp(body.expiresAt);
        if ("note" in body) existing.note = String(body.note || "").slice(0, 300);
        if ("days" in body && (existing.type === "days" || existing.type === "trial_ext") && Number(body.days) > 0) {
          existing.days = Math.min(365, Math.round(Number(body.days)));
        }
        if ("discountPct" in body && existing.type === "discount_pct") {
          const pct = Math.round(Number(body.discountPct) || 0);
          if (pct < 1 || pct > 30) return fail(400, "BAD_REQUEST", "Desconto deve ficar entre 1% e 30%");
          existing.discountPct = pct;
          if (pct > 15) existing.allowReferralStack = false;
        }
        if ("firstPurchaseOnly" in body) existing.firstPurchaseOnly = !!body.firstPurchaseOnly;
        if ("allowedPlans" in body && existing.type === "discount_pct") existing.allowedPlans = sanitizeAllowedPlans(body.allowedPlans);
        if ("allowReferralStack" in body && existing.type === "discount_pct") {
          existing.allowReferralStack = !!body.allowReferralStack && (Number(existing.discountPct) || 0) <= 15;
        }
        if ("playOfferId" in body) existing.playOfferId = cleanId(body.playOfferId);
        if ("plan" in body && existing.type === "days") {
          existing.plan = VALID_BILLING_PRODUCTS.has(body.plan) ? body.plan : "";
        }
        await store.putCoupon(existing);
        return json(200, { ok: true, coupon: existing });
      }
      const days = Math.max(0, Math.min(365, Math.round(Number(body.days) || 0)));
      const discountPct = type === "discount_pct" ? Math.round(Number(body.discountPct) || 0) : 0;
      if ((type === "days" || type === "trial_ext") && days <= 0) {
        return fail(400, "BAD_REQUEST", "Informe os dias do cupom");
      }
      if (type === "discount_pct" && (discountPct < 1 || discountPct > 30)) {
        return fail(400, "BAD_REQUEST", "Informe um desconto entre 1% e 30%");
      }
      if (existing) return fail(409, "EXISTS", "Já existe um cupom com esse código");
      const firstPurchaseOnly = "firstPurchaseOnly" in body
        ? !!body.firstPurchaseOnly
        : (type === "discount_pct" || type === "trial_ext");
      const allowReferralStack = type === "discount_pct"
        ? (!!body.allowReferralStack && discountPct <= 15)
        : (type === "trial_ext");
      const c = {
        code,
        type,
        days: (type === "days" || type === "trial_ext") ? days : 0,
        discountPct,
        maxUses: Math.max(0, Number(body.maxUses) || 0),
        uses: 0,
        active: body.active !== false,
        expiresAt: parseExp(body.expiresAt),
        firstPurchaseOnly,
        allowedPlans: type === "discount_pct" ? sanitizeAllowedPlans(body.allowedPlans) : [],
        allowReferralStack,
        playOfferId: cleanId(body.playOfferId || ""),
        ...(type === "days" && VALID_BILLING_PRODUCTS.has(body.plan) ? { plan: body.plan } : {}),
        note: String(body.note || "").slice(0, 300),
        createdAt: now
      };
      await store.putCoupon(c);
      return json(200, { ok: true, coupon: c });
    }
    case "/admin/api/referrals": {
      const [users, wallets, referrals, allPayouts] = await Promise.all([
        store.listUsers(),
        store.listWallets(),
        store.listAllReferralRecords(),
        store.listAllPayouts()
      ]);
      const userBySub = new Map(users.map((u) => [u.sub, u]));
      const walletBySub = new Map(wallets.map((w) => [w.sub, w]));
      const refsByReferrer = new Map();
      for (const r of referrals) {
        if (!refsByReferrer.has(r.referrerSub)) refsByReferrer.set(r.referrerSub, []);
        refsByReferrer.get(r.referrerSub).push(r);
      }

      const enrichedPayouts = [];
      for (const p of allPayouts) {
        const aff = userBySub.get(p.sub);
        const w = walletBySub.get(p.sub);
        const affRefs = refsByReferrer.get(p.sub) || [];
        const paidRefs = affRefs.filter((r) => r.status === "pending_hold" || r.status === "available");
        let buyerZeroLoginCount = 0;
        let sharedDeviceFlag = false;
        for (const r of paidRefs) {
          const buyer = userBySub.get(r.buyerSub);
          if (!buyer || (Number(buyer.androidLoginCount) || 0) === 0) buyerZeroLoginCount++;
          if (!sharedDeviceFlag && await isSelfReferralDevice(p.sub, r.buyerSub, buyer?.activeDevice || "")) {
            sharedDeviceFlag = true;
          }
        }
        const flags = [];
        if (buyerZeroLoginCount > 0) {
          flags.push({ code: "ZERO_LOGIN_BUYER", label: `${buyerZeroLoginCount} comprador(es) sem login no app` });
        }
        if (sharedDeviceFlag) {
          flags.push({ code: "SHARED_DEVICE", label: "Dispositivo compartilhado detectado" });
        }
        if (affRefs.some((r) => r.status === "clawed_back")) {
          flags.push({ code: "HAS_CLAWBACK", label: "Indicado com estorno/contestação" });
        }
        if (w?.locked || (w?.availableCents || 0) < 0) {
          flags.push({ code: "WALLET_LOCKED", label: "Carteira com ajuste negativo" });
        }
        enrichedPayouts.push({
          id: p.id,
          sub: p.sub,
          email: aff?.email || p.sub,
          name: [aff?.firstName, aff?.lastName].filter(Boolean).join(" ") || aff?.name || "",
          code: aff?.referralCode || "",
          amountCents: Number(p.amountCents) || 0,
          pixType: p.pixType || "",
          pixKey: p.pixKey || "",
          holderName: p.holderName || "",
          cpf: p.cpf || "",
          status: p.status || "requested",
          requestedAt: p.requestedAt || 0,
          resolvedAt: p.resolvedAt || null,
          resolvedBy: p.resolvedBy || "",
          receiptRef: p.receiptRef || "",
          note: p.note || "",
          flags,
          buyerZeroLoginCount,
          sharedDeviceFlag
        });
      }
      const pendingPayouts = enrichedPayouts.filter((p) => p.status === "requested").sort((a, b) => a.requestedAt - b.requestedAt);
      const resolvedPayouts = enrichedPayouts.filter((p) => p.status !== "requested").sort((a, b) => (b.resolvedAt || b.requestedAt) - (a.resolvedAt || a.requestedAt));
      const orderedPayouts = [...pendingPayouts, ...resolvedPayouts];

      const referrerSubs = new Set([...refsByReferrer.keys(), ...walletBySub.keys()]);
      const topReferrers = [];
      for (const sub of referrerSubs) {
        const aff = userBySub.get(sub);
        const w = walletBySub.get(sub) || { availableCents: 0, pendingCents: 0, paidCents: 0, daysClaimed: 0 };
        const affRefs = refsByReferrer.get(sub) || [];
        const signups = affRefs.length;
        const paidList = affRefs.filter((r) => r.status === "pending_hold" || r.status === "available");
        const paid = paidList.length;
        const proCount = paidList.filter((r) => isProPlan(r.plan)).length;
        const conversionPct = signups > 0 ? Math.round((paid / signups) * 1000) / 10 : 0;
        topReferrers.push({
          sub,
          email: aff?.email || sub,
          name: [aff?.firstName, aff?.lastName].filter(Boolean).join(" ") || aff?.name || "",
          code: aff?.referralCode || "",
          signups,
          paid,
          proCount,
          conversionPct,
          availableCents: w.availableCents,
          pendingCents: w.pendingCents,
          paidCents: w.paidCents,
          daysClaimed: w.daysClaimed
        });
      }
      topReferrers.sort((a, b) => (b.paid - a.paid) || (b.signups - a.signups) || ((b.availableCents + b.paidCents) - (a.availableCents + a.paidCents)));

      const paidConvs = referrals.filter((r) => r.status === "pending_hold" || r.status === "available");
      const paidPayoutsList = enrichedPayouts.filter((p) => p.status === "paid");
      const summary = {
        pendingPayoutsCount: pendingPayouts.length,
        pendingPayoutsCents: pendingPayouts.reduce((s, p) => s + p.amountCents, 0),
        paidPayoutsCount: paidPayoutsList.length,
        paidPayoutsCents: paidPayoutsList.reduce((s, p) => s + p.amountCents, 0),
        totalSignups: referrals.length,
        totalPaidConversions: paidConvs.length,
        totalProConversions: paidConvs.filter((r) => isProPlan(r.plan)).length,
        totalPendingCommissionsCents: wallets.reduce((s, w) => s + w.pendingCents, 0),
        totalAvailableCents: wallets.reduce((s, w) => s + Math.max(0, w.availableCents), 0),
        totalDaysClaimed: wallets.reduce((s, w) => s + w.daysClaimed, 0)
      };

      return json(200, {
        ok: true,
        summary,
        payouts: orderedPayouts.slice(0, 200),
        pendingPayouts,
        recentPayouts: resolvedPayouts.slice(0, 100),
        topReferrers: topReferrers.slice(0, 100),
        config: {
          commissionPct: REFERRAL_COMMISSION_PCT,
          friendBonusDays: REFERRAL_FRIEND_BONUS_DAYS,
          minPayoutCents: REFERRAL_MIN_PAYOUT_CENTS,
          holdDaysPlayPix: REFERRAL_HOLD_DAYS_PLAY_PIX,
          holdDaysCard: REFERRAL_HOLD_DAYS_CARD
        }
      });
    }
    case "/admin/api/payout": {
      const payoutId = cleanId(body?.payoutId);
      const action = String(body?.action || "").toLowerCase();
      if (!payoutId || (action !== "paid" && action !== "rejected")) {
        return fail(400, "BAD_REQUEST", "Informe payoutId e action ('paid' ou 'rejected')");
      }
      const note = cleanText(body?.note || "", 300);
      const receiptRef = cleanText(body?.receiptRef || "", 120);
      const res = await store.walletResolvePayout(payoutId, action, { resolvedBy: who, note, receiptRef }, now);
      if (!res.ok) {
        if (res.code === "NOT_FOUND") return fail(404, "NOT_FOUND", "Saque não encontrado");
        return fail(409, "INVALID_STATE", "Este saque já foi processado ou não está pendente");
      }
      await store.logFinancialAudit(action === "paid" ? "payout_paid" : "payout_rejected", {
        payoutId,
        sub: res.payout.sub,
        amountCents: res.payout.amountCents,
        who,
        note,
        receiptRef
      }, now);
      return json(200, { ok: true, payout: res.payout, wallet: res.wallet });
    }
    case "/admin/api/community": {
      if (method === "GET") {
        const cfg = await store.getCommunityConfig();
        return json(200, { ok: true, ...cfg });
      }
      const cur = await store.getCommunityConfig();
      const next = { ...cur, notices: [...(cur.notices || [])] };
      for (const field of ["whatsappUrl", "telegramUrl", "supportUrl"]) {
        if (field in body) {
          const raw = String(body[field] || "").trim();
          if (raw && !cleanSafeUrl(raw)) {
            return fail(400, "BAD_URL", `Link inválido em ${field} (use https://)`);
          }
          next[field] = cleanSafeUrl(raw);
        }
      }
      if ("whatsappMembers" in body) next.whatsappMembers = cleanText(body.whatsappMembers, 40);
      if (Array.isArray(body.notices)) {
        next.notices = body.notices.slice(0, 50).map((n) => ({
          id: cleanId(n?.id) || ("nt-" + crypto.randomBytes(5).toString("hex")),
          title: cleanText(n?.title, 120),
          body: cleanText(n?.body, 1000),
          date: cleanText(n?.date || new Date(now - 3 * 3_600_000).toISOString().slice(0, 10), 20),
          pinned: !!n?.pinned,
          createdAt: Number(n?.createdAt) || now
        })).filter((n) => n.title || n.body);
      }
      if (body.addNotice && typeof body.addNotice === "object") {
        const title = cleanText(body.addNotice.title, 120);
        const bodyTxt = cleanText(body.addNotice.body, 1000);
        if (!title && !bodyTxt) return fail(400, "BAD_REQUEST", "Informe título ou texto do aviso");
        const notice = {
          id: "nt-" + crypto.randomBytes(5).toString("hex"),
          title,
          body: bodyTxt,
          date: cleanText(body.addNotice.date || new Date(now - 3 * 3_600_000).toISOString().slice(0, 10), 20),
          pinned: !!body.addNotice.pinned,
          createdAt: now
        };
        next.notices = [notice, ...next.notices].slice(0, 50);
      }
      if (body.deleteNoticeId) {
        const delId = cleanId(body.deleteNoticeId);
        next.notices = next.notices.filter((n) => n.id !== delId);
      }
      next.notices.sort((a, b) => (Number(!!b.pinned) - Number(!!a.pinned)) || ((b.createdAt || 0) - (a.createdAt || 0)));
      const saved = await store.putCommunityConfig(next);
      return json(200, { ok: true, ...saved });
    }
    case "/admin/api/push/history": {
      const [tokens, history] = await Promise.all([
        loadLivePushTokens(now),
        store.listPushLogs(30)
      ]);
      return json(200, {
        ok: true,
        configured: Boolean(String(env.FCM_SA_JSON_B64 || "").trim()) || Boolean(opts?.fcmSend),
        stats: computePushStats(tokens),
        history
      });
    }
    case "/admin/api/push/send": {
      if (method !== "POST") return fail(405, "METHOD", "Use POST");
      const title = String(body?.title || "").replace(/\s+/g, " ").trim();
      const msgBody = String(body?.body || "").trim();
      if (title.length < 1 || title.length > 80) {
        return fail(400, "BAD_REQUEST", "Título deve ter entre 1 e 80 caracteres.");
      }
      if (msgBody.length < 1 || msgBody.length > 300) {
        return fail(400, "BAD_REQUEST", "Mensagem deve ter entre 1 e 300 caracteres.");
      }
      const target = body?.target === undefined ? "all" : String(body.target || "").trim().toLowerCase();
      if (!PUSH_TARGETS.has(target)) {
        return fail(400, "BAD_REQUEST", "Público-alvo inválido.");
      }
      const targetEmail = target === "user" ? cleanEmail(body?.targetEmail) : "";
      if (target === "user" && !emailOk(targetEmail)) {
        return fail(400, "BAD_REQUEST", "Informe um e-mail válido para envio individual.");
      }
      const rawAction = body?.action === undefined ? "open_app" : String(body.action || "").trim().toLowerCase();
      const action = PUSH_ACTIONS.has(rawAction) ? rawAction : "open_app";
      const rawUrl = typeof body?.url === "string" ? body.url.trim() : "";
      const alsoPostToMural = body?.alsoPostToMural === true;

      const hasFcmCreds = Boolean(String(env.FCM_SA_JSON_B64 || "").trim());
      if (!hasFcmCreds && !opts?.fcmSend) {
        return fail(503, "FCM_NOT_CONFIGURED", "Configure /ligeirinho/fcm_sa_json_b64 no AWS SSM para enviar push.");
      }

      const allTokens = await loadLivePushTokens(now);
      const matchedTokens = allTokens.filter((t) => {
        switch (target) {
          case "all": return true;
          case "trial": return t.status === "trial";
          case "active": return t.status === "active";
          case "pro": return t.isPro;
          case "expired": return t.status === "expired";
          case "play": return t.dist === "play";
          case "sideload": return t.dist === "sideload";
          case "user": return t.email === targetEmail;
          default: return false;
        }
      });

      const fetchImpl = opts?.fetchImpl || globalThis.fetch;
      let fcmCreds = null;
      if (!opts?.fcmSend && matchedTokens.length > 0) {
        fcmCreds = await fcmAccessToken(fetchImpl);
        if (!fcmCreds) {
          return fail(502, "FCM_AUTH_FAILED", "Não foi possível autenticar no Firebase Cloud Messaging.");
        }
      }

      const pushId = "push-" + crypto.randomBytes(6).toString("hex");
      let sent = 0;
      let failed = 0;
      let cleaned = 0;

      if (matchedTokens.length > 0) {
        await mapConcurrent(matchedTokens, FCM_CONCURRENCY, async (t) => {
          const payload = buildFcmMessage({
            fcmToken: t.fcmToken,
            pushId,
            title,
            body: msgBody,
            action,
            url: rawUrl,
            dist: t.dist
          });
          let ok = false;
          let unregistered = false;
          try {
            if (opts?.fcmSend) {
              const r = await opts.fcmSend(payload, t);
              ok = !!r?.ok;
              if (!ok) {
                unregistered = !!r?.unregistered || isFcmUnregistered(Number(r?.status) || 0, r, String(r?.error || ""));
              }
            } else {
              const endpoint = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(fcmCreds.projectId)}/messages:send`;
              const r = await fetchImpl(endpoint, {
                method: "POST",
                signal: AbortSignal.timeout(5000),
                headers: {
                  Authorization: `Bearer ${fcmCreds.accessToken}`,
                  "Content-Type": "application/json"
                },
                body: JSON.stringify(payload)
              });
              if (r && r.ok) {
                ok = true;
              } else if (r) {
                const rawText = await r.text().catch(() => "");
                let errData = null;
                try { errData = JSON.parse(rawText); } catch {}
                unregistered = isFcmUnregistered(r.status, errData, rawText);
              }
            }
          } catch {
            ok = false;
          }
          if (ok) {
            sent++;
          } else {
            failed++;
            if (unregistered) {
              cleaned++;
              await store.deletePushToken(t.sub, t.did).catch(() => {});
            }
          }
        });
      }

      if (alsoPostToMural) {
        const cur = await store.getCommunityConfig();
        const notice = {
          id: "nt-" + crypto.randomBytes(5).toString("hex"),
          title: cleanText(title, 120),
          body: cleanText(msgBody, 1000),
          date: new Date(now - 3 * 3_600_000).toISOString().slice(0, 10),
          pinned: false,
          createdAt: now
        };
        const notices = [notice, ...(cur.notices || [])].slice(0, 50);
        notices.sort((a, b) => (Number(!!b.pinned) - Number(!!a.pinned)) || ((b.createdAt || 0) - (a.createdAt || 0)));
        await store.putCommunityConfig({ ...cur, notices });
      }

      const log = await store.putPushLog({
        id: pushId,
        title,
        body: msgBody,
        target,
        targetEmail,
        action,
        alsoPostToMural,
        matched: matchedTokens.length,
        sent,
        failed,
        cleaned,
        who,
        sentAt: now
      });

      return json(200, {
        ok: true,
        matched: matchedTokens.length,
        sent,
        failed,
        cleaned,
        log
      });
    }
    case "/admin/api/platform-rules": {
      const cfg = { ...(await store.getAppConfig()) };
      const sanitized = sanitizePlatformRules(body);
      const nextVersion = Math.max(2, (Number(cfg.platformRules?.version) || 1) + 1);
      cfg.platformRules = {
        version: nextVersion,
        updatedAt: now,
        overrides: sanitized
      };
      cfg.updatedAt = now;
      await store.putAppConfig(cfg);
      return json(200, { ok: true, ...cfg.platformRules });
    }
    case "/admin/api/app-config": {
      const cfg = { ...(await store.getAppConfig()) };
      if (!Object.keys(body).length) {
        Object.assign(cfg, {
          minVersionCode: 0,
          minVersionCodeSideload: 0,
          minVersionCodePlay: 0,
          latestVersionCode: 0,
          latestVersionCodePlay: 0,
          latestVersionNamePlay: "",
          updateUrl: "",
          playUpdateUrl: "",
          message: ""
        });
      }
      for (const k of ["minVersionCode", "minVersionCodeSideload", "minVersionCodePlay", "latestVersionCode", "latestVersionCodePlay"]) {
        if (k in body) cfg[k] = Math.max(0, Math.floor(Number(body[k]) || 0));
      }
      for (const k of ["updateUrl", "playUpdateUrl", "latestVersionNamePlay", "message"]) {
        if (k in body) {
          if (k === "playUpdateUrl") cfg[k] = cleanSafeUrl(body[k]);
          else cfg[k] = String(body[k] || "").slice(0, 500);
        }
      }
      cfg.updatedAt = now;
      await store.putAppConfig(cfg);
      return json(200, { ok: true, appConfig: cfg });
    }
    case "/admin/api/settings": {
      const cfg = { ...(await store.getAppConfig()) };
      const n = (v, min, max) => Math.min(max, Math.max(min, Number(v) || 0));
      if (body.trialDays !== undefined) cfg.trialDays = n(body.trialDays, 0, 90);
      if (body.priceDaily !== undefined) cfg.priceDaily = n(body.priceDaily, 0, 999);
      if (body.priceMonthly !== undefined) cfg.priceMonthly = n(body.priceMonthly, 0, 9999);
      if (body.priceProMonthly !== undefined) cfg.priceProMonthly = n(body.priceProMonthly, 0, 9999);
      if (body.priceQuarterlyMonthly !== undefined) cfg.priceQuarterlyMonthly = n(body.priceQuarterlyMonthly, 0, 9999);
      if (body.priceYearly !== undefined) cfg.priceYearly = n(body.priceYearly, 0, 99999);
      if (body.trafficDailyLimit !== undefined) cfg.trafficDailyLimit = n(body.trafficDailyLimit, 0, 5000);
      if (body.trafficDailyLimitEssential !== undefined) cfg.trafficDailyLimitEssential = n(body.trafficDailyLimitEssential, 0, 5000);
      if (body.trafficDailyLimitPro !== undefined) cfg.trafficDailyLimitPro = n(body.trafficDailyLimitPro, 0, 5000);
      if (body.geocodeDailyLimit !== undefined) cfg.geocodeDailyLimit = n(body.geocodeDailyLimit, 0, 5000);
      if (body.geocodeDailyLimitEssential !== undefined) cfg.geocodeDailyLimitEssential = n(body.geocodeDailyLimitEssential, 0, 5000);
      if (body.geocodeDailyLimitPro !== undefined) cfg.geocodeDailyLimitPro = n(body.geocodeDailyLimitPro, 0, 5000);
      if (body.aiParseDailyLimitEssential !== undefined) cfg.aiParseDailyLimitEssential = n(body.aiParseDailyLimitEssential, 0, 5000);
      if (body.aiParseDailyLimitPro !== undefined) cfg.aiParseDailyLimitPro = n(body.aiParseDailyLimitPro, 0, 5000);
      if (body.geocodeIntendedUse === "SingleUse" || body.geocodeIntendedUse === "Storage") cfg.geocodeIntendedUse = body.geocodeIntendedUse;
      if (typeof body.requireEmailVerify === "boolean") cfg.requireEmailVerify = body.requireEmailVerify;
      if (typeof body.notice === "string") cfg.notice = body.notice.trim() ? { id: String(now), text: body.notice.trim().slice(0, 500), at: now } : null;
      if (body.maintenance && typeof body.maintenance === "object") {
        cfg.maintenance = { on: !!body.maintenance.on, message: String(body.maintenance.message || "").slice(0, 300) };
      }
      cfg.updatedAt = now;
      await store.putAppConfig(cfg);
      return json(200, { ok: true, appConfig: cfg, pricing: pricing(cfg) });
    }
    case "/admin/api/version-new": {
      const versionCode = Number(body.versionCode) || 0;
      if (versionCode <= 0) return fail(400, "BAD_REQUEST", "Informe o número da versão (versionCode)");
      const old = await store.getVersion(versionCode);
      if (old?.uploaded && !body.replace) return fail(409, "EXISTS", "Essa versão já foi enviada");
      const s3Key = `apks/filtro-${versionCode}-${crypto.randomBytes(4).toString("hex")}.apk`;
      // Ao substituir uma versao ja ativa, mantem a ativa no ar ate version-done confirmar o novo APK!
      const v = old?.uploaded && body.replace
        ? {
            ...old,
            pendingS3Key: s3Key,
            pendingVersionName: String(body.versionName || old.versionName || "").slice(0, 20),
            pendingNotes: String(body.notes || old.notes || "").slice(0, 500),
            pendingMandatory: !!body.mandatory,
            pendingSha256: String(body.sha256 || "").toLowerCase().replace(/[^0-9a-f]/g, "")
          }
        : {
            versionCode, versionName: String(body.versionName || "").slice(0, 20), notes: String(body.notes || "").slice(0, 500),
            mandatory: !!body.mandatory, active: false, uploaded: false, s3Key,
            sha256: String(body.sha256 || "").toLowerCase().replace(/[^0-9a-f]/g, ""), createdAt: now
          };
      await store.putVersion(v);
      return json(200, { ok: true, version: v, uploadUrl: presign("PUT", s3Key, 1800) });
    }
    case "/admin/api/version-done": {
      const v = await store.getVersion(Number(body.versionCode));
      if (!v) return fail(404, "NOT_FOUND", "Versão não encontrada");
      const targetKey = v.pendingS3Key || v.s3Key;
      const head = await headObject(targetKey);
      if (!head) return fail(404, "NOT_FOUND", "O APK não chegou no servidor");
      if (v.pendingS3Key) {
        const oldKey = v.s3Key;
        v.s3Key = v.pendingS3Key;
        v.versionName = v.pendingVersionName || v.versionName;
        v.notes = v.pendingNotes ?? v.notes;
        v.mandatory = v.pendingMandatory ?? v.mandatory;
        if (v.pendingSha256) v.sha256 = v.pendingSha256;
        delete v.pendingS3Key; delete v.pendingVersionName; delete v.pendingNotes; delete v.pendingMandatory; delete v.pendingSha256;
        if (oldKey && oldKey !== v.s3Key) await deleteObject(oldKey);
      }
      if (body.sha256) v.sha256 = String(body.sha256).toLowerCase().replace(/[^0-9a-f]/g, "");
      Object.assign(v, { uploaded: true, active: body.active !== false, size: head.size, uploadedAt: now });
      await store.putVersion(v);
      return json(200, { ok: true, version: v });
    }
    case "/admin/api/version": {
      const v = await store.getVersion(Number(body.versionCode));
      if (!v) return fail(404, "NOT_FOUND", "Versão não encontrada");
      if (body.remove) {
        await deleteObject(v.s3Key);
        await store.delVersion(v.versionCode);
        return json(200, { ok: true, removed: true });
      }
      if (typeof body.mandatory === "boolean") v.mandatory = body.mandatory;
      if (typeof body.active === "boolean") v.active = body.active;
      if (typeof body.notes === "string") v.notes = body.notes.slice(0, 500);
      await store.putVersion(v);
      return json(200, { ok: true, version: v });
    }
    case "/admin/api/user-files": {
      const sub = String(body.sub || "");
      const backups = (await store.listBackups(sub)).map((b) => ({ ...b, url: presign("GET", b.key, 3600, new Date(), process.env, `${b.kind}.gz`) }));
      const logs = (await store.listLogFiles(sub, 100)).map((f) => ({ ...f, url: presign("GET", f.key, 3600, new Date(), process.env, `${f.name || "log"}.txt.gz`) }));
      return json(200, { ok: true, backups, logs });
    }
    case "/admin/api/login-code": {
      const email = cleanEmail(body.email);
      if (!emailOk(email)) return fail(400, "BAD_REQUEST", "Informe um e-mail válido");
      const code = crypto.randomBytes(5).toString("hex").toUpperCase();
      const lc = { code, email, used: false, createdAt: now, expiresAt: now + 7 * DAY };
      await store.putLoginCode(lc);
      return json(200, { ok: true, loginCode: lc });
    }
    case "/admin/api/logs":
      return json(200, { ok: true, logs: await store.listLogs(body.sub) });
    case "/admin/api/test-login": {
      const email = cleanEmail(body.email || "teste@filtro.local");
      const sub = "teste-" + crypto.createHash("sha256").update(email).digest("hex").slice(0, 16);
      return finishLogin({ sub, email, name: "Conta de teste" }, cleanId(body.deviceId) || "admin-teste", body, now);
    }
    case "/admin/api/ai-parse": {
      const lines = Array.isArray(body?.lines) ? body.lines : [];
      if (lines.length === 0) return fail(400, "BAD_REQUEST", "Linhas de OCR ausentes");
      try {
        const res = await parseOfferLinesWithAi({
          lines,
          appSource: String(body?.app || "99").toUpperCase().slice(0, 12),
          hintCity: String(body?.hintCity || "Rio de Janeiro").slice(0, 60),
          store,
          skipCache: !!body?.skipCache,
          timeoutMs: AI_PARSE_TIMEOUT_MS
        });
        if (!res.ok) return fail(502, "AI_PARSE_FAILED", res.error || "Falha na IA");
        return json(200, res);
      } catch (e) {
        console.error("[AI-RESCUE-ADMIN] erro bedrock:", e?.message || e);
        return fail(502, "AI_UNAVAILABLE", String(e?.message || "Indisponível").slice(0, 200));
      }
    }
    case "/admin/api/geocode": {
      const q = String(body?.q || "").replace(/\s+/g, " ").trim().slice(0, 200);
      if (q.length < 4) return fail(400, "BAD_REQUEST", "Endereço vazio");
      const mode = body?.mode === "poi" ? "poi" : "address";
      const near = Array.isArray(body?.near) && body.near.length === 2 && body.near.every(Number.isFinite) ? body.near : null;
      const osmPoi = mode === "poi" ? lookupOsmPoi(q, near) : { hits: [], strong: false };
      if (osmPoi.strong && osmPoi.hits.length) {
        return json(200, { ok: true, results: osmPoi.hits, source: "osm-poi" });
      }
      const cnefe = mode === "poi" ? { hits: [], strong: false } : await lookupCnefe(q, near).catch(() => ({ hits: [], strong: false }));
      if (cnefe.strong && cnefe.hits.length) {
        return json(200, { ok: true, results: cnefe.hits, source: "cnefe" });
      }
      const routesKey = String(env.AWS_ROUTES_KEY || "").trim();
      if (!routesKey) return fail(503, "GEOCODE_UNAVAILABLE", "Sem chave AWS");
      const awsQuery = mode === "poi" ? buildPoiSearchQuery(q) : q;
      const endpoint = mode === "poi" ? "search-text" : "geocode";
      const payload = { QueryText: awsQuery, MaxResults: mode === "poi" ? 5 : 3, Filter: { IncludeCountries: ["BRA"] }, Language: "pt", IntendedUse: "SingleUse" };
      if (near) payload.BiasPosition = [near[1], near[0]];
      const resp = await fetch(`https://places.geo.sa-east-1.amazonaws.com/v2/${endpoint}?key=${encodeURIComponent(routesKey)}`, {
        method: "POST", signal: AbortSignal.timeout(2500), headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload)
      }).catch(() => null);
      if (!resp || !resp.ok) {
        if (osmPoi.hits.length) return json(200, { ok: true, results: osmPoi.hits, source: "osm-poi" });
        if (cnefe.hits.length) return json(200, { ok: true, results: cnefe.hits, source: "cnefe" });
        return fail(502, "GEOCODE_UNAVAILABLE", "Busca indisponível");
      }
      const data = await resp.json().catch(() => null);
      let results = (data?.ResultItems || [])
        .filter((it) => Array.isArray(it?.Position) && it.Position.length === 2)
        .map((it) => {
          const a = it.Address || {};
          return {
            lat: it.Position[1], lng: it.Position[0], type: it.PlaceType || null,
            title: it.Title || null,
            street: a.Street || null, number: a.AddressNumber || null,
            district: a.District || null, subDistrict: a.SubDistrict || null,
            locality: a.Locality || null, region: a.Region?.Code || a.Region?.Name || null,
            score: it.MatchScores?.Overall ?? null,
            bbox: it.PlaceType === "Street" && Array.isArray(it.MapView) && it.MapView.length === 4 && it.MapView.every(Number.isFinite) ? it.MapView : null
          };
        });
      const extraLocal = mode === "poi" ? (osmPoi.nameStrong ? osmPoi.hits : []) : cnefe.hits;
      if (extraLocal.length) {
        const promotePassarela = mode === "poi" && osmPoi.wantPassarela && !results.some((x) => /passarela/i.test(String(x.title || "")));
        const seen = new Set(results.map((x) => `${x.lat.toFixed(4)},${x.lng.toFixed(4)}`));
        const fresh = extraLocal.filter((h) => !seen.has(`${h.lat.toFixed(4)},${h.lng.toFixed(4)}`));
        if (promotePassarela) results = [...fresh, ...results];
        else results.push(...fresh);
      }
      return json(200, { ok: true, results, source: mode === "poi" ? "aws-poi" : "aws" });
    }
    case "/admin/api/traffic": {
      const p = (v) => (Array.isArray(v) && v.length === 2 && v.every(Number.isFinite) ? v : null);
      const driver = p(body?.driver), pickup = p(body?.pickup), dropoff = p(body?.dropoff);
      if (!driver || !pickup || !dropoff) return fail(400, "BAD_REQUEST", "Coordenadas incompletas");
      const routesKey = String(env.AWS_ROUTES_KEY || "").trim();
      if (!routesKey) return fail(503, "TRAFFIC_UNAVAILABLE", "Sem chave AWS");
      const ll = (x) => [x[1], x[0]];
      const resp = await fetch(`https://routes.geo.sa-east-1.amazonaws.com/v2/routes?key=${encodeURIComponent(routesKey)}`, {
        method: "POST", signal: AbortSignal.timeout(2500), headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          Origin: ll(driver),
          Destination: ll(dropoff),
          Waypoints: [{ Position: ll(pickup) }],
          TravelMode: "Car",
          DepartNow: true,
          LegGeometryFormat: "Simple",
          LegAdditionalFeatures: ["Summary"]
        })
      }).catch(() => null);
      if (!resp || !resp.ok) return fail(502, "TRAFFIC_UNAVAILABLE", "Trânsito indisponível");
      const data = await resp.json();
      const summary = data?.Routes?.[0]?.Summary;
      if (!summary) return fail(502, "TRAFFIC_UNAVAILABLE", "Trânsito indisponível");
      const rawLegs = data.Routes[0].Legs || [];
      const legs = rawLegs.map((l) => l?.VehicleLegDetails?.Summary?.Overview?.Distance).filter(Number.isFinite);
      const sampleLegPath = (leg, maxPts = 36) => {
        const ls = leg?.Geometry?.LineString;
        if (!Array.isArray(ls) || ls.length < 2) return [];
        const out = [];
        const step = ls.length <= maxPts ? 1 : (ls.length - 1) / (maxPts - 1);
        for (let i = 0; i < Math.min(ls.length, maxPts); i++) {
          const idx = i === maxPts - 1 ? ls.length - 1 : Math.round(i * step);
          const pt = ls[idx];
          if (Array.isArray(pt) && pt.length >= 2 && Number.isFinite(pt[0]) && Number.isFinite(pt[1])) {
            out.push([Math.round(pt[1] * 1e5) / 1e5, Math.round(pt[0] * 1e5) / 1e5]);
          }
        }
        return out;
      };
      return json(200, {
        ok: true, minutes: summary.Duration / 60, meters: summary.Distance, mode: "Car",
        pickupMeters: legs.length === 2 ? legs[0] : null,
        rideMeters: legs.length === 2 ? legs[1] : null,
        pickupPath: rawLegs.length === 2 ? sampleLegPath(rawLegs[0]) : [],
        ridePath: rawLegs.length === 2 ? sampleLegPath(rawLegs[1]) : []
      });
    }
    default:
      return fail(404, "NOT_FOUND", "Rota não encontrada");
  }
}

// ---------------------------------------------------------------- comandos e painel pelo app
async function routeCommandDone(body) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const id = String(body?.id || "");
  const user = { ...r.user, commands: (r.user.commands || []).filter((c) => c.id !== id) };
  await store.putUser(user);
  await store.log(user.sub, "comando feito", { id, result: String(body?.result || "").slice(0, 200) });
  const ch = normalizeChannel(body?.channel || body?.dist, user.lastChannel || user.lastDist);
  return json(200, await statusPayload(user, r.s.did, body?.appVersion, priv, ch));
}

async function routeAdminFromApp(body, now = Date.now()) {
  const { pub, priv } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const email = String(r.user.email || "").toLowerCase();
  const devices = (env.ADMIN_DEVICES || "").split(",").map((x) => x.trim()).filter(Boolean);
  // Fail-closed: exige ADMIN_DEVICES configurado e o aparelho na lista
  if (!adminEmails().includes(email) || !devices.length || !devices.includes(r.s.did)) {
    await store.log("ADMIN", "painel negado", { email, did: r.s.did });
    return fail(403, "ADMIN_ONLY", "Painel só para o dono do app");
  }
  const session = await signTokenAsync({ typ: "adm", email, sub: r.user.sub, sv: r.user.sessionVersion || 0, did: r.s.did, iat: now, exp: now + ADMIN_SESSION_TTL }, priv);
  return json(200, { ok: true, session, url: "/admin" });
}

let adminHtml = null;
let landingHtml = null;
let portalHtml = null;
function adminPage() {
  if (!adminHtml) adminHtml = readFileSync(new URL("./admin.html", import.meta.url), "utf8");
  return { statusCode: 200, headers: htmlHeaders, body: adminHtml };
}
function landingPage(event) {
  if (!landingHtml) landingHtml = readFileSync(new URL("./landing.html", import.meta.url), "utf8");
  const base = publicBaseUrl(event);
  const body = landingHtml.replace(/__BASE_URL__/g, base);
  return publicCachedResponse(event, "text/html; charset=utf-8", body, {
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "strict-origin-when-cross-origin",
    "Content-Security-Policy": htmlHeaders["Content-Security-Policy"]
  });
}
function portalPage() {
  if (!portalHtml) portalHtml = readFileSync(new URL("./portal.html", import.meta.url), "utf8");
  return { statusCode: 200, headers: htmlHeaders, body: portalHtml };
}

function robotsTxtPage(event) {
  const base = publicBaseUrl(event);
  const body = [
    "User-agent: *",
    "Allow: /",
    "Disallow: /admin",
    "Disallow: /conta",
    "Disallow: /entrar",
    "Disallow: /login",
    "Disallow: /painel",
    "Disallow: /web/",
    "Disallow: /admin/api/",
    "Disallow: /v1/",
    `Sitemap: ${base}/sitemap.xml`,
    ""
  ].join("\n");
  return publicCachedResponse(event, "text/plain; charset=utf-8", body, {}, "public, max-age=3600");
}

function sitemapXmlPage(event) {
  const base = publicBaseUrl(event);
  const today = new Date().toISOString().slice(0, 10);
  const urls = [
    { loc: `${base}/`, changefreq: "weekly", priority: "1.0" },
    { loc: `${base}/privacidade`, changefreq: "monthly", priority: "0.4" },
    { loc: `${base}/excluir-conta`, changefreq: "monthly", priority: "0.3" }
  ];
  const xml = `<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n${
    urls.map((u) => `  <url><loc>${u.loc}</loc><lastmod>${today}</lastmod><changefreq>${u.changefreq}</changefreq><priority>${u.priority}</priority></url>`).join("\n")
  }\n</urlset>\n`;
  return publicCachedResponse(event, "application/xml; charset=utf-8", xml, {}, "public, max-age=3600");
}

function manifestPage(event) {
  const manifest = JSON.stringify({
    name: "Ligeirinho — Filtro de Corridas para Uber e 99",
    short_name: "Ligeirinho",
    description: "Filtro inteligente de corridas para motoristas e motoboys da Uber e 99.",
    lang: "pt-BR",
    start_url: "/",
    display: "standalone",
    theme_color: "#1E3A66",
    background_color: "#F4F7FC",
    icons: [{ src: "/og-image.svg", sizes: "any", type: "image/svg+xml" }]
  });
  return publicCachedResponse(event, "application/manifest+json; charset=utf-8", manifest, {}, "public, max-age=86400");
}

function ogImageSvg(event) {
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="630" viewBox="0 0 1200 630" role="img" aria-label="Ligeirinho Filtro de Corridas">
<defs>
  <linearGradient id="bg" x1="0" y1="0" x2="1200" y2="630" gradientUnits="userSpaceOnUse"><stop stop-color="#0B1324"/><stop offset="0.55" stop-color="#1E3A66"/><stop offset="1" stop-color="#4B204B"/></linearGradient>
  <linearGradient id="icon" x1="0" y1="0" x2="1" y2="1"><stop stop-color="#3D63A8"/><stop offset="1" stop-color="#22406F"/></linearGradient>
</defs>
<rect width="1200" height="630" fill="url(#bg)"/>
<circle cx="1020" cy="120" r="240" fill="#D6336F" fill-opacity="0.16"/>
<circle cx="180" cy="540" r="210" fill="#2563EB" fill-opacity="0.18"/>
<g transform="translate(88 92)">
  <rect width="124" height="124" rx="30" fill="url(#icon)" stroke="#ffffff" stroke-opacity="0.18" stroke-width="2"/>
  <g transform="translate(0 0) scale(1.7222)">
    <g transform="translate(-18 -18)">
      <g transform="translate(66.89 48.85) rotate(14)">
        <path d="M14.22,9.32 L2.19,27.66 Q0,31.00 -2.19,27.66 L-14.22,9.32 A17.00,17.00 0 1,1 14.22,9.32 Z" fill="#FFFFFF"/>
        <circle cx="0" cy="0" r="6.6" fill="#D6336F"/>
      </g>
      <path d="M33.20,42.35 L44.20,42.35 M26.52,50.85 L43.02,50.85 M36.55,59.35 L45.55,59.35" stroke="#FF86B3" stroke-width="4.8" stroke-linecap="round"/>
    </g>
  </g>
</g>
<text x="242" y="154" fill="#FFFFFF" font-family="system-ui,Segoe UI,Arial,sans-serif" font-size="44" font-weight="800">Ligeirinho</text>
<text x="242" y="196" fill="#FF86B3" font-family="system-ui,Segoe UI,Arial,sans-serif" font-size="23" font-weight="700">FILTRO DE CORRIDAS · UBER &amp; 99</text>
<text x="88" y="318" fill="#FFFFFF" font-family="system-ui,Segoe UI,Arial,sans-serif" font-size="58" font-weight="800">Corrida boa você pega.</text>
<text x="88" y="388" fill="#FF86B3" font-family="system-ui,Segoe UI,Arial,sans-serif" font-size="58" font-weight="800">O resto, ele recusa.</text>
<text x="88" y="462" fill="#CBD5E1" font-family="system-ui,Segoe UI,Arial,sans-serif" font-size="27" font-weight="500">Ganho líquido por R$/h e R$/km · Zonas no mapa · Moto e Carro</text>
<rect x="88" y="512" width="330" height="58" rx="14" fill="#D6336F"/>
<text x="253" y="550" text-anchor="middle" fill="#FFFFFF" font-family="system-ui,Segoe UI,Arial,sans-serif" font-size="24" font-weight="800">Teste 7 dias grátis</text>
</svg>`;
  return publicCachedResponse(event, "image/svg+xml; charset=utf-8", svg, {}, "public, max-age=86400");
}

const BRAND_MARK_SVG = `<svg width="28" height="28" viewBox="0 0 72 72" fill="none" aria-hidden="true"><rect width="72" height="72" rx="18" fill="url(#lgBg)"/><defs><linearGradient id="lgBg" x1="0" y1="0" x2="72" y2="72" gradientUnits="userSpaceOnUse"><stop stop-color="#3D63A8"/><stop offset="1" stop-color="#22406F"/></linearGradient></defs><g transform="translate(-18 -18)"><g transform="translate(66.89 48.85) rotate(14)"><path d="M14.22,9.32 L2.19,27.66 Q0,31.00 -2.19,27.66 L-14.22,9.32 A17.00,17.00 0 1,1 14.22,9.32 Z" fill="#FFFFFF"/><circle cx="0" cy="0" r="6.6" fill="#D6336F"/></g><path d="M33.20,42.35 L44.20,42.35" stroke="#FF86B3" stroke-width="4.8" stroke-linecap="round"/><path d="M26.52,50.85 L43.02,50.85" stroke="#FF86B3" stroke-width="4.8" stroke-linecap="round"/><path d="M36.55,59.35 L45.55,59.35" stroke="#FF86B3" stroke-width="4.8" stroke-linecap="round"/></g></svg>`;

const LEGAL_STYLE = `<style>
:root{color-scheme:light dark}
body{margin:0;background:#F4F7FC;color:#0F172A;font:15px/1.65 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;padding:28px 16px}
@media (prefers-color-scheme:dark){body{background:#090E1A;color:#F1F5F9}.box{background:#111827;border-color:#24324B;box-shadow:0 24px 60px rgba(0,0,0,.45)}p,li{color:#CBD5E1}.muted{color:#94A3B8}.top-brand{border-color:#24324B}}
.box{max-width:760px;margin:0 auto;background:#FFFFFF;border:1px solid #E2E8F0;border-radius:20px;padding:30px;box-shadow:0 16px 40px rgba(15,23,42,.06)}
.top-brand{display:flex;align-items:center;justify-content:space-between;gap:12px;padding-bottom:18px;margin-bottom:20px;border-bottom:1px solid #E2E8F0}
.brand-l{display:inline-flex;align-items:center;gap:10px;font-weight:800;font-size:18px;color:inherit;text-decoration:none}
h1{margin:0 0 12px;font-size:24px;line-height:1.25}
h2{font-size:17px;margin:24px 0 6px}
p,li{color:#475569}ul,ol{padding-left:20px}
a{color:#2563EB;text-decoration:none;font-weight:600}a:hover{text-decoration:underline}
.tag{display:inline-block;padding:4px 11px;border-radius:999px;background:#D6336F1F;color:#D6336F;font-size:12px;font-weight:700;letter-spacing:.04em;margin-bottom:10px}
.muted{font-size:13px;color:#64748B}
.cta{display:inline-flex;align-items:center;gap:8px;margin-top:16px;background:#D6336F;color:#fff !important;padding:12px 22px;border-radius:12px;font-weight:700;text-decoration:none !important}
.cta:hover{background:#E14C86}
.cta-sec{display:inline-flex;align-items:center;gap:8px;margin-top:12px;margin-left:8px;background:transparent;border:1px solid #CBD5E1;color:inherit !important;padding:11px 18px;border-radius:12px;font-weight:600;text-decoration:none !important}
</style>`;

function contactLine(allowPortalLink = true) {
  const mail = String(env.SUPPORT_EMAIL || "").trim();
  if (mail) return `<p>Dúvidas ou pedidos sobre seus dados: <a href="mailto:${mail}">${mail}</a>.</p>`;
  return allowPortalLink
    ? `<p>Dúvidas ou pedidos sobre seus dados: pelo próprio aplicativo em <strong>Conta › Ajuda</strong> ou no portal web em <a href="/conta">Minha Conta</a>.</p>`
    : `<p>Dúvidas ou pedidos sobre seus dados: pelo próprio aplicativo em <strong>Conta › Ajuda</strong>.</p>`;
}

function deleteAccountPage(event) {
  const base = publicBaseUrl(event);
  const body = `<!DOCTYPE html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Excluir conta — Ligeirinho</title><meta name="description" content="Saiba como excluir permanentemente sua conta e seus dados do aplicativo Ligeirinho conforme a LGPD."><link rel="canonical" href="${base}/excluir-conta">${LEGAL_STYLE}</head>
  <body><div class="box"><div class="top-brand"><a class="brand-l" href="/">${BRAND_MARK_SVG}<span>Ligeirinho</span></a><a href="/conta">Minha Conta →</a></div>
  <span class="tag">PRIVACIDADE & LGPD</span><h1>Exclusão de conta — Ligeirinho</h1>
  <p>Você pode apagar sua conta e seus dados a qualquer momento, pelo <strong>portal web</strong> ou pelo próprio <strong>aplicativo</strong>:</p>
  <ol><li><strong>Pelo site:</strong> acesse <a href="/conta">/conta</a>, entre na sua conta, abra <strong>Perfil & Segurança</strong> e toque em <strong>Excluir minha conta</strong>.</li>
  <li><strong>Pelo celular:</strong> abra o <strong>Ligeirinho</strong>, toque em <strong>Minha conta › Privacidade e conta › Excluir minha conta</strong> e confirme.</li></ol>
  <p><strong>O que é apagado:</strong> na hora, nome, sobrenome, data de nascimento, gênero, senha e sessões; em até 1 dia, as cópias guardadas na conta (áreas do mapa, ajustes, favoritos, histórico de corridas e ganhos e registros de diagnóstico).</p>
  <p><strong>O que fica guardado:</strong> só o e-mail, marcado como excluído, para impedir um novo período grátis com a mesma conta, e os registros de pagamento que a lei exige.</p>
  <p>Se você tiver assinatura ativa pela loja, cancele também na Google Play em <em>Pagamentos e assinaturas</em> para evitar novas cobranças.</p>
  ${contactLine()}
  <p><a href="/privacidade">Política de privacidade</a> · <a href="/conta">Ir para Minha Conta</a> · <a href="/">Página inicial</a></p></div></body></html>`;
  return publicCachedResponse(event, "text/html; charset=utf-8", body, {
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "strict-origin-when-cross-origin",
    "Content-Security-Policy": htmlHeaders["Content-Security-Policy"]
  }, "public, max-age=3600");
}

function privacyPage(event) {
  const base = publicBaseUrl(event);
  const body = `<!DOCTYPE html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Política de privacidade — Ligeirinho</title><meta name="description" content="Política de privacidade e proteção de dados (LGPD) do aplicativo Ligeirinho para motoristas de aplicativos."><link rel="canonical" href="${base}/privacidade">${LEGAL_STYLE}</head>
  <body><div class="box"><div class="top-brand"><a class="brand-l" href="/">${BRAND_MARK_SVG}<span>Ligeirinho</span></a><a href="/excluir-conta">Exclusão de conta →</a></div>
  <span class="tag">PRIVACIDADE & LGPD</span><h1>Política de privacidade — Ligeirinho</h1>
  <p class="muted">Última atualização: 06/12/2026</p>
  <p>O Ligeirinho é um aplicativo para motoristas de aplicativos de corrida. Ele analisa as ofertas de corrida que aparecem no celular do motorista e mostra se elas passam nos filtros que o próprio motorista configurou (valor, distância, áreas do mapa e outros). Esta página explica quais dados o app usa, para quê, e o que você pode fazer com eles.</p>
  <p>O Ligeirinho é um app independente e não tem vínculo com os aplicativos de corrida em que é usado.</p>

  <h2>1. Acessibilidade (leitura da tela)</h2>
  <p>O app usa o serviço de Acessibilidade do Android para:</p>
  <ul><li>ler as ofertas de corrida que aparecem na tela dos apps de corrida que você escolher no Ligeirinho (valor, distâncias, tempo, endereços de embarque e destino e nota do passageiro);</li>
  <li>quando você liga o aceite ou a recusa automática, tocar nos botões dessas ofertas de acordo com os seus filtros. Com o automático desligado, o app só mostra o resultado e você decide.</li></ul>
  <p>A tela só é analisada quando um dos apps escolhidos está aberto, e a leitura acontece no seu celular. O app não lê senhas nem mensagens. Você pode desligar a Acessibilidade quando quiser, nas configurações do Android.</p>

  <h2>2. Localização</h2>
  <p>Com a sua permissão, o app usa a localização do celular, inclusive em segundo plano enquanto o filtro está ligado, para calcular a distância e o tempo até o embarque das ofertas e conferir se o embarque está nas áreas que você marcou. Para calcular a rota com o trânsito, a sua posição é enviada ao nosso servidor, que faz o cálculo e não guarda a posição.</p>

  <h2>3. Microfone (comando por voz opcional e 100% offline)</h2>
  <p>O recurso <strong>Comando por voz</strong> vem desligado por padrão e só pede permissão de microfone (<code>RECORD_AUDIO</code>) se você decidir ativá-lo em <strong>Ajustes → Comando por voz</strong>. Quando ativo, o microfone abre apenas nos poucos segundos (~9,5 s) em que uma oferta aguarda a sua decisão, para reconhecer comandos curtos (“Aceitar” ou “Recusar”) com motor 100% offline no próprio celular. Nenhum áudio é gravado, armazenado nem enviado para servidores ou terceiros.</p>

  <h2>4. Dados da conta</h2>
  <ul><li><strong>Cadastro:</strong> nome, sobrenome, e-mail, data de nascimento e gênero; ou os dados básicos da sua conta Google, se você entrar com o Google.</li>
  <li><strong>Aparelho:</strong> um identificador do app no aparelho, o modelo do celular e a versão do app, para manter a licença presa à sua conta e evitar uso indevido.</li>
  <li><strong>Assinatura:</strong> o plano e o status do pagamento. O pagamento é processado pela loja oficial ou meio autorizado; não recebemos nem guardamos dados do seu cartão.</li></ul>

  <h2>5. O que fica guardado na sua conta</h2>
  <p>Para você não perder nada ao trocar de celular, o app guarda na sua conta: as áreas do mapa e os ajustes do filtro, os favoritos, e o histórico de corridas e ganhos que você registra (com valor, data e endereços de embarque e destino).</p>

  <h2>6. Endereços das ofertas</h2>
  <p>Para conferir se um endereço está dentro das suas áreas e calcular a rota, o app envia o endereço da oferta ao nosso servidor, que consulta serviços de mapa e devolve o resultado. Esses endereços não ficam ligados à sua conta.</p>

  <h2>7. Com quem compartilhamos</h2>
  <p>Não vendemos seus dados. Usamos apenas fornecedores necessários para o app funcionar: Amazon Web Services (servidor, armazenamento e mapas) e Google (login com Google e pagamentos pela Google Play). Também podemos fornecer dados quando a lei exigir.</p>

  <h2>8. Segurança e prazo</h2>
  <p>Os dados trafegam com criptografia (HTTPS) e ficam em servidores na região de São Paulo. Guardamos os dados enquanto a conta existir. Registros de diagnóstico só são enviados quando essa opção está ligada no app (a versão da Google Play não envia).</p>

  <h2>9. Seus direitos e exclusão</h2>
  <p>Você pode ver, baixar suas cópias, corrigir seus dados e apagar sua conta a qualquer momento diretamente no aplicativo. Veja o que é apagado e como solicitar em <a href="/excluir-conta">Exclusão de conta</a>.</p>
  ${contactLine(false)}
  <p><a href="/excluir-conta">Exclusão de conta</a> · <a href="/">Página inicial</a></p></div></body></html>`;
  return publicCachedResponse(event, "text/html; charset=utf-8", body, {
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "strict-origin-when-cross-origin",
    "Content-Security-Policy": htmlHeaders["Content-Security-Policy"]
  }, "public, max-age=3600");
}

function paymentReturnPage(event) {
  const qp = event?.queryStringParameters || {};
  const st = String(qp.status || "").toLowerCase();
  const fromWeb = String(qp.from || "").toLowerCase() === "web";
  const approved = st === "approved";
  const pending = st === "pending" || st === "in_process";
  const tag = approved ? "PAGAMENTO CONFIRMADO" : pending ? "PAGAMENTO PENDENTE" : "PAGAMENTO NÃO CONCLUÍDO";
  const title = approved ? "Pagamento aprovado!" : pending ? "Aguardando confirmação" : "Pagamento cancelado ou recusado";
  const desc = approved
    ? (fromWeb
        ? "Seu plano foi ativado na sua conta Ligeirinho e já sincroniza automaticamente com o celular."
        : "Seu plano será ativado automaticamente no Ligeirinho. Toque no botão abaixo se o app não abrir sozinho.")
    : pending
      ? "Assim que o Mercado Pago confirmar o pagamento, seu acesso será liberado automaticamente."
      : "Nenhuma cobrança foi concluída. Volte para tentar novamente ou escolher Pix.";
  const autoScript = approved && !fromWeb
    ? `<script>setTimeout(function(){location.href="ligeirinho://pagamento/retorno";},600);</script>`
    : "";
  const buttons = fromWeb
    ? `<a class="cta" href="/conta">Voltar para Minha Conta</a><a class="cta-sec" href="ligeirinho://pagamento/retorno">Abrir no aplicativo</a>`
    : `<a class="cta" href="ligeirinho://pagamento/retorno">Voltar para o Ligeirinho</a><a class="cta-sec" href="/conta">Abrir Minha Conta no site</a>`;
  const body = `<!DOCTYPE html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex,nofollow"><title>${title} — Ligeirinho</title>${LEGAL_STYLE}</head>
  <body><div class="box"><div class="top-brand"><a class="brand-l" href="/">${BRAND_MARK_SVG}<span>Ligeirinho</span></a></div>
  <span class="tag">${tag}</span><h1>${title}</h1><p>${desc}</p>
  <div>${buttons}</div></div>${autoScript}</body></html>`;
  return { statusCode: 200, headers: htmlHeaders, body };
}

// ---------------------------------------------------------------- portal web (/conta, /entrar, /web/api/*)
const webHeaders = (event) => Object.fromEntries(Object.entries(event?.headers || {}).map(([k, v]) => [k.toLowerCase(), String(v || "")]));

async function issueWebSession(user, priv, now = Date.now()) {
  return signTokenAsync({ typ: "web", sub: user.sub, sv: user.sessionVersion || 0, iat: now, exp: now + WEB_SESSION_TTL }, priv);
}

async function webSessionFrom(event, body, pub, now = Date.now()) {
  const h = webHeaders(event);
  const auth = h.authorization || "";
  const tok = (auth.toLowerCase().startsWith("bearer ") ? auth.slice(7).trim() : "") || h["x-web-session"] || String(body?.webSession || "");
  const s = verifyToken(tok, pub, "web", now);
  if (!s) return { err: fail(401, "SESSION_INVALID", "Sua sessão expirou. Entre novamente.") };
  const user = await store.getUser(s.sub);
  if (!user || user.deleted) return { err: fail(401, "SESSION_INVALID", "Sessão inválida. Entre novamente.") };
  if ((s.sv || 0) !== (user.sessionVersion || 0)) return { err: fail(401, "SESSION_INVALID", "Sua sessão foi encerrada. Entre novamente.") };
  if (user.blocked) return { err: fail(403, "ACCOUNT_BLOCKED", user.blockReason || "Conta bloqueada") };
  if (user.pending) return { err: fail(403, "EMAIL_NOT_VERIFIED", "Confirme seu e-mail antes de continuar.") };
  return { s, user };
}

async function buildWebUserPayload(user, now = Date.now()) {
  const day = new Date(now - 3 * 3_600_000).toISOString().slice(0, 10);
  const [cfg, versions, trafficUsed, geoUsed, backups, dev] = await Promise.all([
    store.getAppConfig(),
    store.listVersions(),
    store.getQuota(user.sub, day).catch(() => 0),
    store.getGeoQuota(user.sub, day).catch(() => 0),
    store.listBackups(user.sub).catch(() => []),
    user.activeDevice ? store.getDevice(user.activeDevice).catch(() => null) : Promise.resolve(null)
  ]);
  const st = computeStatus(user, now);
  const lim = planLimits(cfg, st.plan);
  const liveApk = versions.filter((v) => v.active && v.uploaded).sort((a, b) => b.versionCode - a.versionCode)[0] || null;
  const email = String(user.email || "").toLowerCase();
  const isAdmin = !user.pending && user.emailVerified !== false && adminEmails().includes(email);
  const noticeRaw = user.notice?.text ? user.notice : (cfg.notice?.text ? cfg.notice : null);
  return {
    ok: true,
    account: {
      sub: user.sub,
      email: user.email,
      name: [user.firstName, user.lastName].filter(Boolean).join(" ") || user.name || "",
      firstName: user.firstName || "",
      lastName: user.lastName || "",
      birthDate: user.birthDate || "",
      gender: user.gender || "",
      provider: user.google ? "google" : "email",
      hasPassword: !!user.passwordHash,
      emailVerified: user.emailVerified !== false,
      profileComplete: profileComplete(user),
      isAdmin,
      createdAt: user.createdAt || null,
      lastSeenAt: user.lastSeenAt || null,
      lastAppVersion: user.lastAppVersion || 0
    },
    status: st.status,
    plan: st.plan || null,
    until: st.until || null,
    lifetime: !!user.lifetime,
    trialUsed: !!user.trialUsed,
    quotas: {
      day,
      tier: lim.tier,
      trafficUsed: Number(trafficUsed) || 0,
      trafficLimit: lim.trafficDailyLimit,
      geoUsed: Number(geoUsed) || 0,
      geoLimit: lim.geocodeDailyLimit
    },
    device: user.activeDevice ? {
      linked: true,
      idTail: String(user.activeDevice).slice(-6),
      model: dev?.model || "Android",
      lastSeen: dev?.lastSeen || user.lastSeenAt || null
    } : { linked: false },
    backups: backups.map((b) => ({
      kind: b.kind,
      size: b.size || 0,
      updatedAt: b.updatedAt || b.at || null,
      meta: b.meta || "",
      url: b.key ? (presign("GET", b.key, 900, new Date(now), process.env, `ligeirinho-${b.kind}.gz`) || "") : ""
    })),
    notice: noticeRaw ? { id: String(noticeRaw.id || noticeRaw.at || ""), text: String(noticeRaw.text).slice(0, 500) } : null,
    maintenance: cfg.maintenance?.on ? (cfg.maintenance.message || "App em manutenção rápida.") : null,
    pricing: pricing(cfg),
    mpEnabled: !!String(env.MERCADOPAGO_ACCESS_TOKEN || "").trim(),
    update: {
      hasApk: !!liveApk,
      latestVersionCode: liveApk?.versionCode || 0,
      latestVersionName: liveApk?.versionName || "",
      size: liveApk?.size || 0,
      notes: liveApk?.notes || ""
    }
  };
}

async function routeWebConfig() {
  const [cfg, versions] = await Promise.all([store.getAppConfig(), store.listVersions()]);
  const liveApk = versions.filter((v) => v.active && v.uploaded).sort((a, b) => b.versionCode - a.versionCode)[0] || null;
  const googleClientId = String(env.GOOGLE_CLIENT_IDS || "").split(",").map((s) => s.trim()).filter(Boolean)[0] || "";
  return json(200, {
    ok: true,
    pricing: pricing(cfg),
    mpEnabled: !!String(env.MERCADOPAGO_ACCESS_TOKEN || "").trim(),
    googleClientId,
    update: {
      hasApk: !!liveApk,
      latestVersionCode: liveApk?.versionCode || 0,
      latestVersionName: liveApk?.versionName || "",
      size: liveApk?.size || 0,
      notes: liveApk?.notes || ""
    }
  });
}

async function finishWebLogin(user, via, now = Date.now()) {
  const { priv } = keys();
  const [session, payload] = await Promise.all([
    issueWebSession(user, priv, now),
    buildWebUserPayload(user, now)
  ]);
  await store.log(user.sub, "login web", { via });
  return json(200, { ...payload, session });
}

async function routeWebLogin(body, event, now = Date.now()) {
  const email = cleanEmail(body?.email);
  const ip = reqIpKey(event);
  if (!emailOk(email) || !body?.password) return fail(400, "BAD_REQUEST", "Informe e-mail e senha");
  if (await tooManyFailures("weblogin:" + email, now) || (ip && await tooManyFailures("webloginip:" + ip, now, 25))) {
    return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora ou use \"Esqueci a senha\".");
  }
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  if (!user || user.deleted || !user.passwordHash || !checkPassword(body.password, user.passwordHash)) {
    await store.countFailure(failKey("weblogin:" + email, now));
    if (ip) await store.countFailure(failKey("webloginip:" + ip, now));
    const hint = user && !user.deleted && !user.passwordHash
      ? " Sua conta foi criada pelo Google: entre com Google ou crie uma senha em \"Esqueci a senha\"."
      : "";
    return fail(401, "BAD_LOGIN", "E-mail ou senha incorretos." + hint);
  }
  if (user.blocked) return fail(403, "ACCOUNT_BLOCKED", user.blockReason || "Conta bloqueada");
  if (user.pending || user.emailVerified === false) {
    const cfg = await store.getAppConfig();
    if (emailVerifyRequired(cfg) || adminEmails().includes(email)) {
      const r = await issueCode(email, "verify", now);
      return json(403, { ok: false, code: "EMAIL_NOT_VERIFIED", message: "Confirme seu e-mail com o código enviado.", email, emailSent: r.sent, testCode: r.code });
    }
    user.pending = false;
    user.emailVerified = true;
    await store.putUser(user);
  }
  return finishWebLogin(user, "senha", now);
}

async function routeWebGoogle(body, now = Date.now()) {
  if (!body?.idToken) return fail(400, "BAD_REQUEST", "Token Google ausente");
  const g = await verifyGoogleIdToken(body.idToken);
  if (!g) return fail(401, "GOOGLE_INVALID", "Não foi possível confirmar sua conta Google");
  const sub = (await subForEmail(g.email)) || g.sub;
  let user = await store.getUser(sub);
  if (user && (user.adminBanned || (user.blocked && !user.selfDeleted))) {
    return fail(403, "ACCOUNT_BLOCKED", user.blockReason || "Conta bloqueada");
  }
  if (user?.deleted) user = reviveDeletedUser(user, now);
  const isNew = !user;
  user = user || { sub, createdAt: now, trialUsed: false };
  user.email = g.email;
  user.canonicalEmail = canonicalEmail(g.email);
  if (g.name && !user.firstName) {
    const parts = cleanName(g.name).split(" ");
    user.firstName = parts.shift() || "";
    user.lastName = user.lastName || parts.join(" ");
  }
  const wasUnverified = user.pending || user.emailVerified === false;
  user.google = true;
  user.pending = false;
  user.emailVerified = true;
  user.deleted = false;
  user.selfDeleted = false;
  user.blocked = false;
  user.blockReason = "";
  if (wasUnverified) {
    user.passwordHash = undefined;
    user.sessionVersion = (user.sessionVersion || 0) + 1;
  }
  if (body?.refCode && !user.referredBy && !user.firstPaidAt && (isNew || (now - (user.createdAt || now)) <= REFERRAL_CLAIM_WINDOW_MS)) {
    await tryAttributeReferral(user, body.refCode, body?.refSource || "web_url", "", now).catch(() => {});
  }
  await store.putUser(user);
  await store.linkEmail(g.email, sub);
  await store.linkCanonicalEmail(user.canonicalEmail, sub);
  return finishWebLogin(user, isNew ? "google (novo)" : "google", now);
}

async function routeWebRegister(body, event, now = Date.now()) {
  const email = cleanEmail(body?.email);
  const ip = reqIpKey(event);
  if (!emailOk(email)) return fail(400, "BAD_EMAIL", "E-mail inválido");
  if (isDisposableEmail(email)) return fail(400, "DISPOSABLE_EMAIL", "Use um e-mail pessoal válido (e-mails temporários não são permitidos).");
  if (await tooManyFailures("reg:" + email, now) || (ip && await tooManyFailures("regip:" + ip, now, 15))) {
    return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora.");
  }
  const pw = String(body?.password || "");
  if (pw.length < 8) return fail(400, "WEAK_PASSWORD", "A senha precisa ter 8 caracteres ou mais");
  if (pw.length > MAX_PASSWORD_LEN) return fail(400, "WEAK_PASSWORD", "Senha muito longa (máx. 128 caracteres)");
  const v = validateWebProfile(body, now);
  if (v.error) return fail(400, "BAD_PROFILE", v.error);

  const canon = canonicalEmail(email);
  const existingSub = await subForEmail(email);
  const existing = existingSub ? await store.getUser(existingSub) : null;
  if (existing && (existing.adminBanned || (existing.blocked && !existing.selfDeleted))) {
    return fail(403, "ACCOUNT_BLOCKED", existing.blockReason || "Conta bloqueada");
  }
  if (existing && !existing.pending && !existing.deleted) {
    return fail(409, "EMAIL_EXISTS", "Já existe uma conta com este e-mail. Entre com sua senha ou use \"Esqueci a senha\".");
  }
  const cfg = await store.getAppConfig();
  const mustVerify = emailVerifyRequired(cfg) || adminEmails().includes(email);
  const isFresh = !existing;
  const user = existing?.deleted
    ? reviveDeletedUser(existing, now)
    : (existing || { sub: "u-" + crypto.randomBytes(8).toString("hex"), createdAt: now, trialUsed: false });
  if (isFresh) {
    const claimed = await store.claimEmailLink(email, user.sub);
    if (!claimed) {
      return fail(409, "EMAIL_EXISTS", "Já existe uma conta com este e-mail. Entre com sua senha ou use \"Esqueci a senha\".");
    }
    const canonClaimed = await store.claimCanonicalEmailLink(canon, user.sub);
    if (!canonClaimed) {
      return fail(409, "EMAIL_EXISTS", "Já existe uma conta com este e-mail. Entre com sua senha ou use \"Esqueci a senha\".");
    }
  }
  Object.assign(user, v.profile, {
    email,
    canonicalEmail: canon,
    pending: mustVerify,
    emailVerified: !mustVerify,
    deleted: false,
    selfDeleted: false,
    blocked: false,
    blockReason: "",
    passwordHash: hashPassword(pw)
  });
  if (body?.refCode && !user.referredBy && !user.firstPaidAt) {
    await tryAttributeReferral(user, body.refCode, body?.refSource || "web_url", "", now).catch(() => {});
  }
  await store.putUser(user);
  if (!isFresh) {
    await store.linkEmail(email, user.sub);
    await store.linkCanonicalEmail(canon, user.sub);
  }
  await store.countFailure(failKey("reg:" + email, now));
  if (ip) await store.countFailure(failKey("regip:" + ip, now));

  if (!mustVerify) {
    const { priv } = keys();
    const [session, payload] = await Promise.all([
      issueWebSession(user, priv, now),
      buildWebUserPayload(user, now)
    ]);
    await store.log(user.sub, "cadastro web", { emailVerifySkipped: true });
    return json(200, { ...payload, needVerify: false, emailSent: false, session });
  }
  const r = await issueCode(email, "verify", now);
  await store.log(user.sub, "cadastro web", { emailSent: r.sent });
  return json(200, { ok: true, needVerify: true, email, emailSent: r.sent, testCode: r.code });
}

async function routeWebVerify(body, now = Date.now()) {
  const email = cleanEmail(body?.email);
  if (!emailOk(email)) return fail(400, "BAD_EMAIL", "E-mail inválido");
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  if (!user || user.deleted) return fail(404, "NOT_FOUND", "Conta não encontrada");
  const err = await checkCode(email, "verify", body?.code, now);
  if (err) return fail(401, "CODE_INVALID", err);
  user.pending = false;
  user.emailVerified = true;
  await store.putUser(user);
  return finishWebLogin(user, "verificacao", now);
}

async function routeWebReset(body, now = Date.now()) {
  const email = cleanEmail(body?.email);
  if (!emailOk(email)) return fail(400, "BAD_EMAIL", "E-mail inválido");
  const pw = String(body?.password || "");
  if (pw.length < 8) return fail(400, "WEAK_PASSWORD", "A senha precisa ter 8 caracteres ou mais");
  if (pw.length > MAX_PASSWORD_LEN) return fail(400, "WEAK_PASSWORD", "Senha muito longa (máx. 128 caracteres)");
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  if (!user || user.deleted) return fail(401, "CODE_INVALID", "Código errado");
  if (user.blocked) return fail(403, "ACCOUNT_BLOCKED", user.blockReason || "Conta bloqueada");
  const err = await checkCode(email, "reset", body?.code, now);
  if (err) return fail(401, "CODE_INVALID", err);
  user.passwordHash = hashPassword(pw);
  user.pending = false;
  user.emailVerified = true;
  user.sessionVersion = (user.sessionVersion || 0) + 1;
  await store.putUser(user);
  await store.log(sub, "senha trocada (web)", {});
  return finishWebLogin(user, "reset", now);
}

async function routeWebMe(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  return json(200, await buildWebUserPayload(r.user, now));
}

async function routeWebAdminSession() {
  // Auto-elevacao webSession -> adminSession removida: login admin deve passar por /admin/api/login ou /v1/admin/session
  return fail(403, "ADMIN_LOGIN_REQUIRED", "O acesso ao painel exige login direto em /admin.");
}

async function routeWebProfile(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  const v = validateWebProfile(body, now);
  if (v.error) return fail(400, "BAD_PROFILE", v.error);
  const user = { ...r.user, ...v.profile, name: `${v.profile.firstName} ${v.profile.lastName}`.trim() };
  await store.putUser(user);
  return json(200, await buildWebUserPayload(user, now));
}

async function routeWebPassword(body, event, now = Date.now()) {
  const { priv, pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  const newPw = String(body?.newPassword || "");
  if (newPw.length < 8) return fail(400, "WEAK_PASSWORD", "A nova senha precisa ter 8 caracteres ou mais");
  if (newPw.length > MAX_PASSWORD_LEN) return fail(400, "WEAK_PASSWORD", "Senha muito longa (máx. 128 caracteres)");
  if (r.user.passwordHash && !checkPassword(String(body?.currentPassword || ""), r.user.passwordHash)) {
    return fail(401, "BAD_PASSWORD", "Senha atual incorreta");
  }
  const user = {
    ...r.user,
    passwordHash: hashPassword(newPw),
    sessionVersion: (r.user.sessionVersion || 0) + 1
  };
  await store.putUser(user);
  await store.log(user.sub, "senha alterada (web)", {});
  const [session, payload] = await Promise.all([
    issueWebSession(user, priv, now),
    buildWebUserPayload(user, now)
  ]);
  return json(200, { ...payload, session, message: "Senha atualizada com sucesso!" });
}

async function routeWebCoupon(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  const res = await redeemCouponForUser(r.user, body?.code, event, now, r.user.activeDevice || "");
  if (res.err) return res.err;
  return json(200, { ...(await buildWebUserPayload(res.user, now)), redeemed: true, couponMessage: res.couponMessage });
}

async function routeWebMpPreview(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  return previewMpCouponForUser(r.user, body, event, now, r.user.activeDevice || "");
}

async function routeWebMpCreate(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  return createMpOrderForUser(r.user, body, event, now, { fromWeb: true, did: r.user.activeDevice || "" });
}

async function routeWebMpStatus(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  const res = await reconcileMpOrderForUser(r.user, body?.orderId, now);
  if (res.err) return res.err;
  return json(200, { ...(await buildWebUserPayload(res.freshUser, now)), orderId: res.order.id, orderStatus: res.orderStatus });
}

async function routeWebDeviceUnlink(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  const prev = r.user.activeDevice || "";
  const user = { ...r.user, activeDevice: "" };
  await store.putUser(user);
  if (prev) await store.deletePushToken(user.sub, prev).catch(() => {});
  await store.log(user.sub, "aparelho desvinculado (web)", { prevDid: prev ? prev.slice(-6) : "" });
  return json(200, { ...(await buildWebUserPayload(user, now)), unlinked: true });
}

async function routeWebDeleteAccount(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  if (String(body?.confirm || "").trim().toUpperCase() !== "EXCLUIR") {
    return fail(400, "CONFIRM_REQUIRED", "Digite EXCLUIR para confirmar a exclusão permanente.");
  }
  if (r.user.passwordHash && !checkPassword(String(body?.password || ""), r.user.passwordHash)) {
    return fail(401, "BAD_PASSWORD", "Senha incorreta.");
  }
  const u = {
    ...r.user,
    deleted: true,
    selfDeleted: true,
    deletedAt: now,
    blocked: true,
    blockReason: "Conta excluída pelo usuário",
    firstName: "",
    lastName: "",
    birthDate: "",
    gender: "",
    name: "",
    passwordHash: undefined,
    lastPurchaseToken: undefined,
    activeDevice: "",
    adminNote: "",
    notice: null,
    commands: [],
    lastUsageAt: undefined,
    lastUsageSummary: undefined,
    trialUsed: true,
    sessionVersion: (r.user.sessionVersion || 0) + 1
  };
  await store.putUser(u);
  await store.deletePushTokensForUser(u.sub).catch(() => 0);
  await store.deleteAllUsage(u.sub);
  if (r.user.email) {
    await store.delCode(r.user.email, "verify").catch(() => {});
    await store.delCode(r.user.email, "reset").catch(() => {});
  }
  const removed = await deleteUserFiles(u.sub);
  await store.log(u.sub, "conta excluida pelo usuario (web)", { arquivos: removed });
  return json(200, { ok: true, deleted: true });
}

// ---------------------------------------------------------------- endpoints de indicacao (/v1/referral/* e /web/api/referral/*) e comunidade
async function buildReferralMePayload(user, event, now = Date.now()) {
  const code = await ensureUserReferralCode(user, now);
  const [wallet, rawRefs, rawPayouts] = await Promise.all([
    store.getWallet(user.sub),
    store.listReferralsByReferrer(user.sub, 100),
    store.listPayoutsByUser(user.sub, 50)
  ]);
  const pkg = env.PLAY_PACKAGE_NAME || "com.ligeirinho.filtrocorridas";
  const playShareUrl = `https://play.google.com/store/apps/details?id=${encodeURIComponent(pkg)}&referrer=${encodeURIComponent(`utm_source=ref&utm_content=${code}`)}`;
  const webShareUrl = `${publicBaseUrl(event)}/conta?ref=${encodeURIComponent(code)}`;
  const canClaimReferralCode = !user.referredBy && !user.firstPaidAt && (now - (user.createdAt || now)) <= REFERRAL_CLAIM_WINDOW_MS;

  const referrals = await Promise.all(rawRefs.map(async (r) => {
    const buyer = await store.getUser(r.buyerSub).catch(() => null);
    return {
      id: r.id || r.buyerSub,
      buyerLabel: maskBuyerLabel(buyer),
      status: r.status || "signup",
      plan: r.plan || null,
      commissionCents: Number(r.commissionCents) || 0,
      createdAt: r.createdAt || 0,
      paidAt: r.paidAt || null,
      availableAt: r.availableAt || null
    };
  }));

  const signups = rawRefs.length;
  const paidList = rawRefs.filter((r) => r.status === "pending_hold" || r.status === "available");
  const paid = paidList.length;
  const proCount = paidList.filter((r) => isProPlan(r.plan)).length;
  const conversionPct = signups > 0 ? Math.round((paid / signups) * 1000) / 10 : 0;

  const payouts = rawPayouts.map((p) => ({
    id: p.id,
    amountCents: Number(p.amountCents) || 0,
    pixType: p.pixType || "",
    pixKeyMasked: maskPixKey(p.pixKey, p.pixType),
    status: p.status || "requested",
    requestedAt: p.requestedAt || 0,
    resolvedAt: p.resolvedAt || null,
    note: p.note || "",
    receiptRef: p.receiptRef || ""
  }));

  return {
    ok: true,
    code,
    playShareUrl,
    webShareUrl,
    commissionPct: REFERRAL_COMMISSION_PCT,
    friendBonusDays: REFERRAL_FRIEND_BONUS_DAYS,
    minPayoutCents: REFERRAL_MIN_PAYOUT_CENTS,
    holdDaysPlayPix: REFERRAL_HOLD_DAYS_PLAY_PIX,
    holdDaysCard: REFERRAL_HOLD_DAYS_CARD,
    canClaimReferralCode,
    referredByCode: user.referredByCode || null,
    wallet: {
      availableCents: wallet.availableCents,
      pendingCents: wallet.pendingCents,
      paidCents: wallet.paidCents,
      daysClaimed: wallet.daysClaimed,
      openPayoutId: wallet.openPayoutId || null
    },
    daysOptions: REFERRAL_DAYS_OPTIONS,
    stats: { signups, paid, proCount, conversionPct },
    referrals,
    payouts
  };
}

async function claimReferralCodeForUser(user, did, body, event, now = Date.now()) {
  const ip = reqIpKey(event);
  if (await tooManyFailures("refclaim:" + user.sub, now, 10) || (ip && await tooManyFailures("refclaimip:" + ip, now, 20))) {
    return { err: fail(429, "TOO_MANY", "Muitas tentativas. Espere um pouco.") };
  }
  const rawCode = body?.refCode || body?.code || "";
  const code = cleanRefCode(rawCode);
  if (!code) return { err: fail(400, "BAD_REQUEST", "Informe o código de indicação") };
  if (user.referredBy) return { err: fail(409, "ALREADY_REFERRED", "Sua conta já possui um código de indicação vinculado.") };
  if (user.firstPaidAt) return { err: fail(409, "ALREADY_PAID", "O código de indicação só pode ser inserido antes da primeira assinatura.") };
  if (now - (user.createdAt || 0) > REFERRAL_CLAIM_WINDOW_MS) {
    return { err: fail(403, "CLAIM_WINDOW_EXPIRED", "O prazo de 72 horas após o cadastro para inserir um código expirou.") };
  }
  const effDid = did || user.activeDevice || "";
  const updated = { ...user };
  const att = await tryAttributeReferral(updated, code, "claim_code", effDid, now);
  if (!att.ok) {
    await store.countFailure(failKey("refclaim:" + user.sub, now));
    if (ip) await store.countFailure(failKey("refclaimip:" + ip, now));
    if (att.code === "SELF_REFERRAL") {
      return { err: fail(400, "SELF_REFERRAL", "Não é permitido usar o próprio código ou código de um aparelho compartilhado.") };
    }
    return { err: fail(404, "REF_NOT_FOUND", "Código de indicação não encontrado.") };
  }
  let bonusDaysGranted = 0;
  if (!updated.referralTrialBonusApplied && (updated.trialEndsAt || 0) > now) {
    const dev = effDid ? await store.getDevice(effDid) : null;
    if (dev?.trialBy === updated.sub) {
      updated.trialEndsAt += REFERRAL_FRIEND_BONUS_DAYS * DAY;
      updated.referralTrialBonusApplied = true;
      bonusDaysGranted = REFERRAL_FRIEND_BONUS_DAYS;
    }
  }
  await store.putUser(updated);
  await store.log(updated.sub, "indicacao_vinculada", { code: att.code, referrerSub: att.referrerSub, bonusDaysGranted });
  return { user: updated, code: att.code, bonusDaysGranted };
}

async function claimReferralDaysForUser(user, body, now = Date.now()) {
  const optionId = String(body?.optionId || "");
  const opt = REFERRAL_DAYS_OPTIONS.find((o) => o.id === optionId);
  if (!opt) return { err: fail(400, "INVALID_OPTION", "Opção de troca inválida.") };
  const debit = await store.walletDebitForDays(user.sub, opt.costCents, opt.days, now);
  if (!debit.ok) {
    if (debit.code === "WALLET_LOCKED") {
      return { err: fail(403, "WALLET_LOCKED", "Sua carteira está temporariamente bloqueada devido a um estorno recente.") };
    }
    return { err: fail(400, "INSUFFICIENT_BALANCE", "Saldo disponível insuficiente para esta troca.") };
  }
  const updated = { ...user };
  let deferredViaPlay = false;
  if (updated.lastPurchaseToken && env.PLAY_PACKAGE_NAME) {
    const defRes = await deferGoogleSubscription(updated.lastPurchaseToken, opt.days).catch(() => ({ ok: false }));
    if (defRes.ok) {
      deferredViaPlay = true;
      const targetUntil = defRes.newExpiryMs || (Math.max(now, updated.paidUntil || 0, updated.trialEndsAt || 0) + opt.days * DAY);
      updated.paidUntil = Math.max(updated.paidUntil || 0, targetUntil);
      if (opt.plan === "plano_pro" && updated.plan !== "vitalicio") updated.plan = "plano_pro";
    }
  }
  if (!deferredViaPlay) {
    const base = Math.max(now, updated.paidUntil || 0, updated.trialEndsAt || 0);
    updated.paidUntil = base + opt.days * DAY;
    updated.referralBonusMs = (Number(updated.referralBonusMs) || 0) + opt.days * DAY;
    if (updated.plan === "vitalicio") {
      // mantem vitalicio
    } else if (opt.plan === "plano_pro") {
      updated.plan = "plano_pro";
    } else if (!PAID_SUB_PLANS.has(updated.plan)) {
      updated.plan = opt.plan;
    }
  }
  await store.putUser(updated);
  await store.log(updated.sub, "indicacao_dias", { optionId: opt.id, days: opt.days, plan: opt.plan, costCents: opt.costCents, deferredViaPlay });
  await store.logFinancialAudit("days_claimed", {
    sub: updated.sub, optionId: opt.id, days: opt.days, plan: opt.plan, costCents: opt.costCents, deferredViaPlay
  }, now);
  return { user: updated, option: opt, deferredViaPlay, wallet: debit.wallet };
}

const VALID_PIX_TYPES = { cpf: "cpf", cnpj: "cnpj", email: "email", phone: "phone", telefone: "phone", celular: "phone", random: "random", aleatoria: "random" };

async function requestPayoutForUser(user, body, now = Date.now(), opts = { fromApp: false }) {
  if (opts?.fromApp && String(body?.dist || "").toLowerCase() === "play") {
    return fail(403, "PLAY_NO_PIX", "Resgate via Pix não está disponível nesta versão do app.");
  }
  const amountCents = Math.round(Number(body?.amountCents) || 0);
  if (!Number.isInteger(amountCents) || amountCents < REFERRAL_MIN_PAYOUT_CENTS) {
    return fail(400, "MIN_PAYOUT", `O valor mínimo para saque é R$ ${(REFERRAL_MIN_PAYOUT_CENTS / 100).toFixed(2).replace(".", ",")}.`);
  }
  const pixType = VALID_PIX_TYPES[String(body?.pixType || "").trim().toLowerCase()] || "";
  if (!pixType) return fail(400, "BAD_PIX_TYPE", "Tipo de chave Pix inválido.");
  const pixKey = cleanText(body?.pixKey, 120);
  if (pixKey.length < 4) return fail(400, "BAD_PIX_KEY", "Informe uma chave Pix válida.");
  const holderName = cleanText(body?.holderName, 80);
  if (holderName.length < 3) return fail(400, "BAD_HOLDER", "Informe o nome completo do titular.");
  const cpf = String(body?.cpf || "").replace(/\D/g, "");
  if (!/^\d{11}$/.test(cpf) || /^(\d)\1{10}$/.test(cpf)) {
    return fail(400, "BAD_CPF", "Informe um CPF válido com 11 dígitos.");
  }
  const idemKey = cleanId(body?.idempotencyKey || "").slice(0, 64);
  if (idemKey) {
    const existing = await store.getPayoutByIdemKey(user.sub, idemKey);
    if (existing) {
      const wallet = await store.getWallet(user.sub);
      return json(200, { ok: true, idempotent: true, payout: existing, wallet });
    }
  }
  const payoutId = "pay-" + crypto.randomBytes(8).toString("hex");
  const queueSk = `${String(now).padStart(13, "0")}#${payoutId}`;
  const payoutItem = {
    id: payoutId,
    sub: user.sub,
    amountCents,
    pixType,
    pixKey,
    holderName,
    cpf,
    status: "requested",
    queueSk,
    requestedAt: now,
    resolvedAt: null,
    resolvedBy: "",
    receiptRef: "",
    note: ""
  };
  const res = await store.walletReservePayout(user.sub, amountCents, payoutItem, queueSk, idemKey, now);
  if (!res.ok) {
    if (res.code === "IDEMPOTENT_DUPLICATE" && idemKey) {
      const existing = await store.getPayoutByIdemKey(user.sub, idemKey);
      const wallet = await store.getWallet(user.sub);
      if (existing) return json(200, { ok: true, idempotent: true, payout: existing, wallet });
    }
    if (res.code === "OPEN_PAYOUT_EXISTS") {
      return fail(409, "OPEN_PAYOUT_EXISTS", "Você já tem um pedido de saque em andamento. Aguarde a conclusão para pedir outro.");
    }
    if (res.code === "WALLET_LOCKED") {
      return fail(403, "WALLET_LOCKED", "Sua carteira está temporariamente bloqueada devido a um estorno recente.");
    }
    return fail(400, "INSUFFICIENT_BALANCE", "Saldo disponível insuficiente para este saque.");
  }
  await store.log(user.sub, "saque_solicitado", { payoutId, amountCents, pixType });
  await store.logFinancialAudit("payout_requested", { payoutId, sub: user.sub, amountCents, pixType, holderName }, now);
  return json(200, { ok: true, payout: res.payout, wallet: res.wallet });
}

async function routeReferralMe(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  return json(200, await buildReferralMePayload(r.user, event, now));
}

async function routeReferralClaimCode(body, event, now = Date.now()) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const res = await claimReferralCodeForUser(r.user, r.s.did, body, event, now);
  if (res.err) return res.err;
  const ch = normalizeChannel(body?.channel || body?.dist, res.user.lastChannel || res.user.lastDist);
  return json(200, {
    ...(await statusPayload(res.user, r.s.did, body?.appVersion, priv, ch)),
    referredByCode: res.code,
    bonusDaysGranted: res.bonusDaysGranted
  });
}

async function routeReferralClaimDays(body, now = Date.now()) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const res = await claimReferralDaysForUser(r.user, body, now);
  if (res.err) return res.err;
  const ch = normalizeChannel(body?.channel || body?.dist, res.user.lastChannel || res.user.lastDist);
  return json(200, {
    ...(await statusPayload(res.user, r.s.did, body?.appVersion, priv, ch)),
    option: res.option,
    deferredViaPlay: res.deferredViaPlay,
    wallet: res.wallet
  });
}

async function routeReferralPayout(body, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  return requestPayoutForUser(r.user, body, now, { fromApp: true });
}

async function routeWebReferralMe(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  return json(200, await buildReferralMePayload(r.user, event, now));
}

async function routeWebReferralClaimCode(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  const res = await claimReferralCodeForUser(r.user, r.user.activeDevice || "", body, event, now);
  if (res.err) return res.err;
  return json(200, {
    ...(await buildWebUserPayload(res.user, now)),
    referredByCode: res.code,
    bonusDaysGranted: res.bonusDaysGranted
  });
}

async function routeWebReferralClaimDays(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  const res = await claimReferralDaysForUser(r.user, body, now);
  if (res.err) return res.err;
  return json(200, {
    ...(await buildWebUserPayload(res.user, now)),
    option: res.option,
    deferredViaPlay: res.deferredViaPlay,
    wallet: res.wallet
  });
}

async function routeWebReferralPayout(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await webSessionFrom(event, body, pub, now);
  if (r.err) return r.err;
  return requestPayoutForUser(r.user, body, now, { fromApp: false });
}

async function routePushRegister(body, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const fcmToken = typeof body?.fcmToken === "string" ? body.fcmToken.trim() : "";
  if (fcmToken.length < 20 || fcmToken.length > 4096 || /[\s\r\n]/.test(fcmToken)) {
    return fail(400, "BAD_FCM_TOKEN", "Token de notificação inválido");
  }
  const dist = normalizeChannel(body?.channel || body?.dist, r.user.lastChannel || r.user.lastDist) || "sideload";
  const appVersion = Number(body?.appVersion) || r.user.lastAppVersion || 0;
  const st = computeStatus(r.user, now);
  await store.putPushToken({
    sub: r.user.sub,
    did: r.s.did,
    fcmToken,
    dist,
    appVersion,
    status: st.status,
    plan: st.plan || "",
    now
  });
  return json(200, { ok: true });
}

async function routePushUnregister(body) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  await store.deletePushToken(r.user.sub, r.s.did);
  return json(200, { ok: true });
}

async function routeLogout(body) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  await store.deletePushToken(r.user.sub, r.s.did).catch(() => {});
  await store.log(r.user.sub, "logout", { did: r.s.did });
  return json(200, { ok: true });
}

// ---------------------------------------------------------------- telemetria agregada de uso e prontidao BETA (zero PII)
export const USAGE_MAX_BYTES = 4096;
export const USAGE_ALLOWED_PLATFORMS = new Set([
  "uber",
  "99",
  "uber_delivery_beta",
  "99_food_beta",
  "99_options_beta",
  "ifood_beta",
  "indrive_beta",
  "keeta_beta",
  "urbano_norte_beta",
  "lady_driver_beta",
  "machine_wl_beta",
  "fabrica704_wl_beta"
]);
export const USAGE_ALLOWED_REASONS = new Set(["first_accept", "periodic", "shift_end"]);

function isValidUsageDate(raw) {
  if (typeof raw !== "string") return false;
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(raw.trim());
  if (!m) return false;
  const y = Number(m[1]), mo = Number(m[2]), d = Number(m[3]);
  if (y < 2024 || y > 2100 || mo < 1 || mo > 12 || d < 1 || d > 31) return false;
  const dt = new Date(Date.UTC(y, mo - 1, d));
  return dt.getUTCFullYear() === y && dt.getUTCMonth() === mo - 1 && dt.getUTCDate() === d;
}

function clampUsageInt(v, max) {
  const n = Number(v);
  if (!Number.isFinite(n) || n <= 0) return 0;
  return Math.min(max, Math.floor(n));
}

function computeUsageRollups(platforms) {
  let totalOffersSeen = 0;
  let totalOffersAcceptedAuto = 0;
  let totalOffersAcceptedManual = 0;
  let totalOffersRejected = 0;
  let betaParseOk = 0;
  let betaParseIncomplete = 0;
  let betaParseErrors = 0;
  for (const [k, p] of Object.entries(platforms || {})) {
    totalOffersSeen += clampUsageInt(p?.offersSeen, 50_000);
    totalOffersAcceptedAuto += clampUsageInt(p?.offersAcceptedAuto, 20_000);
    totalOffersAcceptedManual += clampUsageInt(p?.offersAcceptedManual, 20_000);
    totalOffersRejected += clampUsageInt(p?.offersRejected, 50_000);
    if (k.endsWith("_beta")) {
      betaParseOk += clampUsageInt(p?.betaParseOk, 50_000);
      betaParseIncomplete += clampUsageInt(p?.betaParseIncomplete, 50_000);
      betaParseErrors += clampUsageInt(p?.betaParseErrors, 50_000);
    }
  }
  return {
    totalOffersSeen,
    totalOffersAccepted: totalOffersAcceptedAuto + totalOffersAcceptedManual,
    totalOffersAcceptedAuto,
    totalOffersAcceptedManual,
    totalOffersRejected,
    betaParseOk,
    betaParseIncomplete,
    betaParseErrors
  };
}

/**
 * Sanitiza estritamente o resumo de uso diario (zero PII):
 * aceita somente campos tipados e allowlisted; descarta texto livre, enderecos, coordenadas e chaves desconhecidas.
 */
export function sanitizeUsageSummary(body, now = Date.now(), fallbackChannel = "sideload") {
  if (!body || typeof body !== "object" || Array.isArray(body)) {
    return { err: fail(400, "BAD_REQUEST", "Resumo de uso inválido") };
  }
  const rawDate = body.date === undefined || body.date === null || body.date === ""
    ? new Date(now - 3 * 3_600_000).toISOString().slice(0, 10)
    : String(body.date).trim();
  if (!isValidUsageDate(rawDate)) {
    return { err: fail(400, "BAD_DATE", "Data do resumo inválida (use AAAA-MM-DD)") };
  }
  const channel = normalizeChannel(body.channel || body.dist, fallbackChannel) || "sideload";
  const appVersion = clampUsageInt(body.appVersion, 1_000_000);
  const rawVeh = String(body.vehicle || "").trim().toLowerCase();
  const vehicle = (rawVeh === "carro" || rawVeh === "car") ? "carro" : "moto";
  const zonesEnabled = body.zonesEnabled === true;
  const onlineMinutes = clampUsageInt(body.onlineMinutes, 1440);
  const rawReason = String(body.reason || "").trim().toLowerCase();
  const reason = USAGE_ALLOWED_REASONS.has(rawReason) ? rawReason : "periodic";

  const platforms = {};
  if (body.platforms && typeof body.platforms === "object" && !Array.isArray(body.platforms)) {
    for (const [rawKey, rawStats] of Object.entries(body.platforms)) {
      const key = String(rawKey || "").trim().toLowerCase();
      if (!USAGE_ALLOWED_PLATFORMS.has(key)) continue;
      if (!rawStats || typeof rawStats !== "object" || Array.isArray(rawStats)) continue;
      const ocrP50Ms = clampUsageInt(rawStats.ocrP50Ms, 60_000);
      const rawP95 = clampUsageInt(rawStats.ocrP95Ms, 60_000);
      const ocrP95Ms = rawP95 > 0 ? Math.max(ocrP50Ms, rawP95) : ocrP50Ms;
      platforms[key] = {
        offersSeen: clampUsageInt(rawStats.offersSeen, 50_000),
        offersAcceptedAuto: clampUsageInt(rawStats.offersAcceptedAuto, 20_000),
        offersAcceptedManual: clampUsageInt(rawStats.offersAcceptedManual, 20_000),
        offersRejected: clampUsageInt(rawStats.offersRejected, 50_000),
        betaParseOk: clampUsageInt(rawStats.betaParseOk, 50_000),
        betaParseIncomplete: clampUsageInt(rawStats.betaParseIncomplete, 50_000),
        betaParseErrors: clampUsageInt(rawStats.betaParseErrors, 50_000),
        ocrP50Ms,
        ocrP95Ms
      };
    }
  }
  const rollups = computeUsageRollups(platforms);
  return {
    data: {
      date: rawDate,
      channel,
      appVersion,
      vehicle,
      zonesEnabled,
      onlineMinutes,
      reason,
      platforms,
      ...rollups
    }
  };
}

/** Mescla idempotentemente contadores diarios (max por contador -> reenvios duplicados nunca somam em dobro). */
export function mergeUsageDay(existing, incoming, now = Date.now()) {
  const prevPlatforms = (existing?.platforms && typeof existing.platforms === "object") ? existing.platforms : {};
  const nextPlatforms = (incoming?.platforms && typeof incoming.platforms === "object") ? incoming.platforms : {};
  const mergedPlatforms = {};
  const allKeys = new Set([...Object.keys(prevPlatforms), ...Object.keys(nextPlatforms)]);
  for (const key of allKeys) {
    if (!USAGE_ALLOWED_PLATFORMS.has(key)) continue;
    const a = prevPlatforms[key] || {};
    const b = nextPlatforms[key] || {};
    const p50 = clampUsageInt(b.ocrP50Ms, 60_000) || clampUsageInt(a.ocrP50Ms, 60_000);
    const p95Raw = clampUsageInt(b.ocrP95Ms, 60_000) || clampUsageInt(a.ocrP95Ms, 60_000);
    mergedPlatforms[key] = {
      offersSeen: Math.max(clampUsageInt(a.offersSeen, 50_000), clampUsageInt(b.offersSeen, 50_000)),
      offersAcceptedAuto: Math.max(clampUsageInt(a.offersAcceptedAuto, 20_000), clampUsageInt(b.offersAcceptedAuto, 20_000)),
      offersAcceptedManual: Math.max(clampUsageInt(a.offersAcceptedManual, 20_000), clampUsageInt(b.offersAcceptedManual, 20_000)),
      offersRejected: Math.max(clampUsageInt(a.offersRejected, 50_000), clampUsageInt(b.offersRejected, 50_000)),
      betaParseOk: Math.max(clampUsageInt(a.betaParseOk, 50_000), clampUsageInt(b.betaParseOk, 50_000)),
      betaParseIncomplete: Math.max(clampUsageInt(a.betaParseIncomplete, 50_000), clampUsageInt(b.betaParseIncomplete, 50_000)),
      betaParseErrors: Math.max(clampUsageInt(a.betaParseErrors, 50_000), clampUsageInt(b.betaParseErrors, 50_000)),
      ocrP50Ms: p50,
      ocrP95Ms: p95Raw > 0 ? Math.max(p50, p95Raw) : p50
    };
  }
  const rollups = computeUsageRollups(mergedPlatforms);
  return {
    date: incoming.date,
    channel: incoming.channel || existing?.channel || "sideload",
    appVersion: Math.max(clampUsageInt(existing?.appVersion, 1_000_000), clampUsageInt(incoming.appVersion, 1_000_000)),
    vehicle: incoming.vehicle || existing?.vehicle || "moto",
    zonesEnabled: incoming.zonesEnabled === true,
    onlineMinutes: Math.max(clampUsageInt(existing?.onlineMinutes, 1440), clampUsageInt(incoming.onlineMinutes, 1440)),
    reason: incoming.reason || existing?.reason || "periodic",
    platforms: mergedPlatforms,
    ...rollups,
    firstReportedAt: Number(existing?.firstReportedAt) || now,
    updatedAt: now
  };
}

export function aggregateUsageSummary(records = [], userRows = [], usageDate = "", now = Date.now()) {
  const byVehicle = { moto: 0, carro: 0 };
  const byChannel = { play: 0, sideload: 0 };
  const platforms = {};
  let activeUsersZonesDisabled = 0;
  let activeAcceptingUsers = 0;
  let activeAcceptingZonesDisabled = 0;
  let totalOffersSeen = 0;
  let totalOffersAccepted = 0;
  let totalOffersAcceptedAuto = 0;
  let totalOffersAcceptedManual = 0;
  let totalOffersRejected = 0;
  let totalOnlineMinutes = 0;

  for (const r of records) {
    const veh = r.vehicle === "carro" ? "carro" : "moto";
    byVehicle[veh]++;
    const ch = r.channel === "play" ? "play" : "sideload";
    byChannel[ch]++;
    const seen = Number(r.totalOffersSeen) || 0;
    const accAuto = Number(r.totalOffersAcceptedAuto) || 0;
    const accManual = Number(r.totalOffersAcceptedManual) || 0;
    const acc = Number(r.totalOffersAccepted) || (accAuto + accManual);
    const rej = Number(r.totalOffersRejected) || 0;
    const mins = Number(r.onlineMinutes) || 0;
    totalOffersSeen += seen;
    totalOffersAccepted += acc;
    totalOffersAcceptedAuto += accAuto;
    totalOffersAcceptedManual += accManual;
    totalOffersRejected += rej;
    totalOnlineMinutes += mins;
    if (acc > 0) activeAcceptingUsers++;
    if (r.zonesEnabled === false) {
      if (acc > 0 || seen > 0 || mins > 0) activeUsersZonesDisabled++;
      if (acc > 0) activeAcceptingZonesDisabled++;
    }
    for (const [pk, ps] of Object.entries(r.platforms || {})) {
      if (!USAGE_ALLOWED_PLATFORMS.has(pk)) continue;
      if (!platforms[pk]) {
        platforms[pk] = {
          users: 0,
          offersSeen: 0,
          offersAcceptedAuto: 0,
          offersAcceptedManual: 0,
          offersRejected: 0,
          betaParseOk: 0,
          betaParseIncomplete: 0,
          betaParseErrors: 0,
          _p50Sum: 0,
          _p50Count: 0,
          ocrP50MsAvg: 0,
          ocrP95MsMax: 0
        };
      }
      const agg = platforms[pk];
      agg.users++;
      agg.offersSeen += Number(ps.offersSeen) || 0;
      agg.offersAcceptedAuto += Number(ps.offersAcceptedAuto) || 0;
      agg.offersAcceptedManual += Number(ps.offersAcceptedManual) || 0;
      agg.offersRejected += Number(ps.offersRejected) || 0;
      agg.betaParseOk += Number(ps.betaParseOk) || 0;
      agg.betaParseIncomplete += Number(ps.betaParseIncomplete) || 0;
      agg.betaParseErrors += Number(ps.betaParseErrors) || 0;
      if ((Number(ps.ocrP50Ms) || 0) > 0) {
        agg._p50Sum += Number(ps.ocrP50Ms);
        agg._p50Count++;
      }
      if ((Number(ps.ocrP95Ms) || 0) > agg.ocrP95MsMax) {
        agg.ocrP95MsMax = Number(ps.ocrP95Ms);
      }
    }
  }

  const cleanPlatforms = {};
  const betaReadiness = [];
  for (const [pk, agg] of Object.entries(platforms)) {
    const ocrP50MsAvg = agg._p50Count > 0 ? Math.round(agg._p50Sum / agg._p50Count) : 0;
    const entry = {
      users: agg.users,
      offersSeen: agg.offersSeen,
      offersAcceptedAuto: agg.offersAcceptedAuto,
      offersAcceptedManual: agg.offersAcceptedManual,
      offersRejected: agg.offersRejected,
      betaParseOk: agg.betaParseOk,
      betaParseIncomplete: agg.betaParseIncomplete,
      betaParseErrors: agg.betaParseErrors,
      ocrP50MsAvg,
      ocrP95MsMax: agg.ocrP95MsMax
    };
    cleanPlatforms[pk] = entry;
    if (pk.endsWith("_beta")) {
      const totalObs = entry.betaParseOk + entry.betaParseIncomplete + entry.betaParseErrors;
      betaReadiness.push({
        platform: pk,
        users: entry.users,
        parseOk: entry.betaParseOk,
        parseIncomplete: entry.betaParseIncomplete,
        parseErrors: entry.betaParseErrors,
        totalObservations: totalObs,
        okRatePct: totalObs > 0 ? Math.round((entry.betaParseOk / totalObs) * 1000) / 10 : 0,
        ocrP50MsAvg,
        ocrP95MsMax: entry.ocrP95MsMax
      });
    }
  }
  betaReadiness.sort((a, b) => b.totalObservations - a.totalObservations || a.platform.localeCompare(b.platform));

  const recent24h = (userRows || []).filter((u) => (Number(u.lastUsageAt) || 0) > now - DAY);
  return {
    date: usageDate,
    reportingUsers: records.length,
    activeUsersZonesDisabled,
    activeAcceptingUsers,
    activeAcceptingZonesDisabled,
    recentUsersWithUsage24h: recent24h.length,
    recentZonesDisabledUsers24h: recent24h.filter((u) => u.lastUsageSummary?.zonesEnabled === false).length,
    totalOffersSeen,
    totalOffersAccepted,
    totalOffersAcceptedAuto,
    totalOffersAcceptedManual,
    totalOffersRejected,
    totalOnlineMinutes,
    byVehicle,
    byChannel,
    platforms: cleanPlatforms,
    betaReadiness
  };
}

async function routeUsageSummary(body, event, now = Date.now()) {
  const rawBodyStr = typeof event?.body === "string"
    ? (event.isBase64Encoded ? Buffer.from(event.body, "base64").toString("utf8") : event.body)
    : JSON.stringify(body || {});
  if (Buffer.byteLength(rawBodyStr, "utf8") > USAGE_MAX_BYTES) {
    return fail(413, "PAYLOAD_TOO_LARGE", "Resumo de uso excede o limite permitido (4 KB)");
  }
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const sanitized = sanitizeUsageSummary(body, now, r.user.lastChannel || r.user.lastDist || "sideload");
  if (sanitized.err) return sanitized.err;
  const clean = sanitized.data;
  for (let attempt = 0; attempt < 4; attempt++) {
    const existing = await store.getUsageDay(clean.date, r.user.sub);
    const merged = mergeUsageDay(existing, clean, now);
    const compactSummary = {
      date: merged.date,
      channel: merged.channel,
      appVersion: merged.appVersion,
      vehicle: merged.vehicle,
      zonesEnabled: merged.zonesEnabled,
      onlineMinutes: merged.onlineMinutes,
      reason: merged.reason,
      totalOffersSeen: merged.totalOffersSeen,
      totalOffersAccepted: merged.totalOffersAccepted,
      totalOffersAcceptedAuto: merged.totalOffersAcceptedAuto,
      totalOffersAcceptedManual: merged.totalOffersAcceptedManual,
      totalOffersRejected: merged.totalOffersRejected,
      betaParseOk: merged.betaParseOk,
      betaParseIncomplete: merged.betaParseIncomplete,
      betaParseErrors: merged.betaParseErrors,
      updatedAt: now
    };
    if (await store.commitUsageDay(r.user.sub, r.s.sv || 0, merged, compactSummary, existing?.revision || 0)) {
      return json(200, { ok: true, date: merged.date, usage: merged });
    }
    await new Promise(resolve => setTimeout(resolve, 20 * (attempt + 1)));
  }
  return fail(409, "USAGE_CONFLICT", "Resumo não salvo. Tente novamente.");
}

async function routeCommunity() {
  const cfg = await store.getCommunityConfig();
  const notices = [...(cfg.notices || [])].sort(
    (a, b) => (Number(!!b.pinned) - Number(!!a.pinned)) || ((b.createdAt || 0) - (a.createdAt || 0))
  ).map((n) => ({
    id: n.id,
    title: n.title || "",
    body: n.body || "",
    date: n.date || "",
    pinned: !!n.pinned,
    createdAt: Number(n.createdAt) || 0
  }));
  return json(200, {
    ok: true,
    whatsappUrl: cfg.whatsappUrl || "",
    whatsappMembers: cfg.whatsappMembers || "",
    telegramUrl: cfg.telegramUrl || "",
    supportUrl: cfg.supportUrl || "",
    notices
  });
}

// ---------------------------------------------------------------- tarefa diaria (agendador da AWS)
const LOG_KEEP_MS = 30 * DAY;

/**
 * Roda uma vez por dia, chamada pelo EventBridge Scheduler direto na Lambda (nunca pela internet).
 * Limpa logs antigos, retenta purgas S3 e libera comissoes de indicacao cuja quarentena expirou.
 */
export async function dailyJob(now = Date.now()) {
  const all = await listObjects("users/").catch(() => []);
  const old = all.filter((o) => o.key.includes("/logs/") && o.lastModified && now - o.lastModified > LOG_KEEP_MS);
  const { deleted: removed } = await deleteObjectsBatch(old.map((o) => o.key));
  // Retenta exclusao de arquivos S3 que falharam quando contas foram excluidas
  let purgesDone = 0;
  for (const p of await store.listPendingPurges().catch(() => [])) {
    const res = await deleteObjectsBatch(p.keys || []);
    if (res.failed.length === 0) {
      await store.clearPendingPurge(p.sub).catch(() => {});
      purgesDone++;
    } else {
      await store.markPendingPurge(p.sub, res.failed).catch(() => {});
    }
  }
  // Libera comissoes de indicacao que cumpriram o prazo de quarentena (pending_hold -> available)
  let maturedCount = 0;
  for (const h of await store.listPendingHolds(500).catch(() => [])) {
    if ((Number(h.availableAt) || 0) > now) break;
    const transitioned = await store.transitionCommissionTxStatus(h.source, h.txId, "pending_hold", "available", { maturedAt: now }).catch(() => null);
    if (transitioned) {
      const w = await store.walletMaturePending(h.referrerSub, Number(h.commissionCents) || 0, now).catch(() => null);
      if (w) {
        await store.delPendingHold(h.holdSk).catch(() => {});
        const rec = await store.getReferralByPair(h.referrerSub, h.buyerSub).catch(() => null);
        if (rec) {
          await store.putReferralRecord({ ...rec, status: "available", maturedAt: now }).catch(() => {});
        }
        await store.logFinancialAudit("commission_matured", {
          referrerSub: h.referrerSub,
          buyerSub: h.buyerSub,
          source: h.source,
          txId: h.txId,
          commissionCents: Number(h.commissionCents) || 0
        }, now).catch(() => {});
        maturedCount++;
      }
    } else {
      // Ja liberada ou estornada antes: remove item obsoleto da fila
      await store.delPendingHold(h.holdSk).catch(() => {});
    }
  }
  const summary = {
    ok: true,
    tarefa: "diaria",
    arquivosVerificados: all.length,
    registrosAntigosApagados: removed,
    encontrados: old.length,
    contasPurgadas: purgesDone,
    comissoesLiberadas: maturedCount
  };
  console.log(`tarefa diaria: ${JSON.stringify(summary)}`);
  return summary;
}

// ---------------------------------------------------------------- entrada
export function createHandler(opts = {}) {
  return async function handler(event) {
    await loadSecrets();
    // Agendador: chama a Lambda direto com {"tarefa":"diaria"} ou {"tarefa":"aquecer"}; pedido da internet sempre tem requestContext
    if (event && !event.requestContext && event.tarefa === "aquecer") {
      lookupOsmPoi("brt", null);
      await warmupCnefe();
      return { ok: true, tarefa: "aquecer", ts: Date.now() };
    }
    if (event && !event.requestContext && event.tarefa === "diaria") return await dailyJob();
    const method = event.requestContext?.http?.method || "GET";
    const path = event.rawPath || "/";
    let body = {};
    if (event.body) {
      const rawText = event.isBase64Encoded ? Buffer.from(event.body, "base64").toString("utf8") : event.body;
      if (path === "/v1/usage-summary" && Buffer.byteLength(rawText, "utf8") > USAGE_MAX_BYTES) {
        return fail(413, "PAYLOAD_TOO_LARGE", "Resumo de uso excede o limite permitido (4 KB)");
      }
      try {
        const parsed = JSON.parse(rawText);
        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return fail(400, "BAD_JSON", "Corpo inválido");
        body = parsed;
      } catch {
        if (path === "/v1/billing/mp/webhook") body = {};
        else return fail(400, "BAD_JSON", "Corpo inválido");
      }
    }
    try {
      const resp = await routeRequest(event, method, path, body, opts);
      return compressResponse(resp, event);
    } catch (e) {
      console.error("erro", path, e);
      return fail(500, "SERVER_ERROR", "Erro no servidor, tente de novo");
    }
  };
}

export const handler = createHandler();

async function routeRequest(event, method, path, body, opts = {}) {
  if (method === "GET" && path === "/health") return json(200, { ok: true, ts: Date.now() });
  if (method === "GET" && path === "/robots.txt") return robotsTxtPage(event);
  if (method === "GET" && path === "/sitemap.xml") return sitemapXmlPage(event);
  if (method === "GET" && (path === "/manifest.webmanifest" || path === "/manifest.json")) return manifestPage(event);
  if (method === "GET" && path === "/og-image.svg") return ogImageSvg(event);
  if (method === "GET" && (path === "/" || path === "/index.html")) return landingPage(event);
  if (method === "GET" && (path === "/entrar" || path === "/login" || path === "/conta" || path === "/painel")) return portalPage();
  if (method === "GET" && (path === "/excluir-conta" || path === "/delete-account")) return deleteAccountPage(event);
  if (method === "GET" && (path === "/privacidade" || path === "/privacy" || path === "/privacy-policy")) return privacyPage(event);
  if (method === "GET" && path === "/pagamento/retorno") return paymentReturnPage(event);
  if (method === "GET" && (path === "/admin" || path === "/admin/")) return adminPage();
  if (method === "GET" && (path === "/download" || path === "/baixar")) {
    const live = (await store.listVersions()).filter((v) => v.active && v.uploaded).sort((a, b) => b.versionCode - a.versionCode)[0];
    if (!live) return { statusCode: 404, headers: { "Content-Type": "text/plain; charset=utf-8" }, body: "Nenhuma versão disponível" };
    return { statusCode: 302, headers: { Location: apkUrl(live, 300), "Cache-Control": "no-store" }, body: "" };
  }
  if (method === "GET" && path === "/web/api/config") return await routeWebConfig();
  if (method === "GET" && path === "/web/api/referral/me") return await routeWebReferralMe(body, event);
  if (method === "GET" && path === "/v1/community") return await routeCommunity();
  if (path === "/admin/api/login" && method === "POST") return await routeAdminLogin(body, event);
  if (path.startsWith("/admin/api/")) {
    const adm = await checkAdmin(event);
    if (adm.rateLimited) return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora.");
    if (!adm.ok) return fail(401, "ADMIN_ONLY", "Entre de novo no painel");
    return await routeAdmin(path, body, adm.who, method, opts);
  }
  if (method === "GET" && path === "/v1/platform-rules") {
    const cfg = await store.getAppConfig();
    const rules = cfg?.platformRules && typeof cfg.platformRules === "object"
      ? cfg.platformRules
      : { version: 1, updatedAt: 0, overrides: {} };
    return json(200, {
      ok: true,
      version: Math.max(1, Number(rules.version) || 1),
      updatedAt: Number(rules.updatedAt) || 0,
      overrides: sanitizePlatformRules(rules.overrides || {})
    });
  }
  if (method === "GET" && path === "/v1/app-config") {
    const ch = normalizeChannel(event.queryStringParameters?.channel || event.queryStringParameters?.dist);
    const { cfg, gate } = await updateInfo(Number(event.queryStringParameters?.v) || 0, ch);
    return json(200, { ok: true, update: { ...gate, updateUrl: gate.apk ? "" : gate.updateUrl }, pricing: pricing(cfg) });
  }
  if (method === "GET") return fail(404, "NOT_FOUND", "Página não encontrada");
  if (method !== "POST") return fail(405, "METHOD", "Use POST");
  switch (path) {
    case "/web/api/login": return await routeWebLogin(body, event);
    case "/web/api/google": return await routeWebGoogle(body);
    case "/web/api/register": return await routeWebRegister(body, event);
    case "/web/api/verify": return await routeWebVerify(body);
    case "/web/api/resend": return await routeResend(body, event);
    case "/web/api/forgot": return await routeForgot(body, event);
    case "/web/api/reset": return await routeWebReset(body);
    case "/web/api/me": return await routeWebMe(body, event);
    case "/web/api/admin-session": return await routeWebAdminSession();
    case "/web/api/profile": return await routeWebProfile(body, event);
    case "/web/api/password": return await routeWebPassword(body, event);
    case "/web/api/coupon": return await routeWebCoupon(body, event);
    case "/web/api/mp/preview": return await routeWebMpPreview(body, event);
    case "/web/api/mp/create": return await routeWebMpCreate(body, event);
    case "/web/api/mp/status": return await routeWebMpStatus(body, event);
    case "/web/api/referral/me": return await routeWebReferralMe(body, event);
    case "/web/api/referral/claim-code": return await routeWebReferralClaimCode(body, event);
    case "/web/api/referral/claim-days": return await routeWebReferralClaimDays(body, event);
    case "/web/api/referral/payout": return await routeWebReferralPayout(body, event);
    case "/web/api/device/unlink": return await routeWebDeviceUnlink(body, event);
    case "/web/api/account/delete": return await routeWebDeleteAccount(body, event);
    case "/v1/lead": return await routePublicLead(body, event);
    case "/v1/auth/google": return await routeGoogle(body);
    case "/v1/auth/code": return await routeLoginCode(body, event);
    case "/v1/auth/register": return await routeRegister(body, event);
    case "/v1/auth/verify": return await routeVerify(body);
    case "/v1/auth/login": return await routePasswordLogin(body, event);
    case "/v1/auth/forgot": return await routeForgot(body, event);
    case "/v1/auth/reset": return await routeReset(body);
    case "/v1/auth/resend": return await routeResend(body, event);
    case "/v1/auth/logout": return await routeLogout(body);
    case "/v1/push/register": return await routePushRegister(body);
    case "/v1/push/unregister": return await routePushUnregister(body);
    case "/v1/profile": return await routeProfile(body);
    case "/v1/account/delete": return await routeDeleteOwnAccount(body);
    case "/v1/license":
    case "/v1/status": return await routeLicense(body);
    case "/v1/usage-summary": return await routeUsageSummary(body, event);
    case "/v1/coupon/redeem": return await routeRedeem(body, event);
    case "/v1/billing/verify": return await routeBilling(body);
    case "/v1/billing/rtdn": return await routeBillingRtdn(body, event);
    case "/v1/billing/mp/preview": return await routeMpPreview(body, event);
    case "/v1/billing/mp/create": return await routeMpCreate(body, event);
    case "/v1/billing/mp/status": return await routeMpStatus(body);
    case "/v1/billing/mp/webhook": return await routeMpWebhook(body, event);
    case "/v1/referral/me": return await routeReferralMe(body, event);
    case "/v1/referral/claim-code": return await routeReferralClaimCode(body, event);
    case "/v1/referral/claim-days": return await routeReferralClaimDays(body);
    case "/v1/referral/payout": return await routeReferralPayout(body);
    case "/v1/traffic": return await routeTraffic(body);
    case "/v1/geocode": return await routeGeocode(body);
    case "/v1/ai-parse": return await routeAiParse(body);
    case "/v1/voice-model": return await routeVoiceModel(body);
    case "/v1/sync/upload": return await routeSyncUpload(body);
    case "/v1/sync/done": return await routeSyncDone(body);
    case "/v1/sync/info": return await routeSyncInfo(body);
    case "/v1/command/done": return await routeCommandDone(body);
    case "/v1/admin/session": return await routeAdminFromApp(body);
    default: return fail(404, "NOT_FOUND", "Rota não encontrada");
  }
}
