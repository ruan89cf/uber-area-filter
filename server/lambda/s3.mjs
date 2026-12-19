// Links temporarios do S3 (assinatura SigV4 feita aqui, sem biblioteca extra).
// O app e o painel enviam/baixam arquivos direto no S3 com esses links (APK, backups, registros).
import crypto from "node:crypto";

const REGION = process.env.FILES_REGION || process.env.AWS_REGION || "sa-east-1";
export const BUCKET = () => process.env.FILES_BUCKET || "";

const hmac = (key, s) => crypto.createHmac("sha256", key).update(s).digest();
const sha = (s) => crypto.createHash("sha256").update(s).digest("hex");
const enc = (s) => encodeURIComponent(s).replace(/[!'()*]/g, (c) => "%" + c.charCodeAt(0).toString(16).toUpperCase());

/**
 * Link assinado para GET/PUT/DELETE de um objeto. `expires` em segundos (max 7 dias).
 * Quando `downloadName` e informado em GET, forca download (Content-Disposition: attachment).
 */
export function presign(method, key, expires = 3600, now = new Date(), creds = process.env, downloadName = "", extraQuery = {}, extraHeaders = {}) {
  const bucket = BUCKET();
  if (!bucket || !creds.AWS_ACCESS_KEY_ID) return "";
  const host = `${bucket}.s3.${REGION}.amazonaws.com`;
  const amzDate = now.toISOString().replace(/[-:]/g, "").replace(/\.\d{3}/, "");
  const day = amzDate.slice(0, 8);
  const scope = `${day}/${REGION}/s3/aws4_request`;
  const path = key ? "/" + key.split("/").map(enc).join("/") : "/";
  const hdrs = { host };
  for (const [hk, hv] of Object.entries(extraHeaders || {})) {
    if (hv != null && String(hv) !== "") hdrs[String(hk).toLowerCase().trim()] = String(hv).trim();
  }
  const signedKeys = Object.keys(hdrs).sort();
  const signedHeaders = signedKeys.join(";");
  const canonicalHeaders = signedKeys.map((hk) => `${hk}:${hdrs[hk]}\n`).join("");
  const q = {
    "X-Amz-Algorithm": "AWS4-HMAC-SHA256",
    "X-Amz-Credential": `${creds.AWS_ACCESS_KEY_ID}/${scope}`,
    "X-Amz-Date": amzDate,
    "X-Amz-Expires": String(Math.min(Math.max(1, expires), 604800)),
    "X-Amz-SignedHeaders": signedHeaders
  };
  if (creds.AWS_SESSION_TOKEN) q["X-Amz-Security-Token"] = creds.AWS_SESSION_TOKEN;
  Object.assign(q, extraQuery);
  if (method === "GET" && downloadName) {
    const safe = String(downloadName).replace(/[^A-Za-z0-9._-]/g, "_").slice(0, 80) || "arquivo";
    q["response-content-disposition"] = `attachment; filename="${safe}"`;
  }
  const query = Object.keys(q).sort().map((k) => `${enc(k)}=${enc(q[k])}`).join("&");
  const canonical = [method, path, query, canonicalHeaders, signedHeaders, "UNSIGNED-PAYLOAD"].join("\n");
  const toSign = ["AWS4-HMAC-SHA256", amzDate, scope, sha(canonical)].join("\n");
  let k = hmac("AWS4" + creds.AWS_SECRET_ACCESS_KEY, day);
  k = hmac(k, REGION); k = hmac(k, "s3"); k = hmac(k, "aws4_request");
  const sig = crypto.createHmac("sha256", k).update(toSign).digest("hex");
  return `https://${host}${path}?${query}&X-Amz-Signature=${sig}`;
}

/** Apaga um objeto (usado ao remover versao ou barrar arquivo grande demais). */
export async function deleteObject(key) {
  const url = presign("DELETE", key, 60);
  if (!url) return false;
  const r = await fetch(url, { method: "DELETE", signal: AbortSignal.timeout(5000) }).catch(() => null);
  return !!r && (r.ok || r.status === 204 || r.status === 404);
}

/** Apaga varios objetos em lotes paralelos (evita timeout de 30 s ao excluir conta com muitos arquivos). */
export async function deleteObjectsBatch(keys, concurrency = 15) {
  const unique = [...new Set((keys || []).filter(Boolean))];
  let deleted = 0;
  const failed = [];
  for (let i = 0; i < unique.length; i += concurrency) {
    const slice = unique.slice(i, i + concurrency);
    const res = await Promise.all(slice.map(async (k) => ({ k, ok: await deleteObject(k).catch(() => false) })));
    for (const r of res) {
      if (r.ok) deleted++;
      else failed.push(r.k);
    }
  }
  return { deleted, failed };
}

const unxml = (s) => s.replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&amp;/g, "&");

/** Lista as chaves que comecam com `prefix` (ate `max`). Usado para apagar tudo de uma conta. */
export async function listKeys(prefix, max = 5000) {
  return (await listObjects(prefix, max)).map((o) => o.key);
}

/** Lista objetos com data e tamanho: [{ key, lastModified (ms), size }]. */
export async function listObjects(prefix, max = 20000) {
  const out = [];
  let token = "";
  while (out.length < max) {
    const extra = { "list-type": "2", prefix };
    if (token) extra["continuation-token"] = token;
    const url = presign("GET", "", 60, new Date(), process.env, "", extra);
    if (!url) break;
    const r = await fetch(url, { signal: AbortSignal.timeout(5000) }).catch(() => null);
    if (!r || !r.ok) break;
    const xml = await r.text();
    for (const c of xml.matchAll(/<Contents>([\s\S]*?)<\/Contents>/g)) {
      const key = c[1].match(/<Key>([^<]*)<\/Key>/);
      if (!key) continue;
      const lm = c[1].match(/<LastModified>([^<]*)<\/LastModified>/);
      const size = c[1].match(/<Size>(\d+)<\/Size>/);
      out.push({ key: unxml(key[1]), lastModified: lm ? Date.parse(lm[1]) : 0, size: size ? Number(size[1]) : 0 });
    }
    const next = xml.match(/<NextContinuationToken>([^<]*)<\/NextContinuationToken>/);
    if (!next || !/<IsTruncated>true<\/IsTruncated>/.test(xml)) break;
    token = unxml(next[1]);
  }
  return out.slice(0, max);
}

/** Confere se o objeto existe e devolve o tamanho. */
export async function headObject(key) {
  const url = presign("HEAD", key, 60);
  if (!url) return null;
  const r = await fetch(url, { method: "HEAD", signal: AbortSignal.timeout(5000) }).catch(() => null);
  if (!r || !r.ok) return null;
  return { size: Number(r.headers.get("content-length")) || 0 };
}
