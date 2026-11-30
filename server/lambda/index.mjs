// Servidor do Ligeirinho (AWS Lambda, Node.js 22, sa-east-1).
// Conta (e-mail e senha, Google ou codigo), teste gratis (conta E celular novos), licenca assinada, cupons, bloqueio,
// atualizacao obrigatoria, transito (Amazon Location), leads/site publico, RTDN Play Billing e painel de administracao.
// Sem dependencias externas: crypto/fetch do Node + AWS SDK v3 que ja vem no runtime da Lambda.
import crypto from "node:crypto";
import { readFileSync } from "node:fs";
import { store } from "./store.mjs";
import { presign, headObject, deleteObject, listKeys, listObjects } from "./s3.mjs";
import { loadSecrets } from "./secrets.mjs";
import { sendCode } from "./mail.mjs";
import { lookupCnefe, normalizeLoose as normalizeGeoQuery } from "./cnefe.mjs";
import { lookupOsmPoi } from "./pois_osm.mjs";

const DAY = 86_400_000;
const TRIAL_DAYS = 7;
const SESSION_TTL = 30 * DAY;
const LICENSE_TTL = 6 * 3_600_000;
const MAX_SYNC_BYTES = 20 * 1024 * 1024; // 20 MB por arquivo enviado pelo app
const MAX_PASSWORD_LEN = 128;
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

/**
 * Atualizacao: versoes enviadas pelo painel (lista) + valores antigos (minima/mais nova).
 * Obrigatoria = existe versao ativa marcada "obrigatoria" acima da instalada.
 */
export function versionGate(appVersion, cfg, versions = [], downloadUrl = (v) => "") {
  const v = Number(appVersion) || 0;
  const live = versions.filter((x) => x.active && x.uploaded).sort((a, b) => b.versionCode - a.versionCode);
  const newest = live[0];
  const min = Math.max(Number(cfg?.minVersionCode) || 0, ...live.filter((x) => x.mandatory).map((x) => x.versionCode));
  const latest = Math.max(Number(cfg?.latestVersionCode) || 0, newest?.versionCode || 0);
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
    message: (useApk ? newest.notes : "") || cfg?.message || ""
  };
}

/** Aplica um cupom ao usuario (dias somam a partir do maior entre hoje e o fim atual). */
export function applyCoupon(user, coupon, now = Date.now()) {
  const u = { ...user };
  if (coupon.type === "lifetime") {
    u.lifetime = true;
    u.plan = "vitalicio";
  } else {
    const days = Number(coupon.days) || 0;
    const base = Math.max(now, u.paidUntil || 0, u.trialEndsAt || 0);
    u.paidUntil = base + days * DAY;
    u.plan = u.plan === "vitalicio" ? u.plan : "cupom";
  }
  return u;
}

/** Assinou durante o teste: os dias de teste que sobraram acompanham o vencimento (carregados ate um eventual cancelamento). */
export function applyPurchase(user, expiry, productId, now = Date.now()) {
  const u = { ...user };
  if (!u.trialBonusMs && !u.trialBonusUsed && (u.trialEndsAt || 0) > now) {
    u.trialBonusMs = u.trialEndsAt - now;
    u.trialBonusUsed = true;
  }
  u.paidUntil = Math.max(u.paidUntil || 0, expiry + (u.trialBonusMs || 0));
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
  "Content-Security-Policy": "default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self' https://*.s3.sa-east-1.amazonaws.com; frame-ancestors 'none'"
};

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
      trafficDailyLimit: pos(cfg?.trafficDailyLimitPro) || pos(cfg?.trafficDailyLimit) || pos(env.TRAFFIC_DAILY_LIMIT) || 25
    };
  }
  return {
    tier: "essential",
    geocodeDailyLimit: pos(cfg?.geocodeDailyLimitEssential) || pos(env.GEOCODE_DAILY_LIMIT_ESSENTIAL) || 10,
    trafficDailyLimit: pos(cfg?.trafficDailyLimitEssential) || pos(env.TRAFFIC_DAILY_LIMIT_ESSENTIAL) || 5
  };
}

const apkUrl = (v, expires = 6 * 3600) => (v?.s3Key ? presign("GET", v.s3Key, expires, new Date(), process.env, `ligeirinho-${v.versionName || v.versionCode}.apk`) : "");

async function updateInfo(appVersion) {
  const [cfg, versions] = await Promise.all([store.getAppConfig(), store.listVersions()]);
  return { cfg, gate: versionGate(appVersion, cfg, versions, apkUrl) };
}

async function statusPayload(user, did, appVersion, priv) {
  const { cfg, gate } = await updateInfo(appVersion);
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

/** Conta ligada ao e-mail (Google, senha e codigo de acesso caem na mesma conta). */
async function subForEmail(email) {
  const sub = await store.subForEmail(email);
  if (sub) return sub;
  for (const [prefix, n] of [["code-", 20], ["teste-", 16]]) {
    const legacy = prefix + crypto.createHash("sha256").update(email).digest("hex").slice(0, n);
    if (await store.getUser(legacy)) { await store.linkEmail(email, legacy); return legacy; }
  }
  return null;
}

// ---------------------------------------------------------------- login e cadastro
export async function finishLogin(g, did, body, now = Date.now()) {
  const { priv } = keys();
  if (!certOk(body)) return fail(403, "APP_MODIFIED", "Este app foi modificado. Baixe a versão oficial.");
  let device = await store.getDevice(did);
  if (device?.blocked) return fail(403, "DEVICE_BLOCKED", device.blockReason || "Este celular foi bloqueado");
  const sub = (await subForEmail(g.email)) || g.sub;
  let user = await store.getUser(sub);
  // Conta apagada: volta como conta nova, mas SEM novo teste gratis
  if (user?.deleted) user = { sub, createdAt: now, trialUsed: true, sessionVersion: (user.sessionVersion || 0) + 1 };
  const isNew = !user;
  user = user || { sub, createdAt: now, trialUsed: false };
  user.email = g.email;
  if (g.name && !user.firstName) {
    const parts = cleanName(g.name).split(" ");
    user.firstName = parts.shift() || "";
    user.lastName = user.lastName || parts.join(" ");
  }
  // Protecao contra pre-cadastro malicioso antes do Google Sign-In: se estava pendente (nao verificado),
  // o dono real do e-mail via Google limpa a senha nao confirmada e libera a conta.
  if (g.google) {
    const wasUnverified = user.pending || user.emailVerified === false;
    user.google = true;
    user.pending = false;
    user.emailVerified = true;
    if (wasUnverified) user.passwordHash = undefined;
  }
  if (user.blocked) return fail(403, "ACCOUNT_BLOCKED", user.blockReason || "Conta bloqueada");

  const cfg = await store.getAppConfig();
  const days = pricing(cfg).trialDays;
  const trial = trialDecision(user, device);
  if (trial.grant) {
    user.trialUsed = true;
    user.trialEndsAt = now + days * DAY;
    device = { ...(device || {}), trialUsed: true, trialBy: sub, trialAt: now };
  }
  user.activeDevice = did;
  user.lastSeenAt = now;
  user.lastAppVersion = Number(body?.appVersion) || 0;
  device = {
    ...(device || {}), did, firstSeen: device?.firstSeen || now, lastSeen: now, lastUser: sub,
    model: String(body?.deviceModel || "").slice(0, 60)
  };
  await store.putUser(user);
  await store.linkEmail(g.email, sub);
  await store.putDevice(device);
  await store.log(sub, isNew ? "conta criada" : "login", { did, via: g.via || "", trial: trial.grant ? `${days} dias` : trial.why });
  const session = await signTokenAsync({ typ: "ses", sub, did, sv: user.sessionVersion || 0, iat: now, exp: now + SESSION_TTL }, priv);
  return json(200, {
    ...(await statusPayload(user, did, body?.appVersion, priv)), session,
    trialGranted: trial.grant, trialDays: trial.grant ? days : 0, trialNote: trial.grant ? "" : trial.why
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
async function routeLoginCode(body, now = Date.now()) {
  if (!certOk(body)) return fail(403, "APP_MODIFIED", "Este app foi modificado. Baixe a versão oficial.");
  const did = cleanId(body?.deviceId);
  const code = cleanCode(body?.code);
  if (!did || !code) return fail(400, "BAD_REQUEST", "Digite o código de acesso");
  if (await tooManyFailures("lcode:" + did, now)) return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora.");
  const lc = await store.getLoginCode(code);
  if (!lc || lc.used || (lc.expiresAt && lc.expiresAt < now)) {
    await store.countFailure(failKey("lcode:" + did, now));
    return fail(401, "CODE_INVALID", "Código inválido ou já usado");
  }
  const device = await store.getDevice(did);
  if (device?.blocked) return fail(403, "DEVICE_BLOCKED", device.blockReason || "Este celular foi bloqueado");
  lc.used = true; lc.usedAt = now; lc.usedDevice = did;
  await store.putLoginCode(lc);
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
    c.attempts = (c.attempts || 0) + 1;
    await store.putCode(email, purpose, c);
    return "Código errado";
  }
  await store.delCode(email, purpose);
  return null;
}

const failKey = (who, now = Date.now()) => `${who}#${new Date(now).toISOString().slice(0, 13)}`;
async function tooManyFailures(who, now = Date.now()) {
  const b = await store._backend();
  const it = await b.get(`FAIL#${failKey(who, now)}`, "N");
  return (it?.n || 0) >= 10;
}

async function routeRegister(body) {
  const email = cleanEmail(body?.email);
  if (!emailOk(email)) return fail(400, "BAD_EMAIL", "E-mail inválido");
  if (await tooManyFailures("reg:" + email)) return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora.");
  const pw = String(body?.password || "");
  if (pw.length < 8) return fail(400, "WEAK_PASSWORD", "A senha precisa ter 8 caracteres ou mais");
  if (pw.length > MAX_PASSWORD_LEN) return fail(400, "WEAK_PASSWORD", "Senha muito longa (máx. 128 caracteres)");
  const v = validateProfile(body);
  if (v.error) return fail(400, "BAD_PROFILE", v.error);
  const existingSub = await subForEmail(email);
  const existing = existingSub ? await store.getUser(existingSub) : null;
  if (existing && (existing.adminBanned || (existing.blocked && !existing.selfDeleted))) {
    return fail(403, "ACCOUNT_BLOCKED", existing.blockReason || "Conta bloqueada");
  }
  if (existing && !existing.pending && !existing.deleted) {
    return fail(409, "EMAIL_EXISTS", "Já existe uma conta com este e-mail. Entre com sua senha, com o Google ou use \"Esqueci a senha\".");
  }
  const cfg = await store.getAppConfig();
  const mustVerify = emailVerifyRequired(cfg);
  const now = Date.now();
  const user = existing?.deleted
    ? { sub: existing.sub, createdAt: now, trialUsed: true, sessionVersion: (existing.sessionVersion || 0) + 1 }
    : (existing || { sub: "u-" + crypto.randomBytes(8).toString("hex"), createdAt: now, trialUsed: false });
  Object.assign(user, v.profile, {
    email, pending: mustVerify, emailVerified: false, deleted: false, selfDeleted: false, blocked: false, blockReason: "",
    passwordHash: hashPassword(pw)
  });
  await store.putUser(user);
  await store.linkEmail(email, user.sub);
  await store.countFailure(failKey("reg:" + email));
  if (!mustVerify) {
    const did = cleanId(body?.deviceId);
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

async function routePasswordLogin(body) {
  const email = cleanEmail(body?.email);
  const did = cleanId(body?.deviceId);
  if (!emailOk(email) || !did || !body?.password) return fail(400, "BAD_REQUEST", "Informe e-mail e senha");
  if (await tooManyFailures(email)) return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora ou use \"Esqueci a senha\".");
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  if (!user || user.deleted || !user.passwordHash || !checkPassword(body.password, user.passwordHash)) {
    await store.countFailure(failKey(email));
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

async function routeForgot(body) {
  const email = cleanEmail(body?.email);
  if (!emailOk(email)) return fail(400, "BAD_EMAIL", "E-mail inválido");
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  const cfg = await store.getAppConfig();
  let r = { sent: false };
  if (user && !user.deleted) r = await issueCode(email, "reset", Date.now(), !emailVerifyRequired(cfg));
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
  const err = await checkCode(email, "reset", body?.code);
  if (err) return fail(401, "CODE_INVALID", err);
  user.passwordHash = hashPassword(pw);
  user.pending = false; user.emailVerified = true;
  user.sessionVersion = (user.sessionVersion || 0) + 1;
  await store.putUser(user);
  await store.log(sub, "senha trocada", {});
  return finishLogin({ sub, email, via: "senha" }, did, body);
}

async function routeResend(body) {
  const email = cleanEmail(body?.email);
  const purpose = body?.purpose === "reset" ? "reset" : "verify";
  const sub = await subForEmail(email);
  if (!sub) return json(200, { ok: true, emailSent: false });
  const cfg = await store.getAppConfig();
  const r = await issueCode(email, purpose, Date.now(), !emailVerifyRequired(cfg));
  return json(200, { ok: true, emailSent: r.sent, again: !!r.again, testCode: r.code });
}

async function routeProfile(body) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const v = validateProfile(body);
  if (v.error) return fail(400, "BAD_PROFILE", v.error);
  const user = { ...r.user, ...v.profile };
  await store.putUser(user);
  return json(200, await statusPayload(user, r.s.did, body?.appVersion, priv));
}

/** Autoexclusao de conta pelo proprio motorista (exigencia Play Store / LGPD). */
/** Apaga do S3 e da tabela todas as copias e registros de uma conta. Devolve quantos arquivos saíram. */
async function deleteUserFiles(sub) {
  let n = 0;
  for (const b of await store.listBackups(sub)) {
    if (b.key) { await deleteObject(b.key).catch(() => {}); n++; }
    await store.delBackup(sub, b.kind);
  }
  for (const f of await store.listLogFiles(sub, 1000)) {
    if (f.key) { await deleteObject(f.key).catch(() => {}); n++; }
    await store.delLogFile(sub, f.at);
  }
  // O registro na tabela some em 30 dias, o arquivo podia ficar: apaga tudo o que sobrou nas pastas da conta
  if (sub && !String(sub).includes("/")) {
    for (const prefix of [`users/${sub}/`, `logs/${sub}/`]) {
      for (const key of await listKeys(prefix).catch(() => [])) {
        if (await deleteObject(key).catch(() => false)) n++;
      }
    }
  }
  return n;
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
    activeDevice: "",
    adminNote: "",
    notice: null,
    commands: [],
    trialUsed: true,
    sessionVersion: (r.user.sessionVersion || 0) + 1
  };
  await store.putUser(u);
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
  const ip = cleanId(event?.requestContext?.http?.sourceIp || whatsapp || email || "anon");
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
  const user = { ...r.user, lastSeenAt: Date.now(), lastAppVersion: Number(body?.appVersion) || r.user.lastAppVersion || 0 };
  await store.putUser(user);
  return json(200, await statusPayload(user, r.s.did, body?.appVersion, priv));
}

async function routeRedeem(body, now = Date.now()) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const code = cleanCode(body?.code);
  if (!code) return fail(400, "COUPON_INVALID", "Digite o cupom");
  const c = await store.getCoupon(code);
  if (!c || c.active === false) return fail(404, "COUPON_INVALID", "Cupom inválido");
  if (c.expiresAt && c.expiresAt < now) return fail(410, "COUPON_EXPIRED", "Cupom vencido");
  const claim = await store.markCouponUsedAtomic(code, r.user.sub, c.maxUses || 0, now);
  if (!claim.ok) {
    return claim.code === "COUPON_ALREADY"
      ? fail(409, "COUPON_ALREADY", "Você já usou este cupom")
      : fail(410, "COUPON_USED_UP", "Cupom esgotado");
  }
  const user = applyCoupon(r.user, c, now);
  await store.putUser(user);
  await store.log(r.user.sub, "cupom", { code, type: c.type, days: c.days || 0 });
  return json(200, { ...(await statusPayload(user, r.s.did, body?.appVersion, priv)), couponMessage: c.type === "lifetime" ? "Acesso vitalício liberado" : `+${c.days} dias liberados` });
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
  return { sub: await g.json() };
}

async function routeBilling(body) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const token = String(body?.purchaseToken || "");
  if (!token) return fail(400, "BAD_REQUEST", "Compra sem comprovante");
  const res = await fetchGoogleSubscription(token);
  if (res.err === "BILLING_NOT_READY" || res.transient) return fail(503, "BILLING_NOT_READY", "Pagamento temporariamente indisponível");
  if (res.err) return fail(402, "PURCHASE_INVALID", "O Google não confirmou a compra");
  const sub = res.sub;
  const active = ["SUBSCRIPTION_STATE_ACTIVE", "SUBSCRIPTION_STATE_IN_GRACE_PERIOD"].includes(sub.subscriptionState);
  const expiry = Math.max(...(sub.lineItems || []).map((li) => Date.parse(li.expiryTime) || 0), 0);
  const productId = String(sub.lineItems?.[0]?.productId || "");
  if (!active || expiry <= Date.now()) {
    return fail(402, "PURCHASE_INACTIVE", "Esta assinatura não está ativa no Google Play");
  }
  if (productId && !VALID_BILLING_PRODUCTS.has(productId)) {
    return fail(400, "INVALID_PRODUCT", "Plano não reconhecido");
  }
  const claim = await store.claimPurchaseOwner(token, r.user.sub);
  if (!claim.ok) return fail(409, "PURCHASE_OTHER_ACCOUNT", "Esta compra pertence a outra conta");
  const user = applyPurchase({ ...r.user, lastPurchaseToken: token }, expiry, productId || "assinatura");
  await store.putUser(user);
  await store.log(r.user.sub, "assinatura", { state: sub.subscriptionState, productId, expiry });
  return json(200, await statusPayload(user, r.s.did, body?.appVersion, priv));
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
  const ownerSub = await store.getPurchaseOwner(token);
  if (!ownerSub) return json(200, { ok: true, unknownOwner: true });
  const user = await store.getUser(ownerSub);
  if (!user || user.deleted) return json(200, { ok: true, missingUser: true });

  const res = await fetchGoogleSubscription(token);
  if (res.transient) return fail(503, "RTDN_RETRY", "Falha temporária ao consultar Google Play");
  if (res.err) return json(200, { ok: true, deferred: res.err });
  const sub = res.sub;
  const state = sub.subscriptionState || "";
  const expiry = Math.max(...(sub.lineItems || []).map((li) => Date.parse(li.expiryTime) || 0), 0);
  let updated = { ...user };
  if (["SUBSCRIPTION_STATE_ACTIVE", "SUBSCRIPTION_STATE_IN_GRACE_PERIOD"].includes(state) && expiry > now) {
    updated = applyPurchase(updated, expiry, sub.lineItems?.[0]?.productId, now);
  } else if (["SUBSCRIPTION_STATE_EXPIRED", "SUBSCRIPTION_STATE_ON_HOLD", "SUBSCRIPTION_STATE_PAUSED", "SUBSCRIPTION_STATE_REVOKED"].includes(state)) {
    // Nao apaga cortesia/cupom/vitalicio caso uma assinatura separada tenha expirado
    if (!updated.lifetime && updated.plan !== "cupom" && updated.plan !== "cortesia") {
      updated.paidUntil = state === "SUBSCRIPTION_STATE_REVOKED" || state === "SUBSCRIPTION_STATE_ON_HOLD"
        ? now - 1
        : Math.min(updated.paidUntil || now - 1, expiry || now - 1);
    }
  }
  await store.putUser(updated);
  await store.log(ownerSub, "rtdn", { type: notif.notificationType, state, expiry });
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
      const user = await store.getUser(order.sub);
      if (user && !user.deleted) {
        const updated = applyMpPurchase(user, order.durationDays, order.productId, now);
        await store.putUser(updated);
      }
      const nextOrder = { ...order, status: "APPROVED", mpPaymentId, approvedAt: now };
      await store.putMpOrder(nextOrder);
      await store.log(order.sub, "pagamento_mp", {
        orderId: order.id, mpPaymentId, productId: order.productId, amount: order.amount, method: order.method, durationDays: order.durationDays
      });
      return { status: "APPROVED", order: nextOrder };
    }
    return { status: "APPROVED", order: { ...order, status: "APPROVED", mpPaymentId } };
  }

  if (status === "refunded" || status === "charged_back") {
    const ref = await store.claimMpOrderRefund(order.id, mpPaymentId || "0", now);
    if (ref.newlyRefunded && order.status === "APPROVED") {
      const user = await store.getUser(order.sub);
      if (user && !user.deleted && !user.lifetime && user.plan !== "cupom" && user.plan !== "cortesia") {
        const reduced = (user.paidUntil || 0) - Number(order.durationDays) * DAY;
        user.paidUntil = reduced > now ? reduced : now - 1;
        await store.putUser(user);
      }
      const nextOrder = { ...order, status: "REFUNDED", mpPaymentId: mpPaymentId || order.mpPaymentId, refundedAt: now };
      await store.putMpOrder(nextOrder);
      await store.log(order.sub, "estorno_mp", { orderId: order.id, mpPaymentId, status });
      return { status: "REFUNDED", order: nextOrder };
    }
    return { status: "REFUNDED", order };
  }

  if (status === "rejected" || status === "cancelled") {
    if (order.status === "PENDING") {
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

async function routeMpCreate(body, event, now = Date.now()) {
  const { pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  if (!String(env.MERCADOPAGO_ACCESS_TOKEN || "").trim()) {
    return fail(503, "MP_NOT_READY", "Pagamento pelo Mercado Pago temporariamente indisponível");
  }
  if (await tooManyFailures("mp:" + r.user.sub, now)) {
    return fail(429, "TOO_MANY", "Muitas tentativas de pagamento. Aguarde um pouco.");
  }
  const cfg = await store.getAppConfig();
  const catalog = mpPlanCatalog(cfg);
  const plan = catalog[String(body?.productId || "")];
  if (!plan) return fail(400, "INVALID_PRODUCT", "Plano inválido");
  const method = body?.method === "checkout" ? "checkout" : "pix";
  await store.countFailure(failKey("mp:" + r.user.sub, now));

  const orderId = "lg-" + crypto.randomBytes(8).toString("hex");
  const baseUrl = publicBaseUrl(event);
  const notifUrl = `${baseUrl}/v1/billing/mp/webhook`;

  if (method === "pix") {
    const expiresAt = now + 30 * 60_000;
    const res = await mpFetch("/v1/payments", {
      method: "POST",
      headers: { "X-Idempotency-Key": orderId },
      body: JSON.stringify({
        transaction_amount: plan.amount,
        description: plan.title,
        payment_method_id: "pix",
        external_reference: orderId,
        notification_url: notifUrl,
        date_of_expiration: formatBrtIso(expiresAt),
        payer: {
          email: mpPayerEmail(r.user),
          first_name: r.user.firstName || "Motorista",
          last_name: r.user.lastName || "Ligeirinho"
        }
      })
    });
    if (!res.ok) {
      const msg = String(res.data?.message || "");
      const cause = JSON.stringify(res.data?.cause || "");
      if (/yourself/i.test(msg) || cause.includes("2067")) {
        return fail(400, "MP_SELF_PAY", "O Mercado Pago não permite pagar com a própria conta vendedora. Use outra conta ou e-mail.");
      }
      console.error("mp: erro ao criar pix", { status: res.status, msg });
      return fail(502, "MP_ERROR", "Não foi possível gerar o PIX agora. Tente novamente.");
    }
    const txData = res.data?.point_of_interaction?.transaction_data || {};
    if (!txData.qr_code) return fail(502, "MP_ERROR", "Mercado Pago não retornou o código PIX");
    await store.putMpOrder({
      id: orderId, sub: r.user.sub, productId: plan.productId, durationDays: plan.durationDays,
      amount: plan.amount, currency: "BRL", method: "pix", status: "PENDING",
      mpPaymentId: String(res.data.id || ""), createdAt: now, expiresAt
    });
    return json(200, {
      ok: true, orderId, method: "pix", productId: plan.productId, title: plan.title, amount: plan.amount,
      pixCopiaECola: txData.qr_code, pixQrCodeBase64: txData.qr_code_base64 || "",
      ticketUrl: txData.ticket_url || "", expiresAt
    });
  }

  const res = await mpFetch("/checkout/preferences", {
    method: "POST",
    body: JSON.stringify({
      items: [{ id: plan.productId, title: plan.title, quantity: 1, currency_id: "BRL", unit_price: plan.amount }],
      payer: {
        email: mpPayerEmail(r.user),
        name: r.user.firstName || undefined,
        surname: r.user.lastName || undefined
      },
      external_reference: orderId,
      notification_url: notifUrl,
      back_urls: {
        success: `${baseUrl}/pagamento/retorno?status=approved&order=${orderId}`,
        pending: `${baseUrl}/pagamento/retorno?status=pending&order=${orderId}`,
        failure: `${baseUrl}/pagamento/retorno?status=failure&order=${orderId}`
      },
      auto_return: "approved",
      statement_descriptor: "LIGEIRINHO"
    })
  });
  if (!res.ok || !res.data?.init_point) {
    console.error("mp: erro ao criar preferencia", { status: res.status, msg: res.data?.message });
    return fail(502, "MP_ERROR", "Não foi possível abrir o checkout do Mercado Pago agora.");
  }
  await store.putMpOrder({
    id: orderId, sub: r.user.sub, productId: plan.productId, durationDays: plan.durationDays,
    amount: plan.amount, currency: "BRL", method: "checkout", status: "PENDING",
    preferenceId: String(res.data.id || ""), checkoutUrl: res.data.init_point, createdAt: now
  });
  return json(200, {
    ok: true, orderId, method: "checkout", productId: plan.productId, title: plan.title, amount: plan.amount,
    checkoutUrl: res.data.init_point, preferenceId: res.data.id || ""
  });
}

const mpStatusRank = (s) => ({ approved: 3, pending: 2, in_process: 2, authorized: 2, rejected: 1, cancelled: 1 }[String(s || "").toLowerCase()] || 0);

async function routeMpStatus(body, now = Date.now()) {
  const { priv, pub } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const orderId = cleanId(body?.orderId);
  let order = orderId ? await store.getMpOrder(orderId) : null;
  if (!order || order.sub !== r.user.sub) return fail(404, "ORDER_NOT_FOUND", "Pedido não encontrado");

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
  const freshUser = (await store.getUser(r.user.sub)) || r.user;
  return json(200, {
    ...(await statusPayload(freshUser, r.s.did, body?.appVersion, priv)),
    orderId: order.id,
    orderStatus
  });
}

async function routeMpWebhook(body, event, now = Date.now()) {
  const headers = Object.fromEntries(Object.entries(event?.headers || {}).map(([k, v]) => [k.toLowerCase(), v]));
  const qp = event?.queryStringParameters || {};
  const secret = String(env.MERCADOPAGO_WEBHOOK_SECRET || "").trim();
  if (secret && !secret.startsWith("change_me")) {
    const sigHeader = String(headers["x-signature"] || "");
    const parts = Object.fromEntries(sigHeader.split(",").map((s) => s.trim().split("=", 2)));
    const ts = parts.ts || "";
    const v1 = (parts.v1 || "").toLowerCase();
    const dataId = qp["data.id"] || qp.id || body?.data?.id || body?.id || "";
    const reqId = headers["x-request-id"] || "";
    if (!ts || !v1) return fail(403, "FORBIDDEN", "Assinatura ausente");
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
  const day = new Date(now - 3 * 3_600_000).toISOString().slice(0, 10);
  const cfg = await store.getAppConfig();
  const limit = planLimits(cfg, st.plan).trafficDailyLimit;
  const curUsed = await store.getQuota(r.user.sub, day);
  if (curUsed >= limit) return fail(429, "QUOTA", "Limite diário de consultas de trânsito atingido");
  // 21/11: sempre "Car". O "Scooter" da AWS e scooter de 50 cc: foge da Av. Brasil/Linhas e anda devagar
  // (+15 min nas corridas longas). Teste com 110 corridas: o carro bate com a 99 (moto anda na via expressa).
  const mode = "Car";
  const ll = (x) => [x[1], x[0]];
  const resp = await fetch(`https://routes.geo.sa-east-1.amazonaws.com/v2/routes?key=${encodeURIComponent(env.AWS_ROUTES_KEY || "")}`, {
    method: "POST", signal: AbortSignal.timeout(1400), headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ Origin: ll(driver), Destination: ll(dropoff), Waypoints: [{ Position: ll(pickup) }], TravelMode: mode, DepartNow: true, LegAdditionalFeatures: ["Summary"] })
  }).catch(() => null);
  if (!resp || !resp.ok) return fail(502, "TRAFFIC_UNAVAILABLE", "Trânsito indisponível");
  const data = await resp.json();
  const summary = data?.Routes?.[0]?.Summary;
  if (!summary) return fail(502, "TRAFFIC_UNAVAILABLE", "Trânsito indisponível");
  const used = await store.incrementQuota(r.user.sub, day);
  const legs = (data.Routes[0].Legs || []).map((l) => l?.VehicleLegDetails?.Summary?.Overview?.Distance).filter(Number.isFinite);
  return json(200, {
    ok: true, minutes: summary.Duration / 60, meters: summary.Distance, mode, used, limit,
    pickupMeters: legs.length === 2 ? legs[0] : null, rideMeters: legs.length === 2 ? legs[1] : null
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

  // 3) Reserva da AWS (Amazon Location Places v2): conta no limite diario do plano
  const used = await store.incrementGeoQuota(r.user.sub, day);
  if (used > limit) {
    if (osmPoi.hits.length) return json(200, { ok: true, results: osmPoi.hits, cached: false, source: "osm-poi", used: limit, limit });
    if (cnefe.hits.length) return json(200, { ok: true, results: cnefe.hits, cached: false, source: "cnefe", used: limit, limit });
    return fail(429, "QUOTA", "Limite diário de buscas de endereço atingido");
  }
  const awsQuery = mode === "poi" ? buildPoiSearchQuery(q) : q;
  const endpoint = mode === "poi" ? "search-text" : "geocode";
  const payload = { QueryText: awsQuery, MaxResults: 3, Filter: { IncludeCountries: ["BRA"] }, Language: "pt", IntendedUse: intendedUse };
  if (near) payload.BiasPosition = [near[1], near[0]];
  const resp = await fetch(`https://places.geo.sa-east-1.amazonaws.com/v2/${endpoint}?key=${encodeURIComponent(env.AWS_ROUTES_KEY || "")}`, {
    method: "POST", signal: AbortSignal.timeout(1200), headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload)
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
  // Junta o que o IBGE achou (sem repetir o mesmo ponto): o app confere nome e bairro de cada resultado
  if (cnefe.hits.length) {
    const seen = new Set(results.map((x) => `${x.lat.toFixed(4)},${x.lng.toFixed(4)}`));
    for (const h of cnefe.hits) {
      if (!seen.has(`${h.lat.toFixed(4)},${h.lng.toFixed(4)}`)) results.push(h);
    }
  }
  // So grava no cache compartilhado quando IntendedUse === "Storage" (termos AWS 82.4)
  const src = mode === "poi" ? "aws-poi" : "aws";
  if (useCache) {
    await store.putGeoCache(cacheKey, results, src, results.length ? 60 : 7).catch(() => {});
  }
  return json(200, { ok: true, results, cached: false, source: src, used, limit });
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
  const declaredSize = Number(body?.size || 0);
  if (declaredSize > MAX_SYNC_BYTES) return fail(413, "FILE_TOO_LARGE", "Arquivo maior que o limite de 20 MB");
  if (kind === "log") {
    const day = new Date(now - 3 * 3_600_000).toISOString().slice(0, 10);
    const uploads = await store.countFailure(`sync_log:${r.user.sub}:${day}`);
    if (uploads > 25) return fail(429, "TOO_MANY", "Limite diário de envio de registros atingido");
  }
  const key = syncKey(r.user.sub, kind, body?.name);
  const url = presign("PUT", key, 900);
  if (!url) return fail(503, "FILES_NOT_READY", "Armazenamento indisponível");
  return json(200, { ok: true, url, key });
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

async function checkAdmin(event) {
  const h = event.headers || {};
  const got = Buffer.from(String(h["x-admin-token"] || ""));
  const want = Buffer.from(String(env.ADMIN_TOKEN || ""));
  if (want.length >= 24 && got.length === want.length && crypto.timingSafeEqual(got, want)) {
    return { ok: true, who: "senha mestra" };
  }
  const s = verifyToken(String(h["x-admin-session"] || ""), keys().pub, "adm");
  if (!s || !adminEmails().includes(s.email)) return { ok: false };
  // Se a sessao inclui sv, valida contra sessionVersion atual do usuario (revogacao imediata)
  if (s.sub) {
    const u = await store.getUser(s.sub);
    if (!u || u.deleted || u.blocked || (s.sv || 0) !== (u.sessionVersion || 0)) return { ok: false };
  }
  return { ok: true, who: `${s.email}${s.did ? " (app)" : ""}` };
}

/** Painel: entra com e-mail e senha de uma conta do app que esteja na lista ADMIN_EMAILS. */
async function routeAdminLogin(body, now = Date.now()) {
  const email = cleanEmail(body?.email);
  if (!adminEmails().includes(email)) return fail(401, "ADMIN_ONLY", "E-mail ou senha incorretos");
  if (await tooManyFailures("admin:" + email, now)) return fail(429, "TOO_MANY", "Muitas tentativas. Espere 1 hora.");
  const sub = await subForEmail(email);
  const user = sub ? await store.getUser(sub) : null;
  const cfg = await store.getAppConfig();
  const unverifiedBlock = emailVerifyRequired(cfg) && user?.emailVerified === false;
  if (!user || user.deleted || user.blocked || user.pending || unverifiedBlock || !user.passwordHash || !checkPassword(body?.password, user.passwordHash)) {
    await store.countFailure(failKey("admin:" + email, now));
    return fail(401, "ADMIN_ONLY", "E-mail ou senha incorretos");
  }
  const session = await signTokenAsync({ typ: "adm", email, sub: user.sub, sv: user.sessionVersion || 0, iat: now, exp: now + 12 * 3_600_000 }, keys().priv);
  return json(200, { ok: true, session, email });
}

const safeUser = (u) => { const { passwordHash, lastPurchaseToken, ...rest } = u; return { ...rest, hasPassword: !!passwordHash }; };

const ADMIN_READ_ONLY = new Set(["/admin/api/overview", "/admin/api/user-detail", "/admin/api/user-files", "/admin/api/logs", "/admin/api/audit", "/admin/api/coupon-uses"]);

async function routeAdmin(path, body, who = "admin") {
  if (!ADMIN_READ_ONLY.has(path)) {
    const { password, sendReset, ...safe } = body || {};
    await store.log("ADMIN", path.replace("/admin/api/", ""), { who, ...safe });
  }
  return routeAdminInner(path, body);
}

async function routeAdminInner(path, body) {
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
      const versions = {};
      rows.forEach((u) => { if (u.lastAppVersion) versions[u.lastAppVersion] = (versions[u.lastAppVersion] || 0) + 1; });
      // MRR real: somente assinantes pagos (exclui vitalicio, cupom, cortesia, teste)
      const paying = rows.filter((u) => u.status === "active" && u.plan && !["vitalicio", "cupom", "cortesia", "teste"].includes(u.plan));
      const today = dayKey(now);
      const traffic = (await store.listQuotas(today)).map((q) => ({ sub: q.sub, n: q.n, email: rows.find((u) => u.sub === q.sub)?.email || q.sub }));
      const trialsEndedOrConverted = rows.filter((u) => u.trialUsed).length;
      const conversionRate = trialsEndedOrConverted > 0 ? Math.round((paying.length / trialsEndedOrConverted) * 1000) / 10 : 0;
      return json(200, {
        ok: true,
        totals: { users: rows.length, active: count("active"), trial: count("trial"), expired: count("expired"), blocked: count("blocked"), pending: rows.filter((x) => x.pending).length },
        stats: {
          seen24h: rows.filter((u) => (u.lastSeenAt || 0) > now - DAY).length,
          new7d: rows.filter((u) => (u.createdAt || 0) > now - 7 * DAY).length,
          trialsEnding3d: rows.filter((u) => u.status === "trial" && u.until && u.until < now + 3 * DAY).length,
          paying: paying.length, lifetime: rows.filter((u) => u.lifetime).length,
          conversionRate,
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
        users: rows.sort((a, b) => (b.lastSeenAt || b.createdAt || 0) - (a.lastSeenAt || a.createdAt || 0)),
        devices, coupons, appConfig: cfg, pricing: price, leads,
        versions: rawVersions.map((v) => ({ ...v, url: v.uploaded ? apkUrl(v) : "" })),
        codes: codes.filter((c) => c.plain && c.exp > now).map(({ hash, ...c }) => c),
        loginCodes: loginCodes.filter((c) => !c.used && (c.expiresAt || 0) > now)
      });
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
      if (body.resetTrial) { d.trialUsed = false; }
      await store.putDevice(d);
      return json(200, { ok: true, device: d });
    }
    case "/admin/api/coupon": {
      const code = cleanCode(body.code) || crypto.randomBytes(4).toString("hex").toUpperCase();
      const parseExp = (raw) => {
        if (!raw) return null;
        const t = Date.parse(String(raw) + "T23:59:59-03:00");
        return Number.isNaN(t) ? null : t;
      };
      const c = {
        code, type: body.type === "lifetime" ? "lifetime" : "days", days: Number(body.days) || 0,
        maxUses: Number(body.maxUses) || 0, uses: 0, active: body.active !== false,
        expiresAt: parseExp(body.expiresAt), note: String(body.note || ""), createdAt: now
      };
      const existing = await store.getCoupon(code);
      if (body.update) {
        if (!existing) return fail(404, "NOT_FOUND", "Cupom não encontrado");
        if ("active" in body) existing.active = body.active !== false;
        if ("maxUses" in body) existing.maxUses = Number(body.maxUses) || 0;
        if ("expiresAt" in body) existing.expiresAt = parseExp(body.expiresAt);
        if ("note" in body) existing.note = String(body.note || "");
        if ("days" in body && existing.type === "days" && Number(body.days) > 0) existing.days = Number(body.days);
        await store.putCoupon(existing);
        return json(200, { ok: true, coupon: existing });
      }
      if (c.type === "days" && c.days <= 0) return fail(400, "BAD_REQUEST", "Informe os dias do cupom");
      if (existing) return fail(409, "EXISTS", "Já existe um cupom com esse código");
      await store.putCoupon(c);
      return json(200, { ok: true, coupon: c });
    }
    case "/admin/api/app-config": {
      const cfg = { ...(await store.getAppConfig()) };
      if (!Object.keys(body).length) Object.assign(cfg, { minVersionCode: 0, latestVersionCode: 0, updateUrl: "", message: "" });
      for (const k of ["minVersionCode", "latestVersionCode"]) if (k in body) cfg[k] = Number(body[k]) || 0;
      for (const k of ["updateUrl", "message"]) if (k in body) cfg[k] = String(body[k] || "");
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
  return json(200, await statusPayload(user, r.s.did, body?.appVersion, priv));
}

async function routeAdminFromApp(body, now = Date.now()) {
  const { pub, priv } = keys();
  const r = await sessionFrom(body, pub);
  if (r.err) return r.err;
  const email = String(r.user.email || "").toLowerCase();
  const devices = (env.ADMIN_DEVICES || "").split(",").map((x) => x.trim()).filter(Boolean);
  if (!adminEmails().includes(email) || (devices.length && !devices.includes(r.s.did))) {
    await store.log("ADMIN", "painel negado", { email, did: r.s.did });
    return fail(403, "ADMIN_ONLY", "Painel só para o dono do app");
  }
  const session = await signTokenAsync({ typ: "adm", email, sub: r.user.sub, sv: r.user.sessionVersion || 0, did: r.s.did, iat: now, exp: now + 12 * 3_600_000 }, priv);
  return json(200, { ok: true, session, url: "/admin" });
}

let adminHtml = null;
let landingHtml = null;
function adminPage() {
  if (!adminHtml) adminHtml = readFileSync(new URL("./admin.html", import.meta.url), "utf8");
  return { statusCode: 200, headers: htmlHeaders, body: adminHtml };
}
function landingPage() {
  if (!landingHtml) landingHtml = readFileSync(new URL("./landing.html", import.meta.url), "utf8");
  return { statusCode: 200, headers: htmlHeaders, body: landingHtml };
}
const LEGAL_STYLE = `<style>body{margin:0;background:#0e1116;color:#eef2f7;font:15px/1.6 system-ui,-apple-system,sans-serif;padding:32px 18px}.box{max-width:720px;margin:0 auto;background:#161b24;border:1px solid #263042;border-radius:18px;padding:28px}h1{margin:0 0 12px;font-size:24px}h2{font-size:17px;margin:24px 0 6px}p,li{color:#b6c2d3}ul,ol{padding-left:20px}a{color:#facc15;text-decoration:none;font-weight:600}.tag{display:inline-block;padding:4px 10px;border-radius:999px;background:#facc1522;color:#facc15;font-size:12px;font-weight:700;margin-bottom:10px}.muted{font-size:13px;color:#8a97aa}</style>`;

function contactLine() {
  const mail = String(env.SUPPORT_EMAIL || "").trim();
  return mail
    ? `<p>Dúvidas ou pedidos sobre seus dados: <a href="mailto:${mail}">${mail}</a>.</p>`
    : `<p>Dúvidas ou pedidos sobre seus dados: pelo próprio aplicativo, em <strong>Conta › Ajuda</strong>.</p>`;
}

function deleteAccountPage() {
  const body = `<!DOCTYPE html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Excluir conta — Ligeirinho</title>${LEGAL_STYLE}</head>
  <body><div class="box"><span class="tag">PRIVACIDADE & LGPD</span><h1>Exclusão de conta — Ligeirinho</h1>
  <p>Você pode apagar sua conta e seus dados a qualquer momento, pelo próprio aplicativo:</p>
  <ol><li>Abra o <strong>Ligeirinho</strong> no celular.</li><li>Toque no ícone de <strong>pessoa</strong> no topo e entre em <strong>Minha conta</strong>.</li><li>Em <strong>Privacidade e conta</strong>, toque em <strong>Excluir minha conta</strong> e confirme.</li></ol>
  <p><strong>O que é apagado:</strong> na hora, nome, sobrenome, data de nascimento, gênero, senha e sessões; em até 1 dia, as cópias guardadas na conta (áreas do mapa, ajustes, favoritos, histórico de corridas e ganhos e registros de diagnóstico).</p>
  <p><strong>O que fica guardado:</strong> só o e-mail, marcado como excluído, para impedir um novo período grátis com a mesma conta, e os registros de pagamento que a lei exige.</p>
  <p>Se você tiver assinatura ativa, cancele também na Google Play, em <em>Pagamentos e assinaturas</em>, para evitar novas cobranças.</p>
  ${contactLine()}
  <p><a href="/privacidade">Política de privacidade</a> · <a href="/">Página inicial</a></p></div></body></html>`;
  return { statusCode: 200, headers: htmlHeaders, body };
}

function privacyPage() {
  const body = `<!DOCTYPE html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Política de privacidade — Ligeirinho</title>${LEGAL_STYLE}</head>
  <body><div class="box"><span class="tag">PRIVACIDADE & LGPD</span><h1>Política de privacidade — Ligeirinho</h1>
  <p class="muted">Última atualização: 22/11/2026</p>
  <p>O Ligeirinho é um aplicativo para motoristas de aplicativos de corrida. Ele analisa as ofertas de corrida que aparecem no celular do motorista e mostra se elas passam nos filtros que o próprio motorista configurou (valor, distância, áreas do mapa e outros). Esta página explica quais dados o app usa, para quê, e o que você pode fazer com eles.</p>
  <p>O Ligeirinho é um app independente e não tem vínculo com os aplicativos de corrida em que é usado.</p>

  <h2>1. Acessibilidade (leitura da tela)</h2>
  <p>O app usa o serviço de Acessibilidade do Android para:</p>
  <ul><li>ler as ofertas de corrida que aparecem na tela dos apps de corrida que você escolher no Ligeirinho (valor, distâncias, tempo, endereços de embarque e destino e nota do passageiro);</li>
  <li>quando você liga o aceite ou a recusa automática, tocar nos botões dessas ofertas de acordo com os seus filtros. Com o automático desligado, o app só mostra o resultado e você decide.</li></ul>
  <p>A tela só é analisada quando um dos apps escolhidos está aberto, e a leitura acontece no seu celular. O app não lê senhas nem mensagens. Você pode desligar a Acessibilidade quando quiser, nas configurações do Android.</p>

  <h2>2. Localização</h2>
  <p>Com a sua permissão, o app usa a localização do celular, inclusive em segundo plano enquanto o filtro está ligado, para calcular a distância e o tempo até o embarque das ofertas e conferir se o embarque está nas áreas que você marcou. Para calcular a rota com o trânsito, a sua posição é enviada ao nosso servidor, que faz o cálculo e não guarda a posição.</p>

  <h2>3. Dados da conta</h2>
  <ul><li><strong>Cadastro:</strong> nome, sobrenome, e-mail, data de nascimento e gênero; ou os dados básicos da sua conta Google, se você entrar com o Google.</li>
  <li><strong>Aparelho:</strong> um identificador do app no aparelho, o modelo do celular e a versão do app, para manter a licença presa à sua conta e evitar uso indevido.</li>
  <li><strong>Assinatura:</strong> o plano e o status do pagamento. O pagamento é processado pela Google Play ou pelo Mercado Pago (na versão instalada fora da loja); não recebemos nem guardamos dados do seu cartão.</li></ul>

  <h2>4. O que fica guardado na sua conta</h2>
  <p>Para você não perder nada ao trocar de celular, o app guarda na sua conta: as áreas do mapa e os ajustes do filtro, os favoritos, e o histórico de corridas e ganhos que você registra (com valor, data e endereços de embarque e destino).</p>

  <h2>5. Endereços das ofertas</h2>
  <p>Para conferir se um endereço está dentro das suas áreas e calcular a rota, o app envia o endereço da oferta ao nosso servidor, que consulta serviços de mapa e devolve o resultado. Esses endereços não ficam ligados à sua conta.</p>

  <h2>6. Com quem compartilhamos</h2>
  <p>Não vendemos seus dados. Usamos apenas fornecedores necessários para o app funcionar: Amazon Web Services (servidor, armazenamento e mapas), Google (login com Google e pagamentos pela Google Play) e Mercado Pago (pagamentos via Pix ou cartão na versão instalada por arquivo). Também podemos fornecer dados quando a lei exigir.</p>

  <h2>7. Segurança e prazo</h2>
  <p>Os dados trafegam com criptografia (HTTPS) e ficam em servidores na região de São Paulo. Guardamos os dados enquanto a conta existir. Registros de diagnóstico só são enviados quando essa opção está ligada no app (a versão da Google Play não envia).</p>

  <h2>8. Seus direitos e exclusão</h2>
  <p>Você pode ver e corrigir seus dados no app e apagar sua conta a qualquer momento em <strong>Minha conta › Excluir minha conta</strong>. Veja o que é apagado em <a href="/excluir-conta">Exclusão de conta</a>.</p>
  ${contactLine()}
  <p><a href="/excluir-conta">Exclusão de conta</a> · <a href="/">Página inicial</a></p></div></body></html>`;
  return { statusCode: 200, headers: htmlHeaders, body };
}

function paymentReturnPage(event) {
  const st = String(event?.queryStringParameters?.status || "").toLowerCase();
  const approved = st === "approved";
  const pending = st === "pending" || st === "in_process";
  const tag = approved ? "PAGAMENTO CONFIRMADO" : pending ? "PAGAMENTO PENDENTE" : "PAGAMENTO NÃO CONCLUÍDO";
  const title = approved ? "Pagamento aprovado!" : pending ? "Aguardando confirmação" : "Pagamento cancelado ou recusado";
  const desc = approved
    ? "Seu plano será ativado automaticamente no Ligeirinho. Toque no botão abaixo se o app não abrir sozinho."
    : pending
      ? "Assim que o Mercado Pago confirmar o pagamento, seu acesso será liberado dentro do app."
      : "Nenhuma cobrança foi concluída. Volte para o aplicativo para tentar novamente ou escolher Pix.";
  const autoScript = approved ? `<script>setTimeout(function(){location.href="ligeirinho://pagamento/retorno";},600);</script>` : "";
  const body = `<!DOCTYPE html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${title} — Ligeirinho</title>${LEGAL_STYLE}<style>.cta{display:inline-block;margin-top:16px;background:#E14C86;color:#fff;padding:13px 22px;border-radius:12px;font-weight:700}</style></head>
  <body><div class="box"><span class="tag">${tag}</span><h1>${title}</h1><p>${desc}</p>
  <p><a class="cta" href="ligeirinho://pagamento/retorno">Voltar para o Ligeirinho</a></p></div>${autoScript}</body></html>`;
  return { statusCode: 200, headers: htmlHeaders, body };
}

// ---------------------------------------------------------------- tarefa diaria (agendador da AWS)
const LOG_KEEP_MS = 30 * DAY;

/**
 * Roda uma vez por dia, chamada pelo EventBridge Scheduler direto na Lambda (nunca pela internet).
 * Hoje: apaga registros do formato antigo (users/<conta>/logs/) com mais de 30 dias; os novos (logs/) o
 * proprio S3 apaga. Devolve um resumo.
 */
export async function dailyJob(now = Date.now()) {
  const all = await listObjects("users/").catch(() => []);
  const old = all.filter((o) => o.key.includes("/logs/") && o.lastModified && now - o.lastModified > LOG_KEEP_MS);
  let removed = 0;
  for (const o of old) if (await deleteObject(o.key).catch(() => false)) removed++;
  const summary = { ok: true, tarefa: "diaria", arquivosVerificados: all.length, registrosAntigosApagados: removed, encontrados: old.length };
  console.log(`tarefa diaria: ${JSON.stringify(summary)}`);
  return summary;
}

// ---------------------------------------------------------------- entrada
export async function handler(event) {
  await loadSecrets();
  // Agendador: chama a Lambda direto com {"tarefa":"diaria"}; pedido da internet sempre tem requestContext
  if (event && !event.requestContext && event.tarefa === "diaria") return await dailyJob();
  const method = event.requestContext?.http?.method || "GET";
  const path = event.rawPath || "/";
  let body = {};
  if (event.body) {
    try {
      const parsed = JSON.parse(event.isBase64Encoded ? Buffer.from(event.body, "base64").toString("utf8") : event.body);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return fail(400, "BAD_JSON", "Corpo inválido");
      body = parsed;
    } catch {
      if (path === "/v1/billing/mp/webhook") body = {};
      else return fail(400, "BAD_JSON", "Corpo inválido");
    }
  }
  try {
    if (method === "GET" && path === "/health") return json(200, { ok: true, ts: Date.now() });
    if (method === "GET" && path === "/robots.txt") {
      return { statusCode: 200, headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "public, max-age=86400" }, body: "User-agent: *\nAllow: /\nDisallow: /admin\n" };
    }
    if (method === "GET" && (path === "/" || path === "/index.html")) return landingPage();
    if (method === "GET" && (path === "/excluir-conta" || path === "/delete-account")) return deleteAccountPage();
    if (method === "GET" && (path === "/privacidade" || path === "/privacy" || path === "/privacy-policy")) return privacyPage();
    if (method === "GET" && path === "/pagamento/retorno") return paymentReturnPage(event);
    if (method === "GET" && (path === "/admin" || path === "/admin/")) return adminPage();
    if (method === "GET" && (path === "/download" || path === "/baixar")) {
      const live = (await store.listVersions()).filter((v) => v.active && v.uploaded).sort((a, b) => b.versionCode - a.versionCode)[0];
      if (!live) return { statusCode: 404, headers: { "Content-Type": "text/plain; charset=utf-8" }, body: "Nenhuma versão disponível" };
      return { statusCode: 302, headers: { Location: apkUrl(live, 300), "Cache-Control": "no-store" }, body: "" };
    }
    if (path === "/admin/api/login" && method === "POST") return await routeAdminLogin(body);
    if (path.startsWith("/admin/api/")) {
      const adm = await checkAdmin(event);
      if (!adm.ok) return fail(401, "ADMIN_ONLY", "Entre de novo no painel");
      return await routeAdmin(path, body, adm.who);
    }
    if (method === "GET" && path === "/v1/app-config") {
      const { cfg, gate } = await updateInfo(Number(event.queryStringParameters?.v) || 0);
      return json(200, { ok: true, update: { ...gate, updateUrl: gate.apk ? "" : gate.updateUrl }, pricing: pricing(cfg) });
    }
    if (method === "GET") return fail(404, "NOT_FOUND", "Página não encontrada");
    if (method !== "POST") return fail(405, "METHOD", "Use POST");
    switch (path) {
      case "/v1/lead": return await routePublicLead(body, event);
      case "/v1/auth/google": return await routeGoogle(body);
      case "/v1/auth/code": return await routeLoginCode(body);
      case "/v1/auth/register": return await routeRegister(body);
      case "/v1/auth/verify": return await routeVerify(body);
      case "/v1/auth/login": return await routePasswordLogin(body);
      case "/v1/auth/forgot": return await routeForgot(body);
      case "/v1/auth/reset": return await routeReset(body);
      case "/v1/auth/resend": return await routeResend(body);
      case "/v1/profile": return await routeProfile(body);
      case "/v1/account/delete": return await routeDeleteOwnAccount(body);
      case "/v1/license": return await routeLicense(body);
      case "/v1/coupon/redeem": return await routeRedeem(body);
      case "/v1/billing/verify": return await routeBilling(body);
      case "/v1/billing/rtdn": return await routeBillingRtdn(body, event);
      case "/v1/billing/mp/create": return await routeMpCreate(body, event);
      case "/v1/billing/mp/status": return await routeMpStatus(body);
      case "/v1/billing/mp/webhook": return await routeMpWebhook(body, event);
      case "/v1/traffic": return await routeTraffic(body);
      case "/v1/geocode": return await routeGeocode(body);
      case "/v1/sync/upload": return await routeSyncUpload(body);
      case "/v1/sync/done": return await routeSyncDone(body);
      case "/v1/sync/info": return await routeSyncInfo(body);
      case "/v1/command/done": return await routeCommandDone(body);
      case "/v1/admin/session": return await routeAdminFromApp(body);
      default: return fail(404, "NOT_FOUND", "Rota não encontrada");
    }
  } catch (e) {
    console.error("erro", path, e);
    return fail(500, "SERVER_ERROR", "Erro no servidor, tente de novo");
  }
}
