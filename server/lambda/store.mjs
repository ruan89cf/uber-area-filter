// Armazenamento: DynamoDB (tabela unica, chaves pk/sk). Com STORE=memory usa um Map (testes locais).
import crypto from "node:crypto";

const TABLE = process.env.TABLE_NAME || "filtro-inteligente";
const tokenHash = (token) => crypto.createHash("sha256").update(String(token || "")).digest("hex");

function memoryStore() {
  const m = new Map();
  const k = (pk, sk) => `${pk}|${sk}`;
  const get = async (pk, sk) => (m.has(k(pk, sk)) ? structuredClone(m.get(k(pk, sk))) : null);
  const put = async (pk, sk, item) => { m.set(k(pk, sk), structuredClone({ ...item, pk, sk })); };
  const putIfAbsent = async (pk, sk, item) => {
    if (m.has(k(pk, sk))) return false;
    m.set(k(pk, sk), structuredClone({ ...item, pk, sk }));
    return true;
  };
  const scan = async (prefix, skEq) => [...m.values()].filter((v) => v.pk.startsWith(prefix) && (!skEq || v.sk === skEq)).map((v) => structuredClone(v));
  const query = async (pk, limit = 50) => [...m.values()].filter((v) => v.pk === pk).sort((a, b) => (a.sk < b.sk ? 1 : -1)).slice(0, limit).map((v) => structuredClone(v));
  const del = async (pk, sk) => { m.delete(k(pk, sk)); };
  const add = async (pk, sk, field, n) => {
    const it = (await get(pk, sk)) || {};
    it[field] = (it[field] || 0) + n;
    await put(pk, sk, it);
    return it[field];
  };
  const incrementCouponUses = async (pk, sk, maxUses) => {
    const it = await get(pk, sk);
    if (!it) return false;
    const cur = Number(it.uses) || 0;
    if (maxUses > 0 && cur >= maxUses) return false;
    it.uses = cur + 1;
    await put(pk, sk, it);
    return true;
  };
  return { get, put, putIfAbsent, scan, query, del, add, incrementCouponUses, _m: m };
}

async function dynamoStore() {
  const { DynamoDBClient } = await import("@aws-sdk/client-dynamodb");
  const { DynamoDBDocumentClient, GetCommand, PutCommand, ScanCommand, UpdateCommand, QueryCommand, DeleteCommand } = await import("@aws-sdk/lib-dynamodb");
  const doc = DynamoDBDocumentClient.from(new DynamoDBClient({}), { marshallOptions: { removeUndefinedValues: true } });
  return {
    get: async (pk, sk) => (await doc.send(new GetCommand({ TableName: TABLE, Key: { pk, sk } }))).Item || null,
    put: async (pk, sk, item) => { await doc.send(new PutCommand({ TableName: TABLE, Item: { ...item, pk, sk } })); },
    putIfAbsent: async (pk, sk, item) => {
      try {
        await doc.send(new PutCommand({
          TableName: TABLE,
          Item: { ...item, pk, sk },
          ConditionExpression: "attribute_not_exists(pk)"
        }));
        return true;
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") return false;
        throw e;
      }
    },
    scan: async (prefix, skEq) => {
      const out = [];
      let start;
      do {
        const r = await doc.send(new ScanCommand({
          TableName: TABLE, ExclusiveStartKey: start,
          FilterExpression: skEq ? "begins_with(pk, :p) AND sk = :s" : "begins_with(pk, :p)",
          ExpressionAttributeValues: skEq ? { ":p": prefix, ":s": skEq } : { ":p": prefix }
        }));
        out.push(...(r.Items || []));
        start = r.LastEvaluatedKey;
      } while (start);
      return out;
    },
    // Somente para contadores temporarios (quotas diarias e tentativas de login): TTL de 3 dias
    add: async (pk, sk, field, n) => {
      const r = await doc.send(new UpdateCommand({
        TableName: TABLE, Key: { pk, sk }, UpdateExpression: "ADD #f :n SET #t = :ttl",
        ExpressionAttributeNames: { "#f": field, "#t": "ttl" },
        ExpressionAttributeValues: { ":n": n, ":ttl": Math.floor(Date.now() / 1000) + 3 * 86400 }, ReturnValues: "UPDATED_NEW"
      }));
      return r.Attributes[field];
    },
    // Incremento atomico de cupom SEM ttl (evita que o DynamoDB apague o cupom 3 dias depois do primeiro uso!)
    incrementCouponUses: async (pk, sk, maxUses) => {
      try {
        const params = {
          TableName: TABLE,
          Key: { pk, sk },
          UpdateExpression: "ADD #u :one REMOVE #t",
          ExpressionAttributeNames: { "#u": "uses", "#t": "ttl" },
          ExpressionAttributeValues: { ":one": 1 }
        };
        if (maxUses > 0) {
          params.ConditionExpression = "attribute_not_exists(#u) OR #u < :max";
          params.ExpressionAttributeValues[":max"] = maxUses;
        }
        await doc.send(new UpdateCommand(params));
        return true;
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") return false;
        throw e;
      }
    },
    query: async (pk, limit = 50) => (await doc.send(new QueryCommand({
      TableName: TABLE, KeyConditionExpression: "pk = :p", ExpressionAttributeValues: { ":p": pk }, ScanIndexForward: false, Limit: limit
    }))).Items || [],
    del: async (pk, sk) => { await doc.send(new DeleteCommand({ TableName: TABLE, Key: { pk, sk } })); }
  };
}

let backendPromise = null;
const backend = () => (backendPromise ||= (process.env.STORE === "memory" ? Promise.resolve(memoryStore()) : dynamoStore()));
const strip = (it) => { if (!it) return it; const { pk, sk, ...rest } = it; return rest; };

// Cache curto em memoria (60 s) para evitar DynamoDB Scan em cada chamada de licenca / app-config
const CACHE_TTL_MS = 60_000;
let cfgCache = { at: 0, val: null };
let versionsCache = { at: 0, val: null };

export const store = {
  invalidateCache() {
    cfgCache = { at: 0, val: null };
    versionsCache = { at: 0, val: null };
  },
  async getUser(sub) { return strip(await (await backend()).get(`USER#${sub}`, "PROFILE")); },
  async putUser(u) { await (await backend()).put(`USER#${u.sub}`, "PROFILE", u); },
  async listUsers() { return (await (await backend()).scan("USER#", "PROFILE")).map(strip); },
  async getDevice(did) { return did ? strip(await (await backend()).get(`DEVICE#${did}`, "META")) : null; },
  async putDevice(d) { await (await backend()).put(`DEVICE#${d.did}`, "META", d); },
  async listDevices() { return (await (await backend()).scan("DEVICE#", "META")).map(strip); },
  async getCoupon(code) { return strip(await (await backend()).get(`COUPON#${code}`, "META")); },
  async putCoupon(c) {
    // Garante que nenhum campo ttl antigo permaneca no cupom ao salvar/editar
    const { ttl: _drop, ...clean } = c || {};
    await (await backend()).put(`COUPON#${clean.code}`, "META", clean);
  },
  async listCoupons() { return (await (await backend()).scan("COUPON#", "META")).map(strip); },
  async couponUsedBy(code, sub) { return !!(await (await backend()).get(`COUPON#${code}`, `USED#${sub}`)); },
  /** Resgate atomico de cupom: garante uso unico por conta, respeita maxUses e nao coloca TTL no cupom. */
  async markCouponUsedAtomic(code, sub, maxUses, at) {
    const b = await backend();
    const inserted = await b.putIfAbsent(`COUPON#${code}`, `USED#${sub}`, { at });
    if (!inserted) return { ok: false, code: "COUPON_ALREADY" };
    const incOk = await b.incrementCouponUses(`COUPON#${code}`, "META", Number(maxUses) || 0);
    if (!incOk) {
      await b.del(`COUPON#${code}`, `USED#${sub}`);
      return { ok: false, code: "COUPON_USED_UP" };
    }
    return { ok: true };
  },
  async getLoginCode(code) { return strip(await (await backend()).get(`LOGINCODE#${code}`, "META")); },
  async putLoginCode(lc) {
    const ttl = Math.floor((lc.expiresAt || (Date.now() + 7 * 86400_000)) / 1000) + 86400;
    await (await backend()).put(`LOGINCODE#${lc.code}`, "META", { ...lc, ttl });
  },
  async getAppConfig() {
    const now = Date.now();
    if (cfgCache.val && now - cfgCache.at < CACHE_TTL_MS) return structuredClone(cfgCache.val);
    const val = strip(await (await backend()).get("CONFIG", "APP")) || {};
    cfgCache = { at: now, val };
    return structuredClone(val);
  },
  async putAppConfig(cfg) {
    await (await backend()).put("CONFIG", "APP", cfg);
    cfgCache = { at: Date.now(), val: structuredClone(cfg) };
  },
  async getPurchaseOwner(token) {
    const b = await backend();
    const hashed = await b.get(`PURCHASE#${tokenHash(token)}`, "META");
    if (hashed?.sub) return hashed.sub;
    // Compatibilidade com compras gravadas no formato antigo (slice 200)
    return (await b.get(`PURCHASE#${String(token || "").slice(0, 200)}`, "META"))?.sub || null;
  },
  async setPurchaseOwner(token, sub) {
    await (await backend()).put(`PURCHASE#${tokenHash(token)}`, "META", { sub, at: Date.now() });
  },
  /** Reivindica atomicamente um purchaseToken: evita race condition de duas contas usando o mesmo recibo. */
  async claimPurchaseOwner(token, sub) {
    const b = await backend();
    const pk = `PURCHASE#${tokenHash(token)}`;
    const inserted = await b.putIfAbsent(pk, "META", { sub, at: Date.now() });
    if (inserted) return { ok: true };
    const existing = await this.getPurchaseOwner(token);
    return { ok: existing === sub, owner: existing };
  },
  // Pedidos Mercado Pago (exclusivo da versao APK sideload)
  async getMpOrder(id) { return id ? strip(await (await backend()).get(`MPORDER#${id}`, "META")) : null; },
  async putMpOrder(order) { await (await backend()).put(`MPORDER#${order.id}`, "META", order); },
  /** Garante atomicamente que um pagamento MP aprovado so libera dias uma unica vez para uma conta. */
  async claimMpOrderApproval(orderId, mpPaymentId, sub, at) {
    const ownerClaim = await this.claimPurchaseOwner(`mp:${mpPaymentId}`, sub);
    if (!ownerClaim.ok) return { ok: false, reason: "OTHER_ACCOUNT" };
    const newlyApproved = await (await backend()).putIfAbsent(`MPORDER#${orderId}`, "APPROVED", {
      mpPaymentId: String(mpPaymentId),
      sub,
      at
    });
    return { ok: true, newlyApproved };
  },
  async claimMpOrderRefund(orderId, mpPaymentId, at) {
    const newlyRefunded = await (await backend()).putIfAbsent(`MPORDER#${orderId}`, "REFUNDED", {
      mpPaymentId: String(mpPaymentId),
      at
    });
    return { newlyRefunded };
  },
  async getQuota(sub, day) { return Number((await (await backend()).get(`QUOTA#${sub}#${day}`, "TRAFFIC"))?.n) || 0; },
  async incrementQuota(sub, day) { return (await backend()).add(`QUOTA#${sub}#${day}`, "TRAFFIC", "n", 1); },
  // Buscas de endereco na AWS: contador separado (o painel soma tudo que comeca com "QUOTA#" como transito)
  async getGeoQuota(sub, day) { return Number((await (await backend()).get(`GEOQ#${sub}#${day}`, "GEOCODE"))?.n) || 0; },
  async incrementGeoQuota(sub, day) { return (await backend()).add(`GEOQ#${sub}#${day}`, "GEOCODE", "n", 1); },
  // Cache compartilhado de geocodificacao (permitido pela AWS com IntendedUse: "Storage"): nao gasta cota diaria
  async getGeoCache(key) {
    const it = strip(await (await backend()).get(`GEOC#${key}`, "V1"));
    if (!it) return null;
    if (it.ttl && it.ttl < Math.floor(Date.now() / 1000)) return null;
    return it;
  },
  async putGeoCache(key, results, source = "aws", ttlDays = 60) {
    const now = Date.now();
    const ttl = Math.floor(now / 1000) + ttlDays * 86400;
    await (await backend()).put(`GEOC#${key}`, "V1", { results, source, at: now, ttl });
  },
  async log(sub, what, data) {
    const at = Date.now();
    const ttl = Math.floor(at / 1000) + 30 * 86400;
    const sk = `${String(at).padStart(13, "0")}#${crypto.randomBytes(2).toString("hex")}`;
    await (await backend()).put(`LOG#${sub}`, sk, { what, data: JSON.stringify(data || {}).slice(0, 500), at, ttl });
  },
  async listLogs(sub) {
    const b = await backend();
    if (b.query) return (await b.query(`LOG#${sub}`)).map(strip);
    return (await b.scan(`LOG#${sub}`)).map(strip).sort((x, y) => y.at - x.at).slice(0, 50);
  },
  // conta por e-mail: indice e-mail -> sub (Google, senha e codigo caem na mesma conta)
  async subForEmail(email) { return (await (await backend()).get(`EMAIL#${email}`, "META"))?.sub || null; },
  async linkEmail(email, sub) { await (await backend()).put(`EMAIL#${email}`, "META", { sub }); },
  // codigos de 6 digitos (confirmar e-mail / trocar senha)
  async getCode(email, purpose) { return strip(await (await backend()).get(`CODE#${email}`, purpose)); },
  async putCode(email, purpose, c) { await (await backend()).put(`CODE#${email}`, purpose, c); },
  async delCode(email, purpose) { await (await backend()).put(`CODE#${email}`, purpose, { exp: 0, used: true, ttl: Math.floor(Date.now() / 1000) + 3600 }); },
  async listCodes() { return (await (await backend()).scan("CODE#")).map((x) => ({ ...strip(x), email: x.pk.slice(5), purpose: x.sk })); },
  async countFailure(key) { return (await backend()).add(`FAIL#${key}`, "N", "n", 1); },
  // versoes do app (APK no S3): guarda em particao unica VERSIONS para evitar full-table Scan em /v1/license
  async getVersion(code) {
    const b = await backend();
    const sk = `V#${String(Number(code) || 0).padStart(8, "0")}`;
    return strip(await b.get("VERSIONS", sk)) || strip(await b.get(`VERSION#${code}`, "META"));
  },
  async putVersion(v) {
    const b = await backend();
    const sk = `V#${String(Number(v.versionCode) || 0).padStart(8, "0")}`;
    await Promise.all([
      b.put("VERSIONS", sk, v),
      b.put(`VERSION#${v.versionCode}`, "META", v)
    ]);
    versionsCache = { at: 0, val: null };
  },
  async delVersion(code) {
    const b = await backend();
    const sk = `V#${String(Number(code) || 0).padStart(8, "0")}`;
    await Promise.all([
      b.del("VERSIONS", sk),
      b.del(`VERSION#${code}`, "META")
    ]);
    versionsCache = { at: 0, val: null };
  },
  async listVersions() {
    const now = Date.now();
    if (versionsCache.val && now - versionsCache.at < CACHE_TTL_MS) return structuredClone(versionsCache.val);
    const b = await backend();
    let list = (await b.query("VERSIONS", 100)).map(strip).sort((a, b2) => b2.versionCode - a.versionCode);
    if (!list.length) {
      // Migracao automatica unica das versoes antigas (VERSION#<code>) para particao VERSIONS (Query)
      const legacy = (await b.scan("VERSION#", "META")).map(strip).sort((a, b2) => b2.versionCode - a.versionCode);
      if (legacy.length) {
        await Promise.all(legacy.map((v) => b.put("VERSIONS", `V#${String(Number(v.versionCode) || 0).padStart(8, "0")}`, v)));
        list = legacy;
      }
    }
    versionsCache = { at: now, val: list };
    return structuredClone(list);
  },
  // copias de seguranca da conta (zonas, ganhos) e registros enviados
  async getBackup(sub, kind) { return strip(await (await backend()).get(`BACKUP#${sub}`, kind)); },
  async putBackup(sub, kind, b) { await (await backend()).put(`BACKUP#${sub}`, kind, b); },
  async listBackups(sub) { return (await (await backend()).query(`BACKUP#${sub}`)).map((x) => ({ ...strip(x), kind: x.sk })); },
  async addLogFile(sub, f) {
    const ttl = Math.floor((f.at || Date.now()) / 1000) + 30 * 86400;
    await (await backend()).put(`LOGFILE#${sub}`, `${f.at}`, { ...f, ttl });
  },
  async delBackup(sub, kind) { await (await backend()).del(`BACKUP#${sub}`, kind); },
  async delLogFile(sub, at) { await (await backend()).del(`LOGFILE#${sub}`, `${at}`); },
  async listLogFiles(sub, limit = 60) { return (await (await backend()).query(`LOGFILE#${sub}`, limit)).map(strip); },
  async listLoginCodes() { return (await (await backend()).scan("LOGINCODE#", "META")).map(strip); },
  async listCouponUses(code) {
    return (await (await backend()).query(`COUPON#${code}`, 500)).filter((x) => String(x.sk).startsWith("USED#"))
      .map((x) => ({ sub: x.sk.slice(5), at: x.at }));
  },
  /** Consultas de transito do dia (QUOTA#<sub>#<dia>). */
  async listQuotas(day) {
    return (await (await backend()).scan("QUOTA#")).filter((x) => x.pk.endsWith("#" + day))
      .map((x) => ({ sub: x.pk.slice(6, -(day.length + 1)), n: Number(x.n) || 0 }));
  },
  // Leads (interessados do site e funil comercial)
  async getLead(id) { return id ? strip(await (await backend()).get(`LEAD#${id}`, "META")) : null; },
  async putLead(lead) { await (await backend()).put(`LEAD#${lead.id}`, "META", lead); },
  async delLead(id) { await (await backend()).del(`LEAD#${id}`, "META"); },
  async listLeads() {
    return (await (await backend()).scan("LEAD#", "META")).map(strip).sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
  },
  _backend: backend
};
