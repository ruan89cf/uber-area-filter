// Testes do servidor com banco em memoria:  node --test server.test.mjs
import test from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";

process.env.STORE = "memory";
const { privateKey, publicKey } = crypto.generateKeyPairSync("ec", { namedCurve: "prime256v1" });
process.env.SIGNING_PRIVATE_KEY_B64 = Buffer.from(privateKey.export({ type: "pkcs8", format: "pem" })).toString("base64");
process.env.SIGNING_PUBLIC_KEY_B64 = Buffer.from(publicKey.export({ type: "spki", format: "pem" })).toString("base64");
process.env.ADMIN_TOKEN = "admin-token-de-teste-com-mais-de-24-chars";

const { handler, verifyToken, trialDecision, computeStatus } = await import("./index.mjs");
const pubPem = publicKey.export({ type: "spki", format: "pem" });

const call = async (path, body, admin = false, method = "POST") => {
  const [rawPath, qs] = path.split("?");
  const r = await handler({
    rawPath, queryStringParameters: qs ? Object.fromEntries(new URLSearchParams(qs)) : undefined,
    requestContext: { http: { method } }, body: body ? JSON.stringify(body) : undefined,
    headers: admin ? { "x-admin-token": process.env.ADMIN_TOKEN } : {}
  });
  return { status: r.statusCode, body: r.headers["Content-Type"].includes("json") ? JSON.parse(r.body) : r.body };
};
const login = (email, deviceId, appVersion = 21) => call("/admin/api/test-login", { email, deviceId, appVersion }, true);

test("conta e celular novos ganham 7 dias; licenca assinada e valida", async () => {
  const r = await login("a@x.com", "cel-A");
  assert.equal(r.status, 200);
  assert.equal(r.body.status, "trial");
  assert.equal(r.body.trialGranted, true);
  const lic = verifyToken(r.body.license, pubPem, "lic");
  assert.equal(lic.st, "trial");
  assert.equal(lic.did, "cel-A");
  assert.ok(lic.exp - Date.now() <= 6 * 3600_000 + 1000);
});

test("regra do teste: conta usada OU celular usado = sem teste", async () => {
  await login("b@x.com", "cel-B");                      // b + cel-B: ganha
  const sameDeviceNewAccount = await login("c@x.com", "cel-B");
  assert.equal(sameDeviceNewAccount.body.trialGranted, false);
  assert.equal(sameDeviceNewAccount.body.status, "expired");
  assert.equal(sameDeviceNewAccount.body.license, null);
  const sameAccountNewDevice = await login("b@x.com", "cel-NOVO");
  assert.equal(sameAccountNewDevice.body.trialGranted, false);
  assert.equal(sameAccountNewDevice.body.status, "trial"); // continua no teste que ja tinha
  const bothNew = await login("d@x.com", "cel-D");
  assert.equal(bothNew.body.trialGranted, true);
  assert.deepEqual(trialDecision({ trialUsed: true }, null).grant, false);
});

test("cupom de dias e vitalicio; nao usa duas vezes; esgota", async () => {
  await call("/admin/api/coupon", { code: "IRMAO", type: "lifetime", note: "irmao" }, true);
  await call("/admin/api/coupon", { code: "MAIS30", type: "days", days: 30, maxUses: 1 }, true);
  const u = await login("c@x.com", "cel-B"); // sem teste
  const r1 = await call("/v1/coupon/redeem", { session: u.body.session, code: "mais30" });
  assert.equal(r1.status, 200);
  assert.equal(r1.body.status, "active");
  assert.ok(r1.body.until > Date.now() + 29 * 86400_000);
  const again = await call("/v1/coupon/redeem", { session: u.body.session, code: "MAIS30" });
  assert.equal(again.body.code, "COUPON_ALREADY");
  const other = await login("e@x.com", "cel-E");
  const usedUp = await call("/v1/coupon/redeem", { session: other.body.session, code: "MAIS30" });
  assert.equal(usedUp.body.code, "COUPON_USED_UP");
  const life = await call("/v1/coupon/redeem", { session: other.body.session, code: "IRMAO" });
  assert.equal(life.body.plan, "vitalicio");
  assert.equal(life.body.until, null);
  const bad = await call("/v1/coupon/redeem", { session: other.body.session, code: "NAOEXISTE" });
  assert.equal(bad.body.code, "COUPON_INVALID");
  // desativar pelo painel (so code + update) e o cupom deixa de valer
  const off = await call("/admin/api/coupon", { code: "IRMAO", update: true, active: false }, true);
  assert.equal(off.body.coupon.active, false);
  const third = await login("l@x.com", "cel-L");
  assert.equal((await call("/v1/coupon/redeem", { session: third.body.session, code: "IRMAO" })).body.code, "COUPON_INVALID");
});

test("bloqueio de conta e de celular", async () => {
  const u = await login("f@x.com", "cel-F");
  const sub = (await call("/admin/api/overview", {}, true)).body.users.find((x) => x.email === "f@x.com").sub;
  await call("/admin/api/user", { sub, blocked: true, reason: "pagamento contestado" }, true);
  const lic = await call("/v1/license", { session: u.body.session, appVersion: 21 });
  assert.equal(lic.status, 403);
  assert.equal(lic.body.message, "pagamento contestado");
  await call("/admin/api/device", { did: "cel-G", blocked: true, reason: "celular banido" }, true);
  const g = await login("g@x.com", "cel-G");
  assert.equal(g.body.code, "DEVICE_BLOCKED");
});

test("um celular por conta: login em outro celular derruba o anterior", async () => {
  const first = await login("h@x.com", "cel-H1");
  await login("h@x.com", "cel-H2");
  const old = await call("/v1/license", { session: first.body.session, appVersion: 21 });
  assert.equal(old.body.code, "OTHER_DEVICE");
});

test("atualizacao obrigatoria trava a licenca; opcional so avisa", async () => {
  await call("/admin/api/app-config", { minVersionCode: 22, latestVersionCode: 23, updateUrl: "https://exemplo", message: "Nova versão" }, true);
  const old = await login("i@x.com", "cel-I", 21);
  assert.equal(old.body.update.mustUpdate, true);
  assert.equal(old.body.license, null);
  const mid = await call("/v1/license", { session: old.body.session, appVersion: 22 });
  assert.equal(mid.body.update.mustUpdate, false);
  assert.equal(mid.body.update.hasUpdate, true);
  assert.ok(mid.body.license);
  const pub = await call("/v1/app-config?v=21", null, false, "GET");
  assert.equal(pub.status, 200);
  await call("/admin/api/app-config", {}, true);
});

test("sessao falsa ou adulterada e recusada; admin sem senha nao entra", async () => {
  const u = await login("j@x.com", "cel-J");
  const [body, sig] = u.body.session.split(".");
  const forged = Buffer.from(JSON.stringify({ ...JSON.parse(Buffer.from(body, "base64url")), sub: "outro" })).toString("base64url") + "." + sig;
  assert.equal((await call("/v1/license", { session: forged })).status, 401);
  assert.equal((await call("/admin/api/overview", {})).status, 401);
  assert.equal(computeStatus({ trialEndsAt: Date.now() - 1 }).status, "expired");
});

test("ids estranhos sao limpos antes de ir para o painel", async () => {
  const r = await login("k@x.com", "cel'><script>alert(1)</script>");
  assert.equal(r.status, 200);
  const devices = (await call("/admin/api/overview", {}, true)).body.devices;
  assert.ok(devices.every((d) => /^[A-Za-z0-9_-]+$/.test(d.did)));
});

test("codigo de acesso: entra uma vez so, ligado ao e-mail", async () => {
  const c = await call("/admin/api/login-code", { email: "Irmao@Gmail.com" }, true);
  assert.equal(c.status, 200);
  const code = c.body.loginCode.code;
  const r = await call("/v1/auth/code", { code: code.toLowerCase(), deviceId: "cel-code", appVersion: 21 });
  assert.equal(r.status, 200);
  assert.equal(r.body.account.email, "irmao@gmail.com");
  assert.equal(r.body.status, "trial");
  const again = await call("/v1/auth/code", { code, deviceId: "cel-code2", appVersion: 21 });
  assert.equal(again.body.code, "CODE_INVALID");
});

test("APK modificado nao recebe licenca quando o certificado esta configurado", async () => {
  process.env.APK_CERT_SHA256 = "ab".repeat(32);
  const bad = await call("/admin/api/test-login", { email: "m@x.com", deviceId: "cel-M", cert: "00".repeat(32) }, true);
  assert.equal(bad.body.code, "APP_MODIFIED");
  const good = await call("/admin/api/test-login", { email: "m@x.com", deviceId: "cel-M", cert: "AB".repeat(32) }, true);
  assert.equal(good.status, 200);
  delete process.env.APK_CERT_SHA256;
});

const profile = { firstName: "Ana", lastName: "Souza", birthDate: "1990-05-20", gender: "feminino" };

test("cadastro por e-mail sem exigencia de codigo (padrao enquanto SES aguarda) entra direto com teste gratis", async () => {
  const bad = await call("/v1/auth/register", { email: "direto@x.com", password: "123", ...profile, deviceId: "cel-DIR" });
  assert.equal(bad.body.code, "WEAK_PASSWORD");
  const young = await call("/v1/auth/register", { email: "direto@x.com", password: "senha-forte", ...profile, birthDate: "2015-01-01", deviceId: "cel-DIR" });
  assert.equal(young.body.code, "BAD_PROFILE");
  const reg = await call("/v1/auth/register", { email: "Direto@X.com", password: "senha-forte", ...profile, deviceId: "cel-DIR", appVersion: 33 });
  assert.equal(reg.status, 200);
  assert.notEqual(reg.body.needVerify, true);
  assert.equal(reg.body.status, "trial");
  assert.equal(reg.body.trialGranted, true);
  assert.ok(reg.body.session);
  assert.ok(reg.body.license);
  assert.equal(reg.body.account.firstName, "Ana");
  assert.equal(reg.body.account.profileComplete, true);
  const pw = await call("/v1/auth/login", { email: "direto@x.com", password: "senha-forte", deviceId: "cel-DIR" });
  assert.equal(pw.status, 200);
  const pwBad = await call("/v1/auth/login", { email: "direto@x.com", password: "errada123", deviceId: "cel-DIR" });
  assert.equal(pwBad.body.code, "BAD_LOGIN");
  const dup = await call("/v1/auth/register", { email: "direto@x.com", password: "outra-senha", ...profile, deviceId: "cel-DIR" });
  assert.equal(dup.body.code, "EMAIL_EXISTS");
});

test("cadastro por e-mail com verificacao ligada pelo painel: confirma com codigo e ganha teste", async () => {
  await call("/admin/api/settings", { requireEmailVerify: true }, true);
  const reg = await call("/v1/auth/register", { email: "Nova@X.com", password: "senha-forte", ...profile });
  assert.equal(reg.status, 200);
  assert.equal(reg.body.needVerify, true);
  // antes de confirmar nao entra
  const early = await call("/v1/auth/login", { email: "nova@x.com", password: "senha-forte", deviceId: "cel-N" });
  assert.equal(early.body.code, "EMAIL_NOT_VERIFIED");
  const wrong = await call("/v1/auth/verify", { email: "nova@x.com", code: "000000", deviceId: "cel-N" });
  assert.equal(wrong.body.code, "CODE_INVALID");
  const ok = await call("/v1/auth/verify", { email: "nova@x.com", code: reg.body.testCode, deviceId: "cel-N", appVersion: 23 });
  assert.equal(ok.status, 200);
  assert.equal(ok.body.status, "trial");
  assert.equal(ok.body.trialGranted, true);
  assert.equal(ok.body.account.firstName, "Ana");
  assert.equal(ok.body.account.profileComplete, true);
  // volta para o padrao (sem exigir codigo)
  await call("/admin/api/settings", { requireEmailVerify: false }, true);
});

test("esqueci a senha: codigo troca a senha; conta do codigo de acesso e a mesma do e-mail", async () => {
  const c = await call("/admin/api/login-code", { email: "irmao2@x.com" }, true);
  const first = await call("/v1/auth/code", { code: c.body.loginCode.code, deviceId: "cel-R" });
  assert.equal(first.status, 200);
  const f = await call("/v1/auth/forgot", { email: "irmao2@x.com" });
  assert.ok(f.body.testCode);
  const r = await call("/v1/auth/reset", { email: "irmao2@x.com", code: f.body.testCode, password: "nova-senha-1", deviceId: "cel-R" });
  assert.equal(r.status, 200);
  assert.equal(r.body.account.hasPassword, true);
  assert.equal(r.body.trialGranted, false);   // mesma conta, teste ja usado
  assert.equal(r.body.status, "trial");
  assert.equal(r.body.account.profileComplete, false);
  const p = await call("/v1/profile", { session: r.body.session, ...profile });
  assert.equal(p.body.account.profileComplete, true);
});

test("dias de teste e precos vem do painel; assinar no teste guarda os dias que sobraram", async () => {
  await call("/admin/api/settings", { trialDays: 10, priceDaily: 2, priceMonthly: 24.9, priceQuarterlyMonthly: 19.9 }, true);
  const u = await login("p@x.com", "cel-P");
  assert.equal(u.body.trialDays, 10);
  assert.equal(u.body.pricing.daily, 2);
  assert.equal(u.body.pricing.monthly, 24.9);
  assert.equal(u.body.pricing.quarterlyMonthly, 19.9);
  assert.equal(u.body.pricing.quarterlyTotal, 59.7);
  assert.ok(u.body.until > Date.now() + 9.9 * 86400_000);
  await call("/admin/api/settings", { trialDays: 7 }, true);
  const { applyPurchase } = await import("./index.mjs");
  const now = Date.now();
  const paid = applyPurchase({ trialEndsAt: now + 5 * 86400_000 }, now + 30 * 86400_000, "plano_mensal", now);
  assert.equal(Math.round((paid.paidUntil - now) / 86400_000), 35);
  const renewed = applyPurchase(paid, now + 60 * 86400_000, "plano_mensal", now + 30 * 86400_000);
  assert.equal(Math.round((renewed.paidUntil - now) / 86400_000), 65);
});

test("versoes: obrigatoria trava, opcional so avisa", async () => {
  const { versionGate } = await import("./index.mjs");
  const versions = [
    { versionCode: 23, active: true, uploaded: true, mandatory: false, notes: "melhorias", s3Key: "a" },
    { versionCode: 22, active: true, uploaded: true, mandatory: true, s3Key: "b" },
    { versionCode: 24, active: false, uploaded: true, mandatory: true, s3Key: "c" }
  ];
  const old = versionGate(21, {}, versions, () => "url");
  assert.equal(old.mustUpdate, true);
  assert.equal(old.latestVersionCode, 23);
  assert.equal(old.updateUrl, "url");
  const mid = versionGate(22, {}, versions, () => "url");
  assert.equal(mid.mustUpdate, false);
  assert.equal(mid.hasUpdate, true);
  assert.equal(mid.message, "melhorias");
  assert.equal(versionGate(23, {}, versions).hasUpdate, false);
});

test("painel entra com e-mail e senha so para administradores", async () => {
  process.env.ADMIN_EMAILS = "dono@x.com";
  await call("/v1/auth/register", { email: "dono@x.com", password: "senha-do-dono", ...profile, deviceId: "cel-DONO" });
  const bad = await call("/admin/api/login", { email: "dono@x.com", password: "errada" });
  assert.equal(bad.status, 401);
  const ok = await call("/admin/api/login", { email: "dono@x.com", password: "senha-do-dono" });
  assert.equal(ok.status, 200);
  const r = await handler({ rawPath: "/admin/api/overview", requestContext: { http: { method: "POST" } }, body: "{}", headers: { "x-admin-session": ok.body.session } });
  assert.equal(r.statusCode, 200);
  assert.ok(!JSON.parse(r.body).users.some((u) => u.passwordHash));
  const notAdmin = await call("/admin/api/login", { email: "nova@x.com", password: "senha-forte" });
  assert.equal(notAdmin.status, 401);
});

test("link assinado do S3 tem formato SigV4", async () => {
  const { presign } = await import("./s3.mjs");
  process.env.FILES_BUCKET = "balde";
  const url = presign("GET", "users/x/a b.gz", 60, new Date("2026-01-01T00:00:00Z"), { AWS_ACCESS_KEY_ID: "AKID", AWS_SECRET_ACCESS_KEY: "seg" });
  assert.match(url, /^https:\/\/balde\.s3\.sa-east-1\.amazonaws\.com\/users\/x\/a%20b\.gz\?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=AKID%2F20260101%2Fsa-east-1%2Fs3%2Faws4_request/);
  assert.match(url, /X-Amz-Signature=[0-9a-f]{64}$/);
  delete process.env.FILES_BUCKET;
});

test("painel: data exata, aviso, comando, encerrar sessao e apagar conta", async () => {
  const u = await login("q@x.com", "cel-Q");
  const sub = (await call("/admin/api/overview", {}, true)).body.users.find((x) => x.email === "q@x.com").sub;
  const until = await call("/admin/api/user", { sub, setUntil: "2030-01-31" }, true);
  assert.equal(new Date(until.body.user.until).getUTCFullYear(), 2030);
  await call("/admin/api/user", { sub, notice: "Oi! Teste de aviso" }, true);
  const cmd = await call("/admin/api/user", { sub, command: { type: "wipe_earnings_before", day: "2026-11-19" } }, true);
  const lic = await call("/v1/license", { session: u.body.session, appVersion: 26 });
  assert.equal(lic.body.notice.text, "Oi! Teste de aviso");
  assert.equal(lic.body.commands[0].type, "wipe_earnings_before");
  const done = await call("/v1/command/done", { session: u.body.session, id: cmd.body.command.id, result: "3 apagados" });
  assert.equal(done.body.commands.length, 0);
  const reset = await call("/admin/api/user", { sub, sendReset: true }, true);
  assert.match(reset.body.resetCode, /^\d{6}$/);
  await call("/admin/api/user", { sub, revokeSessions: true }, true);
  assert.equal((await call("/v1/license", { session: u.body.session })).body.code, "SESSION_INVALID");
  await call("/admin/api/user", { sub, deleteAccount: true }, true);
  const back = await login("q@x.com", "cel-Q-novo");
  assert.equal(back.body.trialGranted, false);   // apagou e voltou: sem novo teste
  const audit = await call("/admin/api/audit", {}, true);
  assert.ok(audit.body.events.some((e) => e.what === "user"));
});

test("manutencao trava todos menos o dono; painel pelo app so para o dono", async () => {
  process.env.ADMIN_EMAILS = "dono@x.com";
  const owner = await call("/v1/auth/login", { email: "dono@x.com", password: "senha-do-dono", deviceId: "cel-DONO" });
  assert.equal(owner.status, 200);
  const other = await login("r@x.com", "cel-R2");
  await call("/admin/api/settings", { maintenance: { on: true, message: "Manutenção rápida" } }, true);
  const o = await call("/v1/license", { session: other.body.session });
  assert.equal(o.body.license, null);
  assert.equal(o.body.maintenance, "Manutenção rápida");
  const d = await call("/v1/license", { session: owner.body.session });
  assert.ok(d.body.license);
  assert.equal(d.body.account.isAdmin, true);
  await call("/admin/api/settings", { maintenance: { on: false } }, true);
  const adm = await call("/v1/admin/session", { session: owner.body.session });
  assert.equal(adm.status, 200);
  const r = await handler({ rawPath: "/admin/api/overview", requestContext: { http: { method: "POST" } }, body: "{}", headers: { "x-admin-session": adm.body.session } });
  assert.equal(r.statusCode, 200);
  assert.ok(JSON.parse(r.body).stats.signups);
  assert.equal((await call("/v1/admin/session", { session: other.body.session })).status, 403);
  process.env.ADMIN_DEVICES = "outro-celular";
  assert.equal((await call("/v1/admin/session", { session: owner.body.session })).status, 403);
  delete process.env.ADMIN_DEVICES;
});

test("site publico, health, excluir-conta e gestao completa de leads", async () => {
  const h = await call("/health", null, false, "GET");
  assert.equal(h.status, 200);
  assert.equal(h.body.ok, true);

  const site = await call("/", null, false, "GET");
  assert.equal(site.status, 200);
  assert.match(site.body, /7 dias grátis/i);

  const delPage = await call("/excluir-conta", null, false, "GET");
  assert.equal(delPage.status, 200);
  assert.match(delPage.body, /Exclusão de conta/i);

  const lead = await call("/v1/lead", { name: "Carlos Moto", whatsapp: "(21) 99999-1111", city: "Rio de Janeiro", vehicle: "moto", apps: "99 e Uber" });
  assert.equal(lead.status, 200);
  assert.ok(lead.body.id);

  const ov = await call("/admin/api/overview", {}, true);
  assert.ok(ov.body.leads.some((l) => l.id === lead.body.id && l.status === "novo"));

  const upd = await call("/admin/api/lead", { id: lead.body.id, status: "contatado", note: "Mandei WhatsApp" }, true);
  assert.equal(upd.status, 200);
  assert.equal(upd.body.lead.status, "contatado");

  const rem = await call("/admin/api/lead", { id: lead.body.id, remove: true }, true);
  assert.equal(rem.status, 200);
});

test("seguranca: autoexclusao, sessao em outro deviceId, cupom sem TTL, email com aspas, certs multiplos", async () => {
  // E-mail com aspas (prevencao de XSS) e recusado
  const badEmail = await call("/v1/auth/register", { email: "x'onclick=1@a.com", password: "senha-forte", ...profile });
  assert.equal(badEmail.status, 400);

  // Sessao restaurada em outro aparelho (deviceId diferente) e barrada com 409 OTHER_DEVICE
  const u = await login("selfdel@x.com", "cel-SD1");
  const wrongDev = await call("/v1/license", { session: u.body.session, deviceId: "cel-SD2", appVersion: 32 });
  assert.equal(wrongDev.status, 409);
  assert.equal(wrongDev.body.code, "OTHER_DEVICE");

  // Autoexclusao apaga dados e invalida sessao; recadastro permitido sem novo teste gratis
  const del = await call("/v1/account/delete", { session: u.body.session, deviceId: "cel-SD1" });
  assert.equal(del.status, 200);
  const afterDel = await call("/v1/license", { session: u.body.session, deviceId: "cel-SD1" });
  assert.equal(afterDel.status, 401);
  const rereg = await call("/v1/auth/register", { email: "selfdel@x.com", password: "nova-senha-123", ...profile, deviceId: "cel-SD3" });
  assert.equal(rereg.status, 200);
  assert.equal(rereg.body.trialGranted, false);

  // Lista de certificados separados por virgula
  process.env.APK_CERT_SHA256 = "aa".repeat(32) + "," + "bb".repeat(32);
  const okCert = await call("/admin/api/test-login", { email: "cert2@x.com", deviceId: "cel-C2", cert: "bb".repeat(32) }, true);
  assert.equal(okCert.status, 200);
  delete process.env.APK_CERT_SHA256;

  // Cortesia nao infla MRR
  const cort = await login("cortesia@x.com", "cel-CORT");
  const cSub = (await call("/admin/api/overview", {}, true)).body.users.find((x) => x.email === "cortesia@x.com").sub;
  await call("/admin/api/user", { sub: cSub, addDays: 15 }, true);
  const ov2 = await call("/admin/api/overview", {}, true);
  assert.equal(ov2.body.stats.mrr, 0);
});

test("busca de endereco (AWS) pelo servidor: sessao, perto do motorista e contador proprio", async () => {
  const u = await login("geo@x.com", "cel-geo");
  const realFetch = globalThis.fetch;
  let sent = null;
  globalThis.fetch = async (url, opts) => {
    sent = { url: String(url), body: JSON.parse(opts.body) };
    return new Response(JSON.stringify({ ResultItems: [{
      PlaceType: "PointAddress", Position: [-43.29455, -22.79083], MatchScores: { Overall: 0.61 },
      Address: { Street: "Rua Raul Soares", AddressNumber: "271", District: "Parque Duque", Locality: "Duque de Caxias", Region: { Code: "RJ" } }
    }] }), { status: 200, headers: { "Content-Type": "application/json" } });
  };
  try {
    const g = await call("/v1/geocode", { session: u.body.session, q: "Avenida Raul Soares, 282, Parque Duque, RJ", near: [-22.8, -43.29] });
    assert.equal(g.status, 200);
    assert.ok(sent.url.startsWith("https://places.geo.sa-east-1.amazonaws.com/v2/geocode"));
    assert.deepEqual(sent.body.BiasPosition, [-43.29, -22.8]);
    assert.deepEqual(sent.body.Filter, { IncludeCountries: ["BRA"] });
    assert.equal(sent.body.IntendedUse, "SingleUse");
    const h = g.body.results[0];
    assert.equal(h.street, "Rua Raul Soares");
    assert.equal(h.number, "271");
    assert.equal(h.district, "Parque Duque");
    assert.equal(h.region, "RJ");
    assert.equal(h.lat, -22.79083);
    assert.equal(h.bbox, null); // so rua sem numero traz a caixa da rua
    assert.equal(g.body.used, 1);
    // nao mexe no contador de transito do painel
    const q2 = await call("/v1/geocode", { session: u.body.session, q: "Rua Caçapava, Jardim Gramacho, RJ" });
    assert.equal(q2.body.used, 2);
    assert.equal(sent.body.BiasPosition, undefined);
    // sem sessao valida nao busca
    const bad = await call("/v1/geocode", { session: "falsa", q: "Rua A, 10" });
    assert.notEqual(bad.status, 200);
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("geocode: cache compartilhado no servidor NAO conta no limite de 300/dia e mantem IntendedUse Storage", async () => {
  const u1 = await login("cache1@x.com", "cel-gc1");
  const u2 = await login("cache2@x.com", "cel-gc2");
  const realFetch = globalThis.fetch;
  let fetchCount = 0;
  let lastBody = null;
  globalThis.fetch = async (url, opts) => {
    fetchCount++;
    lastBody = JSON.parse(opts.body);
    return new Response(JSON.stringify({ ResultItems: [{
      PlaceType: "PointAddress", Position: [-43.29455, -22.79083], MatchScores: { Overall: 0.9 },
      Address: { Street: "Rua Exemplo Cache", AddressNumber: "100", District: "Centro", Locality: "Duque de Caxias", Region: { Code: "RJ" } }
    }] }), { status: 200, headers: { "Content-Type": "application/json" } });
  };
  try {
    await call("/admin/api/settings", { geocodeIntendedUse: "Storage" }, true);
    const q = "Rua Exemplo Cache, 100, Centro, Duque de Caxias, RJ";
    const first = await call("/v1/geocode", { session: u1.body.session, q, near: [-22.79, -43.29] });
    assert.equal(first.status, 200);
    assert.equal(first.body.cached, false);
    assert.equal(first.body.source, "aws");
    assert.equal(first.body.used, 1);
    assert.equal(lastBody.IntendedUse, "Storage");
    assert.equal(fetchCount, 1);

    // Mesma busca pelo mesmo usuario -> vem do cache, NAO chama AWS e NAO incrementa cota
    const second = await call("/v1/geocode", { session: u1.body.session, q, near: [-22.791, -43.291] });
    assert.equal(second.status, 200);
    assert.equal(second.body.cached, true);
    assert.equal(second.body.used, 1);
    assert.equal(fetchCount, 1);

    // Outro motorista na mesma regiao -> tambem vem do cache com 0 gasto de cota
    const other = await call("/v1/geocode", { session: u2.body.session, q, near: [-22.792, -43.292] });
    assert.equal(other.status, 200);
    assert.equal(other.body.cached, true);
    assert.equal(other.body.used, 0);
    assert.equal(other.body.results[0].street, "Rua Exemplo Cache");
    assert.equal(fetchCount, 1);
  } finally {
    await call("/admin/api/settings", { geocodeIntendedUse: "SingleUse" }, true);
    globalThis.fetch = realFetch;
  }
});

test("geocode: base IBGE CNEFE 2022 resolve Rio e Duque de Caxias sem chamar AWS nem gastar cota", async () => {
  const fs = await import("node:fs/promises");
  const os = await import("node:os");
  const path = await import("node:path");
  const zlib = await import("node:zlib");
  const { fnv1aBucket, clearCnefeCache } = await import("./cnefe.mjs");

  const tmpDir = await fs.mkdtemp(path.join(os.tmpdir(), "cnefe-test-"));
  const caxiasDir = path.join(tmpDir, "duque-de-caxias");
  await fs.mkdir(caxiasDir, { recursive: true });
  const bucket = fnv1aBucket("raul soares");
  const shard = {
    "raul soares": [{
      t: "rua",
      s: "Rua Raul Soares",
      d: "Parque Duque",
      b: [-43.296, -22.792, -43.293, -22.789],
      p: [[271, -22.79083, -43.29455], [282, -22.79092, -43.29461]]
    }]
  };
  await fs.writeFile(path.join(caxiasDir, `${bucket}.json.gz`), zlib.gzipSync(JSON.stringify(shard)));

  process.env.CNEFE_DIR = tmpDir;
  clearCnefeCache();
  const u = await login("cnefe@x.com", "cel-cnefe");
  const realFetch = globalThis.fetch;
  let awsCalls = 0;
  globalThis.fetch = async () => {
    awsCalls++;
    return new Response(JSON.stringify({ ResultItems: [] }), { status: 200, headers: { "Content-Type": "application/json" } });
  };
  try {
    // 1) Numero exato no CNEFE (Avenida x Rua funciona igual) -> source=cnefe, 0 AWS, used=0
    const exact = await call("/v1/geocode", {
      session: u.body.session,
      q: "Avenida Raul Soares, 282, Parque Duque, Duque de Caxias, RJ",
      near: [-22.79, -43.29]
    });
    assert.equal(exact.status, 200);
    assert.equal(exact.body.source, "cnefe");
    assert.equal(exact.body.used, 0);
    assert.equal(awsCalls, 0);
    assert.equal(exact.body.results[0].street, "Rua Raul Soares");
    assert.equal(exact.body.results[0].number, "282");
    assert.equal(exact.body.results[0].type, "PointAddress");

    // 2) Numero vizinho (280 -> 282) tambem resolve no CNEFE sem gastar AWS
    const neigh = await call("/v1/geocode", {
      session: u.body.session,
      q: "Rua Raul Soares, 280, Parque Duque, Duque de Caxias, RJ",
      near: [-22.79, -43.29]
    });
    assert.equal(neigh.status, 200);
    assert.equal(neigh.body.source, "cnefe");
    assert.equal(neigh.body.results[0].number, "282");
    assert.equal(awsCalls, 0);

    // 3) Sem numero -> retorna Street com bbox
    const streetOnly = await call("/v1/geocode", {
      session: u.body.session,
      q: "Rua Raul Soares, Parque Duque, Duque de Caxias, RJ",
      near: [-22.79, -43.29]
    });
    assert.equal(streetOnly.status, 200);
    assert.equal(streetOnly.body.source, "cnefe");
    assert.equal(streetOnly.body.results[0].type, "Street");
    assert.equal(streetOnly.body.results[0].bbox.length, 4);
    assert.equal(awsCalls, 0);

    // 4) Outra cidade fora de Rio/Caxias (Nova Iguacu) pula CNEFE e vai na AWS
    const otherCity = await call("/v1/geocode", {
      session: u.body.session,
      q: "Rua Raul Soares, 282, Centro, Nova Iguaçu, RJ",
      near: [-22.75, -43.45]
    });
    assert.equal(otherCity.status, 200);
    assert.equal(otherCity.body.source, "aws");
    assert.equal(awsCalls, 1);
  } finally {
    globalThis.fetch = realFetch;
    delete process.env.CNEFE_DIR;
    clearCnefeCache();
    await fs.rm(tmpDir, { recursive: true, force: true });
  }
});

test("IBGE Brasil todo (v2): acha a cidade pelo texto ou pela posicao e nao mistura homonimos", async () => {
  const fs = await import("node:fs/promises");
  const path = await import("node:path");
  const os = await import("node:os");
  const zlib = await import("node:zlib");
  const { lookupCnefe, fnv1aBucket, clearCnefeCache } = await import("./cnefe.mjs");
  const dir = await fs.mkdtemp(path.join(os.tmpdir(), "cnefe-v2-"));
  await fs.writeFile(path.join(dir, "municipios.json"), JSON.stringify({
    "3304557": { n: "Rio de Janeiro", uf: "RJ", lat: -22.92, lng: -43.42 },
    "3301702": { n: "Duque de Caxias", uf: "RJ", lat: -22.70, lng: -43.30 },
    "3550308": { n: "Sao Paulo", uf: "SP", lat: -23.55, lng: -46.63 }
  }));
  const b = fnv1aBucket("brasil", 256);
  const shard = (entries) => zlib.gzipSync(Buffer.from(JSON.stringify({ brasil: entries })));
  await fs.mkdir(path.join(dir, "RJ"), { recursive: true });
  await fs.mkdir(path.join(dir, "SP"), { recursive: true });
  await fs.writeFile(path.join(dir, "RJ", `${b}.json.gz`), shard([
    { c: 3304557, t: "avenida", s: "Avenida Brasil", d: "Cordovil", b: [-43.31, -22.82, -43.29, -22.80], p: [[12235, -22.81, -43.30]] },
    { c: 3301702, t: "avenida", s: "Avenida Brasil", d: "Parque Duque", b: [-43.30, -22.80, -43.28, -22.78], p: [[103, -22.79, -43.29]] }
  ]));
  await fs.writeFile(path.join(dir, "SP", `${b}.json.gz`), shard([
    { c: 3550308, t: "avenida", s: "Avenida Brasil", d: "Jardim America", b: [-46.67, -23.58, -46.65, -23.56], p: [[100, -23.57, -46.66]] }
  ]));
  process.env.CNEFE_DIR = dir;
  clearCnefeCache();
  try {
    const cx = await lookupCnefe("Avenida Brasil, 103, Parque Duque, Duque de Caxias, RJ", [-22.78, -43.29]);
    assert.equal(cx.strong, true);
    assert.equal(cx.hits[0].locality, "Duque de Caxias");
    assert.equal(cx.hits[0].number, "103");
    const rio = await lookupCnefe("Avenida Brasil, 12235, Cordovil, Rio de Janeiro, RJ", [-22.78, -43.29]);
    assert.equal(rio.hits[0].locality, "Rio de Janeiro");
    assert.ok(rio.hits.every((h) => h.locality === "Rio de Janeiro"));
    // Sem cidade no texto: usa as cidades perto da posicao (Sao Paulo), nunca as do Rio
    const sp = await lookupCnefe("Avenida Brasil, 100, Jardim America, SP", [-23.56, -46.65]);
    assert.equal(sp.strong, true);
    assert.equal(sp.hits[0].locality, "Sao Paulo");
    assert.equal(sp.hits[0].region, "SP");
    // Sem cidade e sem posicao: nao chuta
    assert.equal((await lookupCnefe("Avenida Brasil, 100, Jardim America", null)).hits.length, 0);
  } finally {
    delete process.env.CNEFE_DIR;
    clearCnefeCache();
  }
});

test("registro vai para logs/<conta>/ (o S3 apaga em 30 dias); backup continua em users/<conta>/backup/", async () => {
  const { syncKey } = await import("./index.mjs");
  assert.match(syncKey("abc", "log", "atual", Date.UTC(2026, 10, 22, 15)), /^logs\/abc\/20261122_\d{6}-atual\.txt\.gz$/);
  assert.equal(syncKey("abc", "zones"), "users/abc/backup/zones.json.gz");
  assert.equal(syncKey("abc", "earnings"), "users/abc/backup/earnings.db.gz");
});

test("link de listagem do S3 assina list-type e prefix na raiz do balde", async () => {
  const { presign } = await import("./s3.mjs");
  process.env.FILES_BUCKET = "balde";
  const url = presign("GET", "", 60, new Date("2026-01-01T00:00:00Z"), { AWS_ACCESS_KEY_ID: "AKID", AWS_SECRET_ACCESS_KEY: "seg" }, "", { "list-type": "2", prefix: "logs/abc/" });
  assert.match(url, /^https:\/\/balde\.s3\.sa-east-1\.amazonaws\.com\/\?/);
  assert.match(url, /list-type=2/);
  assert.match(url, /prefix=logs%2Fabc%2F/);
  assert.match(url, /X-Amz-Signature=[0-9a-f]{64}$/);
  delete process.env.FILES_BUCKET;
});

test("segredos: fora da Lambda nao chama o Parameter Store e mantem as variaveis", async () => {
  const { loadSecrets, resetSecretsForTest } = await import("./secrets.mjs");
  resetSecretsForTest();
  const env = { ADMIN_TOKEN: "do-ambiente" };
  assert.equal(await loadSecrets(env), 0);
  assert.equal(env.ADMIN_TOKEN, "do-ambiente");
  resetSecretsForTest();
});

test("troca de chave: token assinado com qualquer uma das duas chaves vale; com outra chave, nao", async () => {
  const { signToken, verifyToken } = await import("./index.mjs");
  const a = crypto.generateKeyPairSync("ec", { namedCurve: "P-256" });
  const b = crypto.generateKeyPairSync("ec", { namedCurve: "P-256" });
  const c = crypto.generateKeyPairSync("ec", { namedCurve: "P-256" });
  const pem = (k) => k.export({ type: "spki", format: "pem" });
  const priv = (k) => k.export({ type: "pkcs8", format: "pem" });
  const both = [pem(a.publicKey), pem(b.publicKey)];
  const exp = Date.now() + 60_000;
  assert.ok(verifyToken(signToken({ typ: "lic", exp }, priv(a.privateKey)), both, "lic"));
  assert.ok(verifyToken(signToken({ typ: "lic", exp }, priv(b.privateKey)), both, "lic"));
  assert.equal(verifyToken(signToken({ typ: "lic", exp }, priv(c.privateKey)), both, "lic"), null);
  assert.ok(verifyToken(signToken({ typ: "ses", exp }, priv(a.privateKey)), pem(a.publicKey), "ses"), "uma chave so continua valendo");
});

test("segredos: falha na leitura nao fica guardada (o proximo pedido tenta de novo)", async () => {
  const { loadSecrets, resetSecretsForTest } = await import("./secrets.mjs");
  resetSecretsForTest();
  // finge estar na Lambda, mas sem acesso a AWS: a leitura falha e devolve 0
  const env = { AWS_LAMBDA_FUNCTION_NAME: "teste", AWS_REGION: "sa-east-1", AWS_ACCESS_KEY_ID: "x", AWS_SECRET_ACCESS_KEY: "y",
                AWS_EC2_METADATA_DISABLED: "true", SECRETS_PREFIX: "/teste/" };
  const saved = { ...process.env };
  Object.assign(process.env, { AWS_ENDPOINT_URL_SSM: "http://127.0.0.1:9", AWS_MAX_ATTEMPTS: "1" });
  try {
    const first = await loadSecrets(env);
    assert.equal(first, 0);
    // depois da falha, uma nova chamada cria outra tentativa (nao devolve a mesma promessa guardada)
    const p1 = loadSecrets(env), p2 = loadSecrets(env);
    assert.equal(p1, p2, "chamadas juntas dividem a mesma tentativa");
    assert.equal(await p1, 0);
  } finally {
    for (const k of ["AWS_ENDPOINT_URL_SSM", "AWS_MAX_ATTEMPTS"]) { if (k in saved) process.env[k] = saved[k]; else delete process.env[k]; }
    resetSecretsForTest();
  }
});

test("tarefa diaria: so roda chamada direto pelo agendador; pela internet nao", async () => {
  const { handler, dailyJob } = await import("./index.mjs");
  const r = await dailyJob();
  assert.equal(r.ok, true);
  assert.equal(r.tarefa, "diaria");
  assert.equal(typeof r.registrosAntigosApagados, "number");
  const direto = await handler({ tarefa: "diaria" });
  assert.equal(direto.tarefa, "diaria");
  // mesmo corpo vindo pela API (com requestContext) nao dispara a limpeza
  const pelaApi = await handler({ tarefa: "diaria", requestContext: { http: { method: "POST" } }, rawPath: "/v1/qualquer", body: "{}" });
  assert.notEqual(pelaApi.tarefa, "diaria");
  assert.ok(pelaApi.statusCode >= 400);
});

test("geocode mode=poi usa /v2/search-text, normaliza BRT e retorna title", async () => {
  const { buildPoiSearchQuery } = await import("./index.mjs");
  assert.equal(buildPoiSearchQuery("BRT Penha, Rio de Janeiro, RJ"), "Estação Penha BRT, Rio de Janeiro, RJ");
  assert.equal(buildPoiSearchQuery("Estação BRT Penha, Rio de Janeiro, RJ"), "Estação BRT Penha, Rio de Janeiro, RJ");
  assert.equal(buildPoiSearchQuery("NorteShopping, Cachambi, RJ"), "NorteShopping, Cachambi, RJ");

  const u = await login("poi@x.com", "cel-POI");
  const origFetch = globalThis.fetch;
  let capturedUrl = "";
  let capturedBody = null;
  globalThis.fetch = async (url, opts) => {
    capturedUrl = String(url);
    capturedBody = JSON.parse(opts.body);
    return {
      ok: true,
      json: async () => ({
        ResultItems: [{
          Title: "Estação Penha Sul",
          PlaceType: "PointOfInterest",
          Position: [-43.27791, -22.84065],
          Address: { District: "Penha", Locality: "Rio de Janeiro", Region: { Code: "RJ" } }
        }]
      })
    };
  };
  try {
    // 1) POI presente na micro-base gratuita OSM ("BRT Penha") resolve com custo R$ 0 sem chamar AWS!
    const rOsm = await call("/v1/geocode", { session: u.body.session, q: "BRT Penha, Rio de Janeiro, RJ", mode: "poi", near: [-22.842, -43.277] });
    assert.equal(rOsm.status, 200);
    assert.equal(rOsm.body.source, "osm-poi");
    assert.equal(rOsm.body.used, 0);
    assert.equal(capturedUrl, "");
    assert.ok(rOsm.body.results.length >= 1);

    // 2) POI fora da micro-base OSM cai no AWS /v2/search-text em SingleUse com buildPoiSearchQuery
    const r = await call("/v1/geocode", { session: u.body.session, q: "BRT FicticioXyz, Rio de Janeiro, RJ", mode: "poi", near: [-22.842, -43.277] });
    assert.equal(r.status, 200);
    assert.ok(capturedUrl.includes("/v2/search-text"), `Esperava /v2/search-text, veio ${capturedUrl}`);
    assert.equal(capturedBody.QueryText, "Estação FicticioXyz BRT, Rio de Janeiro, RJ");
    assert.equal(capturedBody.IntendedUse, "SingleUse");
    assert.equal(r.body.source, "aws-poi");
    assert.equal(r.body.limit, 10); // Trial/Essencial = 10/dia
    assert.equal(r.body.results.length, 1);
    assert.equal(r.body.results[0].title, "Estação Penha Sul");
    assert.equal(r.body.results[0].type, "PointOfInterest");

    // Confirma limites diferenciados Essencial (10/5) vs Profissional (30/25) e precos padrao (14.90 / 29.90)
    const { planLimits, pricing } = await import("./index.mjs");
    assert.deepEqual(planLimits({}, "plano_essencial"), { tier: "essential", geocodeDailyLimit: 10, trafficDailyLimit: 5 });
    assert.deepEqual(planLimits({}, "plano_pro"), { tier: "pro", geocodeDailyLimit: 30, trafficDailyLimit: 25 });
    const pr = pricing({});
    assert.equal(pr.essentialMonthly, 14.9);
    assert.equal(pr.proMonthly, 29.9);
  } finally {
    globalThis.fetch = origFetch;
  }
});

test("Mercado Pago (APK sideload): PIX, Checkout Pro, polling + webhook idempotentes, HMAC, shared account e estorno", async () => {
  process.env.MERCADOPAGO_ACCESS_TOKEN = "APP_USR-test-token";
  await call("/admin/api/settings", { trialDays: 7, priceDaily: 2.0, priceMonthly: 14.9, priceProMonthly: 29.9, priceQuarterlyMonthly: 24.9 }, true);
  const u = await login("mpuser@x.com", "cel-MP1");
  const u2 = await login("mpother@x.com", "cel-MP2");
  const origFetch = globalThis.fetch;
  let capturedCalls = [];
  let mockPaymentById = {};
  let mockSearchByExt = {};

  globalThis.fetch = async (url, opts = {}) => {
    const sUrl = String(url);
    const body = opts.body ? JSON.parse(opts.body) : null;
    capturedCalls.push({ url: sUrl, method: opts.method || "GET", headers: opts.headers || {}, body });
    if (sUrl.endsWith("/v1/payments") && opts.method === "POST") {
      return new Response(JSON.stringify({
        id: 900111,
        status: "pending",
        point_of_interaction: {
          transaction_data: {
            qr_code: "000201PIX-COPIA-COLA",
            qr_code_base64: "AQID",
            ticket_url: "https://www.mercadopago.com.br/payments/900111/ticket"
          }
        }
      }), { status: 201, headers: { "Content-Type": "application/json" } });
    }
    if (sUrl.endsWith("/checkout/preferences") && opts.method === "POST") {
      return new Response(JSON.stringify({
        id: "pref-900222",
        init_point: "https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=pref-900222"
      }), { status: 201, headers: { "Content-Type": "application/json" } });
    }
    if (sUrl.includes("/v1/payments/search?")) {
      const ext = new URL(sUrl).searchParams.get("external_reference");
      const arr = mockSearchByExt[ext] || [];
      return new Response(JSON.stringify({ results: arr }), { status: 200, headers: { "Content-Type": "application/json" } });
    }
    if (/\/v1\/payments\/\d+$/.test(sUrl)) {
      const pid = sUrl.split("/").pop();
      const pay = mockPaymentById[pid];
      if (!pay) return new Response(JSON.stringify({ message: "not found" }), { status: 404 });
      return new Response(JSON.stringify(pay), { status: 200, headers: { "Content-Type": "application/json" } });
    }
    return new Response("{}", { status: 404 });
  };

  try {
    // 1) Criar PIX do plano Profissional (usa preco do servidor = 29.9)
    const pix = await call("/v1/billing/mp/create", { session: u.body.session, productId: "plano_pro", method: "pix" });
    assert.equal(pix.status, 200);
    assert.match(pix.body.orderId, /^lg-[0-9a-f]{16}$/);
    assert.equal(pix.body.amount, 29.9);
    assert.equal(pix.body.pixCopiaECola, "000201PIX-COPIA-COLA");
    assert.equal(pix.body.pixQrCodeBase64, "AQID");
    assert.equal(capturedCalls[0].body.transaction_amount, 29.9);
    assert.equal(capturedCalls[0].body.external_reference, pix.body.orderId);

    // 2) Criar Checkout Pro do plano Trimestral (74.7)
    const cp = await call("/v1/billing/mp/create", { session: u.body.session, productId: "plano_trimestral", method: "checkout" });
    assert.equal(cp.status, 200);
    assert.match(cp.body.orderId, /^lg-[0-9a-f]{16}$/);
    assert.equal(cp.body.amount, 74.7);
    assert.match(cp.body.checkoutUrl, /mercadopago\.com\.br/);
    assert.equal(capturedCalls[1].body.items[0].unit_price, 74.7);
    assert.match(capturedCalls[1].body.back_urls.success, /\/pagamento\/retorno\?status=approved/);

    // 3) Webhook + polling concorrente/repetido aprova exatamente UMA vez (preserva os 7 dias de teste + 30 do plano = ~37 dias)
    mockPaymentById["900111"] = {
      id: 900111, status: "approved", currency_id: "BRL", transaction_amount: 29.9, live_mode: true,
      external_reference: pix.body.orderId
    };
    const [wh1, poll1] = await Promise.all([
      call("/v1/billing/mp/webhook", { type: "payment", data: { id: "900111" } }),
      call("/v1/billing/mp/status", { session: u.body.session, orderId: pix.body.orderId })
    ]);
    assert.equal(wh1.status, 200);
    assert.equal(poll1.status, 200);
    assert.equal(poll1.body.orderStatus, "APPROVED");
    assert.equal(poll1.body.status, "active");
    assert.equal(poll1.body.plan, "plano_pro");
    assert.ok(verifyToken(poll1.body.license, pubPem, "lic"));
    const daysAfterFirst = Math.round((poll1.body.until - Date.now()) / 86400_000);
    assert.equal(daysAfterFirst, 37);

    // Reenvio do webhook nao soma mais 30 dias
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: "900111" } });
    const licAfterDup = await call("/v1/license", { session: u.body.session });
    assert.equal(Math.round((licAfterDup.body.until - Date.now()) / 86400_000), 37);

    // Outro usuario tentando consultar pedido alheio recebe 404
    const foreign = await call("/v1/billing/mp/status", { session: u2.body.session, orderId: pix.body.orderId });
    assert.equal(foreign.status, 404);

    // 4) Segunda compra (Trimestral via search por external_reference) estende sobre paidUntil (+90 -> ~127 dias)
    mockSearchByExt[cp.body.orderId] = [{
      id: 900222, status: "approved", currency_id: "BRL", transaction_amount: 74.7, live_mode: true,
      external_reference: cp.body.orderId
    }];
    const poll2 = await call("/v1/billing/mp/status", { session: u.body.session, orderId: cp.body.orderId });
    assert.equal(poll2.status, 200);
    assert.equal(poll2.body.orderStatus, "APPROVED");
    assert.equal(poll2.body.plan, "plano_trimestral");
    assert.equal(Math.round((poll2.body.until - Date.now()) / 86400_000), 127);

    // 5) Conta compartilhada: pagamento de outro projeto (external_reference sem "lg-") e ignorado com 200
    mockPaymentById["777888"] = {
      id: 777888, status: "approved", currency_id: "BRL", transaction_amount: 19.9, live_mode: true,
      external_reference: "meetlove-42"
    };
    const otherProj = await call("/v1/billing/mp/webhook", { type: "payment", data: { id: "777888" } });
    assert.equal(otherProj.status, 200);
    assert.equal(otherProj.body.status, "ignored");

    // 6) Estorno revoga os dias daquele pedido (127 - 30 = 97) e HMAC invalido e barrado quando secret configurado
    process.env.MERCADOPAGO_WEBHOOK_SECRET = "segredo-mp-teste";
    const badSig = await handler({
      rawPath: "/v1/billing/mp/webhook",
      queryStringParameters: { "data.id": "900111", type: "payment" },
      requestContext: { http: { method: "POST" } },
      body: JSON.stringify({ type: "payment", data: { id: "900111" } }),
      headers: { "x-signature": "ts=1700000000,v1=deadbeef", "x-request-id": "req-1" }
    });
    assert.equal(badSig.statusCode, 403);

    mockPaymentById["900111"].status = "refunded";
    const manifest = "id:900111;request-id:req-1;ts:1700000000;";
    const sig = crypto.createHmac("sha256", "segredo-mp-teste").update(manifest).digest("hex");
    const goodRefund = await handler({
      rawPath: "/v1/billing/mp/webhook",
      queryStringParameters: { "data.id": "900111" },
      requestContext: { http: { method: "POST" } },
      body: JSON.stringify({ type: "payment", data: { id: "900111" } }),
      headers: { "x-signature": `ts=1700000000,v1=${sig}`, "x-request-id": "req-1" }
    });
    assert.equal(goodRefund.statusCode, 200);
    const afterRefund = await call("/v1/license", { session: u.body.session });
    assert.equal(Math.round((afterRefund.body.until - Date.now()) / 86400_000), 97);

    // 7) Pagina de retorno /pagamento/retorno
    const ret = await call("/pagamento/retorno?status=approved&order=" + cp.body.orderId, null, false, "GET");
    assert.equal(ret.status, 200);
    assert.match(ret.body, /ligeirinho:\/\/pagamento\/retorno/);
  } finally {
    delete process.env.MERCADOPAGO_ACCESS_TOKEN;
    delete process.env.MERCADOPAGO_WEBHOOK_SECRET;
    globalThis.fetch = origFetch;
  }
});
