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

test("painel entra com e-mail e senha so para administradores verificados", async () => {
  process.env.ADMIN_EMAILS = "dono@x.com";
  const reg = await call("/v1/auth/register", { email: "dono@x.com", password: "senha-do-dono", ...profile, deviceId: "cel-DONO" });
  assert.equal(reg.body.needVerify, true); // ADMIN_EMAILS exige verificacao mesmo com verificacao geral desligada
  const unverified = await call("/admin/api/login", { email: "dono@x.com", password: "senha-do-dono" });
  assert.equal(unverified.status, 401);
  const ver = await call("/v1/auth/verify", { email: "dono@x.com", code: reg.body.testCode, deviceId: "cel-DONO" });
  assert.equal(ver.status, 200);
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
  assert.equal(back.status, 403);   // apagada pelo admin: bloqueada tambem via Google
  assert.equal(back.body.code, "ACCOUNT_BLOCKED");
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
  // Fail-closed: sem ADMIN_DEVICES configurado, /v1/admin/session e recusado (403)
  delete process.env.ADMIN_DEVICES;
  assert.equal((await call("/v1/admin/session", { session: owner.body.session })).status, 403);
  // Com ADMIN_DEVICES contendo o aparelho do dono, libera sessao admin de 2h
  process.env.ADMIN_DEVICES = "cel-DONO";
  const adm = await call("/v1/admin/session", { session: owner.body.session });
  assert.equal(adm.status, 200);
  const admPayload = verifyToken(adm.body.session, pubPem, "adm");
  assert.ok(admPayload);
  assert.ok(admPayload.exp - admPayload.iat === 2 * 3600_000, "sessao admin deve ter TTL de 2h");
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

    // Confirma limites diferenciados Essencial (10/40) vs Profissional (30/60) e precos padrao (14.90 / 29.90)
    const { planLimits, pricing } = await import("./index.mjs");
    assert.deepEqual(planLimits({}, "plano_essencial"), { tier: "essential", geocodeDailyLimit: 10, trafficDailyLimit: 40, aiParseDailyLimit: 60 });
    assert.deepEqual(planLimits({}, "plano_pro"), { tier: "pro", geocodeDailyLimit: 30, trafficDailyLimit: 60, aiParseDailyLimit: 150 });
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

    // 6) Estorno revoga os dias daquele pedido (127 - 30 = 97), HMAC invalido e ts expirado sao barrados
    process.env.MERCADOPAGO_WEBHOOK_SECRET = "segredo-mp-teste";
    const freshTs = String(Math.floor(Date.now() / 1000));
    const badSig = await handler({
      rawPath: "/v1/billing/mp/webhook",
      queryStringParameters: { "data.id": "900111", type: "payment" },
      requestContext: { http: { method: "POST" } },
      body: JSON.stringify({ type: "payment", data: { id: "900111" } }),
      headers: { "x-signature": `ts=${freshTs},v1=deadbeef`, "x-request-id": "req-1" }
    });
    assert.equal(badSig.statusCode, 403);

    // Replay com timestamp antigo e recusado mesmo com HMAC valido
    const oldManifest = "id:900111;request-id:req-1;ts:1700000000;";
    const oldSig = crypto.createHmac("sha256", "segredo-mp-teste").update(oldManifest).digest("hex");
    const replay = await handler({
      rawPath: "/v1/billing/mp/webhook",
      queryStringParameters: { "data.id": "900111" },
      requestContext: { http: { method: "POST" } },
      body: JSON.stringify({ type: "payment", data: { id: "900111" } }),
      headers: { "x-signature": `ts=1700000000,v1=${oldSig}`, "x-request-id": "req-1" }
    });
    assert.equal(replay.statusCode, 403);

    mockPaymentById["900111"].status = "refunded";
    const manifest = `id:900111;request-id:req-1;ts:${freshTs};`;
    const sig = crypto.createHmac("sha256", "segredo-mp-teste").update(manifest).digest("hex");
    const goodRefund = await handler({
      rawPath: "/v1/billing/mp/webhook",
      queryStringParameters: { "data.id": "900111" },
      requestContext: { http: { method: "POST" } },
      body: JSON.stringify({ type: "payment", data: { id: "900111" } }),
      headers: { "x-signature": `ts=${freshTs},v1=${sig}`, "x-request-id": "req-1" }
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

test("seguranca producao: S3 Content-Length assinado, limite de cupom, paginacao admin e fail-closed MP na Lambda", async () => {
  // 1) S3 presigned PUT assina content-length quando size informado
  process.env.FILES_BUCKET = "balde-prod";
  process.env.AWS_ACCESS_KEY_ID = "AKID";
  process.env.AWS_SECRET_ACCESS_KEY = "segredo";
  try {
    const u = await login("sync-len@x.com", "cel-SYNC1");
    const up = await call("/v1/sync/upload", { session: u.body.session, kind: "zones", name: "zonas", size: 1234 });
    assert.equal(up.status, 200);
    assert.equal(up.body.signedContentLength, true);
    assert.match(up.body.url, /X-Amz-SignedHeaders=content-length%3Bhost/);
    const badSize = await call("/v1/sync/upload", { session: u.body.session, kind: "zones", name: "zonas", size: -5 });
    assert.equal(badSize.status, 400);

    // 2) Rate limit em /v1/coupon/redeem (apos 10 tentativas invalidas retorna 429)
    for (let i = 0; i < 10; i++) {
      const r = await call("/v1/coupon/redeem", { session: u.body.session, code: "NAOEXISTE" + i });
      assert.equal(r.status, 404);
    }
    const throttled = await call("/v1/coupon/redeem", { session: u.body.session, code: "NAOEXISTE99" });
    assert.equal(throttled.status, 429);

    // 3) Webhook MP faz fail-closed (503) em ambiente Lambda sem segredo configurado
    process.env.AWS_LAMBDA_FUNCTION_NAME = "ligeirinho-prod";
    delete process.env.MERCADOPAGO_WEBHOOK_SECRET;
    const closed = await call("/v1/billing/mp/webhook", { type: "payment", data: { id: "123" } });
    assert.equal(closed.status, 503);
    delete process.env.AWS_LAMBDA_FUNCTION_NAME;

    // 4) Paginacao em /admin/api/users
    const paged = await call("/admin/api/users", { page: 1, pageSize: 10 }, true);
    assert.equal(paged.status, 200);
    assert.ok(paged.body.total >= 1);
    assert.ok(paged.body.users.length <= 10);
  } finally {
    delete process.env.FILES_BUCKET;
    delete process.env.AWS_ACCESS_KEY_ID;
    delete process.env.AWS_SECRET_ACCESS_KEY;
    delete process.env.AWS_LAMBDA_FUNCTION_NAME;
  }
});

test("portal web (/conta, /entrar, /admin): HTML novo, login sem derrubar celular, admin handoff, MP Pix/Checkout, cotas, perfil e exclusao LGPD", async () => {
  const webCall = async (path, body, webSession = "", method = "POST") => {
    const [rawPath, qs] = path.split("?");
    const r = await handler({
      rawPath,
      queryStringParameters: qs ? Object.fromEntries(new URLSearchParams(qs)) : undefined,
      requestContext: { http: { method } },
      body: body ? JSON.stringify(body) : undefined,
      headers: webSession ? { "x-web-session": webSession } : {}
    });
    return { status: r.statusCode, headers: r.headers, body: r.headers["Content-Type"].includes("json") ? JSON.parse(r.body) : r.body };
  };

  // 1) Rotas HTML + CSP atualizado + /web/api/config
  const [root, conta, entrar, admHtml, cfg] = await Promise.all([
    webCall("/", null, "", "GET"),
    webCall("/conta", null, "", "GET"),
    webCall("/entrar", null, "", "GET"),
    webCall("/admin", null, "", "GET"),
    webCall("/web/api/config", null, "", "GET")
  ]);
  assert.equal(root.status, 200);
  assert.match(root.body, /7 dias grátis/i);
  assert.match(root.body, /Ligeirinho/);
  assert.match(root.headers["Content-Security-Policy"], /fonts\.googleapis\.com/);
  assert.equal(conta.status, 200);
  assert.match(conta.body, /Minha Conta — Ligeirinho/);
  assert.equal(entrar.status, 200);
  assert.equal(admHtml.status, 200);
  assert.match(admHtml.body, /Painel Admin — Ligeirinho/);
  assert.equal(cfg.status, 200);
  assert.equal(cfg.body.ok, true);
  assert.ok(cfg.body.pricing.trialDays >= 1);

  // 2) Cadastro na web NAO consome trial nem altera activeDevice; verificacao e login funcionam mesmo com APK_CERT_SHA256 ligado
  const savedCert = process.env.APK_CERT_SHA256;
  const savedAdminEmails = process.env.ADMIN_EMAILS;
  process.env.APK_CERT_SHA256 = "cc".repeat(32);
  process.env.ADMIN_EMAILS = "webadmin@x.com";
  try {
    const regUser = await webCall("/web/api/register", {
      firstName: "Lucas", lastName: "Web", email: "webuser@x.com", password: "senha-web-123"
    });
    assert.equal(regUser.status, 200);
    assert.equal(regUser.body.needVerify, false);
    assert.equal(regUser.body.trialUsed, false);
    assert.equal(regUser.body.account.isAdmin, false);
    assert.equal(regUser.body.adminSession, undefined);
    assert.ok(verifyToken(regUser.body.session, pubPem, "web"));

    // Agora o celular faz login com essa conta: DEVE ganhar o teste de 7 dias porque a web nao gastou trialUsed!
    const mobileLogin = await call("/v1/auth/login", {
      email: "webuser@x.com", password: "senha-web-123", deviceId: "cel-WEB1", cert: "cc".repeat(32)
    });
    assert.equal(mobileLogin.status, 200);
    assert.equal(mobileLogin.body.trialGranted, true);

    // Usuario comum faz login na web com APK_CERT_SHA256 ativo -> NAO exige cert e NAO derruba cel-WEB1!
    const webLogin = await webCall("/web/api/login", { email: "webuser@x.com", password: "senha-web-123" });
    assert.equal(webLogin.status, 200);
    assert.equal(webLogin.body.device.linked, true);
    assert.equal(webLogin.body.device.idTail, "l-WEB1");
    assert.ok(webLogin.body.quotas.trafficLimit >= 5);

    const mobileStillOk = await call("/v1/license", { session: mobileLogin.body.session, deviceId: "cel-WEB1", cert: "cc".repeat(32) });
    assert.equal(mobileStillOk.status, 200);

    // Usuario comum NAO consegue sessao admin
    const forbiddenAdm = await webCall("/web/api/admin-session", {}, webLogin.body.session);
    assert.equal(forbiddenAdm.status, 403);

    // 3) Admin cadastrado pela web exige verificacao (ADMIN_EMAILS); webSession NAO faz auto-elevacao para adminSession!
    const regAdm = await webCall("/web/api/register", {
      firstName: "Chefe", lastName: "Admin", email: "webadmin@x.com", password: "senha-admin-123"
    });
    assert.equal(regAdm.status, 200);
    assert.equal(regAdm.body.needVerify, true);
    assert.match(regAdm.body.testCode, /^\d{6}$/);

    const verAdm = await webCall("/web/api/verify", { email: "webadmin@x.com", code: regAdm.body.testCode });
    assert.equal(verAdm.status, 200);
    assert.equal(verAdm.body.account.isAdmin, true);
    assert.equal(verAdm.body.adminSession, undefined);

    // /web/api/admin-session e /web/api/me tambem NAO emitem adminSession
    const noAutoElev = await webCall("/web/api/admin-session", {}, verAdm.body.session);
    assert.equal(noAutoElev.status, 403);
    const admMe = await webCall("/web/api/me", {}, verAdm.body.session);
    assert.equal(admMe.body.adminSession, undefined);

    // Login admin deve ocorrer diretamente em /admin/api/login (TTL 2h)
    const admDirect = await call("/admin/api/login", { email: "webadmin@x.com", password: "senha-admin-123" });
    assert.equal(admDirect.status, 200);
    const admTok = verifyToken(admDirect.body.session, pubPem, "adm");
    assert.ok(admTok);
    assert.equal(admTok.exp - admTok.iat, 2 * 3600_000);

    const ovViaWebAdm = await handler({
      rawPath: "/admin/api/overview",
      requestContext: { http: { method: "POST" } },
      body: "{}",
      headers: { "x-admin-session": admDirect.body.session }
    });
    assert.equal(ovViaWebAdm.statusCode, 200);

    // 4) Perfil, troca de senha (invalida sessao antiga), cupom, Mercado Pago web e retorno ?from=web
    const prof = await webCall("/web/api/profile", {
      firstName: "Lucas", lastName: "Atualizado", birthDate: "1995-05-10", gender: "masculino"
    }, webLogin.body.session);
    assert.equal(prof.status, 200);
    assert.equal(prof.body.account.lastName, "Atualizado");

    const badPw = await webCall("/web/api/password", {
      currentPassword: "errada", newPassword: "nova-senha-web-456"
    }, webLogin.body.session);
    assert.equal(badPw.status, 401);

    const chPw = await webCall("/web/api/password", {
      currentPassword: "senha-web-123", newPassword: "nova-senha-web-456"
    }, webLogin.body.session);
    assert.equal(chPw.status, 200);
    assert.ok(chPw.body.session);

    const oldSess = await webCall("/web/api/me", {}, webLogin.body.session);
    assert.equal(oldSess.status, 401);

    const newMe = await webCall("/web/api/me", {}, chPw.body.session);
    assert.equal(newMe.status, 200);

    // Esqueci a senha / reset na web
    const forgot = await webCall("/web/api/forgot", { email: "webuser@x.com" });
    assert.equal(forgot.status, 200);
    assert.match(forgot.body.testCode, /^\d{6}$/);
    const reset = await webCall("/web/api/reset", {
      email: "webuser@x.com", code: forgot.body.testCode, password: "senha-reset-789"
    });
    assert.equal(reset.status, 200);
    const webSess = reset.body.session;

    // Cupom na web
    await call("/admin/api/coupon", { code: "WEB15", type: "days", days: 15, maxUses: 5 }, true);
    const coup = await webCall("/web/api/coupon", { code: "WEB15" }, webSess);
    assert.equal(coup.status, 200);
    assert.equal(coup.body.redeemed, true);
    assert.equal(coup.body.status, "active");

    // Mercado Pago pela web (Pix + Checkout Pro com from=web)
    process.env.MERCADOPAGO_ACCESS_TOKEN = "APP_USR-web-test";
    const origFetch = globalThis.fetch;
    let mpCaptured = [];
    globalThis.fetch = async (url, opts = {}) => {
      const sUrl = String(url);
      const b = opts.body ? JSON.parse(opts.body) : null;
      mpCaptured.push({ url: sUrl, body: b });
      if (sUrl.endsWith("/checkout/preferences")) {
        return new Response(JSON.stringify({ id: "pref-web-1", init_point: "https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=pref-web-1" }), { status: 201 });
      }
      if (sUrl.endsWith("/v1/payments")) {
        return new Response(JSON.stringify({
          id: 555666, status: "pending",
          point_of_interaction: { transaction_data: { qr_code: "000201WEBPIX", qr_code_base64: "AQID", ticket_url: "https://mp/ticket" } }
        }), { status: 201 });
      }
      if (sUrl.endsWith("/v1/payments/555666")) {
        return new Response(JSON.stringify({
          id: 555666, status: "approved", currency_id: "BRL", transaction_amount: 29.9, live_mode: true,
          external_reference: mpCaptured[0].body.external_reference
        }), { status: 200 });
      }
      return new Response("{}", { status: 404 });
    };
    try {
      const wPix = await webCall("/web/api/mp/create", { productId: "plano_pro", method: "pix" }, webSess);
      assert.equal(wPix.status, 200);
      assert.equal(wPix.body.pixCopiaECola, "000201WEBPIX");

      const wSt = await webCall("/web/api/mp/status", { orderId: wPix.body.orderId }, webSess);
      assert.equal(wSt.status, 200);
      assert.equal(wSt.body.orderStatus, "APPROVED");
      assert.equal(wSt.body.plan, "plano_pro");
      assert.equal(wSt.body.quotas.tier, "pro");

      const wCp = await webCall("/web/api/mp/create", { productId: "plano_mensal", method: "checkout" }, webSess);
      assert.equal(wCp.status, 200);
      const prefCall = mpCaptured.find((c) => c.url.endsWith("/checkout/preferences"));
      assert.match(prefCall.body.back_urls.success, /from=web/);

      const retWeb = await webCall("/pagamento/retorno?status=approved&from=web", null, "", "GET");
      assert.equal(retWeb.status, 200);
      assert.match(retWeb.body, /Voltar para Minha Conta/);
      assert.match(retWeb.body, /href="\/conta"/);
    } finally {
      delete process.env.MERCADOPAGO_ACCESS_TOKEN;
      globalThis.fetch = origFetch;
    }

    // Desvincular aparelho pela web
    const unl = await webCall("/web/api/device/unlink", {}, webSess);
    assert.equal(unl.status, 200);
    assert.equal(unl.body.device.linked, false);

    // Autoexclusao LGPD pela web exige EXCLUIR + senha correta
    const delFail = await webCall("/web/api/account/delete", { confirm: "nao", password: "senha-reset-789" }, webSess);
    assert.equal(delFail.status, 400);
    const delBadPw = await webCall("/web/api/account/delete", { confirm: "EXCLUIR", password: "errada" }, webSess);
    assert.equal(delBadPw.status, 401);
    const delOk = await webCall("/web/api/account/delete", { confirm: "EXCLUIR", password: "senha-reset-789" }, webSess);
    assert.equal(delOk.status, 200);
    assert.equal(delOk.body.deleted, true);
    const afterDel = await webCall("/web/api/me", {}, webSess);
    assert.equal(afterDel.status, 401);
  } finally {
    if (savedCert === undefined) delete process.env.APK_CERT_SHA256;
    else process.env.APK_CERT_SHA256 = savedCert;
    if (savedAdminEmails === undefined) delete process.env.ADMIN_EMAILS;
    else process.env.ADMIN_EMAILS = savedAdminEmails;
  }
});

test("SEO, sitemap, manifest, og-image, ETag 304, Brotli/Gzip e sprite de icones SVG", async () => {
  const zlib = await import("node:zlib");
  const savedPublicUrl = process.env.PUBLIC_BASE_URL;
  process.env.PUBLIC_BASE_URL = "https://ligeirinho.app.br";
  try {
    // 1) sitemap.xml e robots.txt usam PUBLIC_BASE_URL
    const [sm, rb, mf, og] = await Promise.all([
      handler({ rawPath: "/sitemap.xml", requestContext: { http: { method: "GET" } }, headers: {} }),
      handler({ rawPath: "/robots.txt", requestContext: { http: { method: "GET" } }, headers: {} }),
      handler({ rawPath: "/manifest.webmanifest", requestContext: { http: { method: "GET" } }, headers: {} }),
      handler({ rawPath: "/og-image.svg", requestContext: { http: { method: "GET" } }, headers: {} })
    ]);
    assert.equal(sm.statusCode, 200);
    assert.match(sm.headers["Content-Type"], /application\/xml/);
    assert.match(sm.body, /<loc>https:\/\/ligeirinho\.app\.br\/<\/loc>/);
    assert.match(sm.body, /<loc>https:\/\/ligeirinho\.app\.br\/privacidade<\/loc>/);

    assert.equal(rb.statusCode, 200);
    assert.match(rb.body, /Sitemap:\s*https:\/\/ligeirinho\.app\.br\/sitemap\.xml/);
    assert.match(rb.body, /Disallow:\s*\/conta/);

    assert.equal(mf.statusCode, 200);
    const mfJson = JSON.parse(mf.body);
    assert.equal(mfJson.short_name, "Ligeirinho");

    assert.equal(og.statusCode, 200);
    assert.match(og.headers["Content-Type"], /image\/svg\+xml/);
    assert.match(og.body, /width="1200"\s+height="630"/);

    // 2) Landing page: canonical, JSON-LD, sprite SVG, preload fonts sem CSS bloqueante, Cache-Control public e ETag 304
    const home = await handler({ rawPath: "/", requestContext: { http: { method: "GET" } }, headers: {} });
    assert.equal(home.statusCode, 200);
    assert.match(home.headers["Cache-Control"], /^public,/);
    assert.ok(home.headers.ETag);
    assert.match(home.body, /<link rel="canonical" href="https:\/\/ligeirinho\.app\.br\/">/);
    assert.match(home.body, /"@type":\s*"MobileApplication"/);
    assert.match(home.body, /"@type":\s*"FAQPage"/);
    assert.match(home.body, /<symbol id="i-/);
    assert.match(home.body, /<link rel="preload" as="style" id="lgFonts"/);
    assert.doesNotMatch(home.body, /<link[^>]+rel="stylesheet"[^>]+fonts\.googleapis\.com/);

    const home304 = await handler({
      rawPath: "/",
      requestContext: { http: { method: "GET" } },
      headers: { "if-none-match": home.headers.ETag }
    });
    assert.equal(home304.statusCode, 304);
    assert.equal(home304.body, "");

    // 3) Compressao Brotli & Gzip via Accept-Encoding
    const brHome = await handler({
      rawPath: "/",
      requestContext: { http: { method: "GET" } },
      headers: { "accept-encoding": "gzip, deflate, br" }
    });
    assert.equal(brHome.statusCode, 200);
    assert.equal(brHome.isBase64Encoded, true);
    assert.equal(brHome.headers["Content-Encoding"], "br");
    const brRaw = zlib.brotliDecompressSync(Buffer.from(brHome.body, "base64")).toString("utf8");
    assert.equal(brRaw, home.body);

    const gzHome = await handler({
      rawPath: "/",
      requestContext: { http: { method: "GET" } },
      headers: { "accept-encoding": "gzip" }
    });
    assert.equal(gzHome.statusCode, 200);
    assert.equal(gzHome.isBase64Encoded, true);
    assert.equal(gzHome.headers["Content-Encoding"], "gzip");
    assert.equal(zlib.gunzipSync(Buffer.from(gzHome.body, "base64")).toString("utf8"), home.body);

    // 4) Portal e Admin seguem noindex + no-store
    const [conta, adm] = await Promise.all([
      handler({ rawPath: "/conta", requestContext: { http: { method: "GET" } }, headers: {} }),
      handler({ rawPath: "/admin", requestContext: { http: { method: "GET" } }, headers: {} })
    ]);
    assert.equal(conta.headers["Cache-Control"], "no-store");
    assert.match(conta.body, /<meta name="robots" content="noindex,nofollow">/);
    assert.match(conta.body, /<symbol id="i-/);
    assert.equal(adm.headers["Cache-Control"], "no-store");
    assert.match(adm.body, /<meta name="robots" content="noindex,nofollow">/);
    assert.match(adm.body, /<symbol id="i-/);
  } finally {
    if (savedPublicUrl === undefined) delete process.env.PUBLIC_BASE_URL;
    else process.env.PUBLIC_BASE_URL = savedPublicUrl;
  }
});

test("OSM POI resolve estacao BRT com apelido entre parenteses sem gastar cota AWS", async () => {
  const { lookupOsmPoi } = await import("./pois_osm.mjs");
  const cacique = lookupOsmPoi(
    "Estação de BRT Ibiapina Olaria (Cacique de Ramos), Rua Doutor Alfredo Barcelos, Olaria, RJ",
    [-22.845, -43.27]
  );
  assert.equal(cacique.strong, true);
  assert.equal(cacique.hits[0].title, "Olaria (Cacique de Ramos)");
  assert.ok(Math.abs(cacique.hits[0].lat - (-22.84858)) < 0.001);

  // Casos ambiguos / sem multi-token de estacao continuam sem travar strong=true
  const passarela = lookupOsmPoi("Passarela 9, Bonsucesso, RJ", [-22.845, -43.27]);
  assert.equal(passarela.strong, false);
  assert.equal(passarela.hits.length, 1);
  assert.equal(passarela.hits[0].title, "Passarela 9");
  const penha1 = lookupOsmPoi("Estação de BRT Penha 1, Avenida Brás de Pina, Penha, RJ", [-22.845, -43.27]);
  assert.equal(penha1.strong, true);
  assert.equal(penha1.hits[0].title, "Penha 1");
  const tremPenha = lookupOsmPoi("Estação de Trem Penha, Rua Jose Mauricio, Penha, RJ", [-22.845, -43.27]);
  assert.equal(tremPenha.hits[0].title, "Penha");
  const ibiapina = lookupOsmPoi("BRT Ibiapina, Rua Ibiapina, Olaria, RJ", [-22.845, -43.27]);
  assert.equal(ibiapina.strong, false);
  // Erro de 1 letra de OCR em estacao ("Pernha" -> "Penha") e zero a esquerda ("Passarela 3" -> "Passarela 03")
  const pernha1 = lookupOsmPoi("Estação de BRT Pernha 1, Avenida Brás de Pina, Penha, RJ", [-22.845, -43.27]);
  assert.equal(pernha1.strong, true);
  assert.equal(pernha1.hits[0].title, "Penha 1");
  const pass3 = lookupOsmPoi("Passarela 3, Rio de Janeiro, RJ", [-22.885, -43.226]);
  assert.ok(pass3.hits.length >= 1 && /Passarela 0?3/i.test(pass3.hits[0].title));
});

test("Voice model (/v1/voice-model): liberado no teste gratis e Profissional, bloqueado no Essencial e vencido", async () => {
  process.env.FILES_BUCKET = "balde-voz";
  process.env.AWS_ACCESS_KEY_ID = "AKID";
  process.env.AWS_SECRET_ACCESS_KEY = "seg";
  try {
    const { isProPlan, planLimits } = await import("./index.mjs");
    assert.equal(isProPlan("plano_pro"), true);
    assert.equal(isProPlan("plano_mensal"), false);
    assert.equal(planLimits({}, "teste").tier, "essential"); // Trial mantem cotas enxutas na AWS

    // 1) Conta nova em teste gratis (7 dias) -> voz liberada
    const uTrial = await login("voztrial@x.com", "cel-VOZ1");
    assert.equal(uTrial.body.status, "trial");
    const rTrial = await call("/v1/voice-model", { session: uTrial.body.session });
    assert.equal(rTrial.status, 200);
    assert.equal(rTrial.body.ok, true);
    assert.ok(String(rTrial.body.url || "").includes("vosk-model-small-pt-0.3.zip"));

    // 2) Plano ativo nao-Pro (ex.: cortesia / Essencial) -> bloqueado (PRO_ONLY)
    const uEss = await login("vozess@x.com", "cel-VOZ2");
    const subEss = (await call("/admin/api/overview", {}, true)).body.users.find((x) => x.email === "vozess@x.com").sub;
    await call("/admin/api/user", { sub: subEss, addDays: 30 }, true);
    const rEss = await call("/v1/voice-model", { session: uEss.body.session });
    assert.equal(rEss.status, 403);
    assert.equal(rEss.body.code, "PRO_ONLY");

    // 3) Plano Profissional / Vitalicio -> liberado
    const uPro = await login("vozpro@x.com", "cel-VOZ3");
    const subPro = (await call("/admin/api/overview", {}, true)).body.users.find((x) => x.email === "vozpro@x.com").sub;
    await call("/admin/api/user", { sub: subPro, lifetime: true }, true);
    const rPro = await call("/v1/voice-model", { session: uPro.body.session });
    assert.equal(rPro.status, 200);
    assert.equal(rPro.body.ok, true);

    // 4) Conta vencida -> bloqueado (PRO_ONLY)
    const uExp = await login("vozexp@x.com", "cel-VOZ4");
    const subExp = (await call("/admin/api/overview", {}, true)).body.users.find((x) => x.email === "vozexp@x.com").sub;
    await call("/admin/api/user", { sub: subExp, endPlan: true }, true);
    const rExp = await call("/v1/voice-model", { session: uExp.body.session });
    assert.equal(rExp.status, 403);
    assert.equal(rExp.body.code, "PRO_ONLY");
  } finally {
    delete process.env.FILES_BUCKET;
    delete process.env.AWS_ACCESS_KEY_ID;
    delete process.env.AWS_SECRET_ACCESS_KEY;
  }
});

test("agendador aquecer: pre-carrega caches locais rapido e ignora chamadas da internet", async () => {
  const res = await handler({ tarefa: "aquecer" });
  assert.equal(res.ok, true);
  assert.equal(res.tarefa, "aquecer");
  assert.equal(typeof res.ts, "number");

  // Pedido da internet (com requestContext) nunca cai no atalho de aquecimento
  const webRes = await handler({
    requestContext: { http: { method: "GET" } },
    rawPath: "/aquecer",
    tarefa: "aquecer"
  });
  assert.equal(webRes.statusCode, 404);
});

test("ai_parse: preserva bairro oficial antes de -Rio de Janeiro e numero 78 (corrida 11:00 Romero Zander)", async () => {
  const { validateAiOffer } = await import("./ai_parse.mjs");
  const lines = [
    "3 min (675 m)",
    "Rua Cardoso de Morais, 61, Bonsucesso",
    "5 min (1,9 km)",
    "Pizzaria Kanoa, Rua Romero Zander, rua",
    "bairro Barreto 78 Bonsucesso-Rio de Janeir..."
  ];
  // Mesmo se a IA devolver o bairro errado ("Barreto") e apagar o numero 78, o validador corrige para 78 + Bonsucesso
  const out = validateAiOffer({
    pickup: { poi: "", street: "Rua Cardoso de Morais", number: "61", bairro: "Bonsucesso", city: "" },
    dropoff: { poi: "Pizzaria Kanoa", street: "Rua Romero Zander", number: "", bairro: "Barreto", city: "Rio de Janeiro" }
  }, lines);
  assert.equal(out.dropoff.street, "Rua Romero Zander");
  assert.equal(out.dropoff.number, "78");
  assert.equal(out.dropoff.bairro, "Bonsucesso");
  assert.equal(out.dropoff.assembled, "Pizzaria Kanoa, Rua Romero Zander, 78, Bonsucesso, Rio de Janeiro");

  // Nao confunde numero de complemento ("Loja 201") com numero de porta ("145")
  const lojaLines = [
    "Ultra Academia Bonsucesso, Rua Cardoso de Morais, 145 - Loja 201 - Bonsucesso-Rio de Janeiro"
  ];
  const outLoja = validateAiOffer({
    pickup: { poi: "Ultra Academia Bonsucesso", street: "Rua Cardoso de Morais", number: "145", bairro: "Bonsucesso", city: "Rio de Janeiro" },
    dropoff: { poi: "", street: "", number: "", bairro: "", city: "" }
  }, lojaLines);
  assert.equal(outLoja.pickup.number, "145");
  assert.equal(outLoja.pickup.bairro, "Bonsucesso");
});

// ============================================================================
// PHASE 0 + PHASE 1 TESTS (Hardening, Unified Referrals, Coupons, Community)
// ============================================================================

function makeFakeGoogleSaB64() {
  const { privateKey } = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
  const sa = {
    client_email: "play-bot@ligeirinho-test.iam.gserviceaccount.com",
    private_key: privateKey.export({ type: "pkcs8", format: "pem" })
  };
  return Buffer.from(JSON.stringify(sa)).toString("base64");
}

test("Phase 0: applyCoupon preserva plano pago, applyPurchase preserva referralBonusMs, /privacidade sem /conta e rate limit x-admin-token", async () => {
  const { applyCoupon, applyPurchase, canonicalEmail, isDisposableEmail } = await import("./index.mjs");
  const { store } = await import("./store.mjs");
  const now = Date.now();

  // 1) applyCoupon nunca sobrescreve plano pago ativo com "cupom" (e faz upgrade para plano_pro se coupon.plan === "plano_pro")
  const proUser = { sub: "u-pro1", plan: "plano_pro", paidUntil: now + 10 * 86400_000 };
  const afterDays = applyCoupon(proUser, { type: "days", days: 7 }, now);
  assert.equal(afterDays.plan, "plano_pro");
  assert.equal(Math.round((afterDays.paidUntil - now) / 86400_000), 17);

  const essUser = { sub: "u-ess1", plan: "plano_mensal", paidUntil: now + 10 * 86400_000 };
  assert.equal(applyCoupon(essUser, { type: "days", days: 5 }, now).plan, "plano_mensal");
  assert.equal(applyCoupon(essUser, { type: "days", days: 5, plan: "plano_pro" }, now).plan, "plano_pro");

  // 2) applyPurchase preserva referralBonusMs + trialBonusMs em renovacoes
  const withBonus = {
    sub: "u-bonus1",
    trialEndsAt: now + 3 * 86400_000,
    referralBonusMs: 15 * 86400_000
  };
  const bought = applyPurchase(withBonus, now + 30 * 86400_000, "plano_pro", now);
  assert.equal(Math.round((bought.paidUntil - now) / 86400_000), 48); // 30 + 3 trial + 15 referral
  const renewed = applyPurchase(bought, now + 60 * 86400_000, "plano_pro", now + 30 * 86400_000);
  assert.equal(Math.round((renewed.paidUntil - now) / 86400_000), 78); // 60 + 3 + 15

  // 3) /privacidade NAO tem link para /conta (mesmo sem SUPPORT_EMAIL), mantem /excluir-conta e /
  const savedMail = process.env.SUPPORT_EMAIL;
  delete process.env.SUPPORT_EMAIL;
  const privNoMail = await call("/privacidade", null, false, "GET");
  assert.equal(privNoMail.status, 200);
  assert.doesNotMatch(privNoMail.body, /href="\/conta"/i);
  assert.match(privNoMail.body, /href="\/excluir-conta"/);
  assert.match(privNoMail.body, /href="\/"/);
  process.env.SUPPORT_EMAIL = "suporte@ligeirinho.app.br";
  const privMail = await call("/privacidade", null, false, "GET");
  assert.doesNotMatch(privMail.body, /href="\/conta"/i);
  assert.match(privMail.body, /mailto:suporte@ligeirinho\.app\.br/);
  if (savedMail === undefined) delete process.env.SUPPORT_EMAIL;
  else process.env.SUPPORT_EMAIL = savedMail;

  // 4) canonicalEmail e bloqueio de dominios descartaveis
  assert.equal(canonicalEmail("J.o.a.o+teste@GoogleMail.com"), "joao@gmail.com");
  assert.equal(canonicalEmail("Maria.Silva+abc@outlook.com"), "maria.silva@outlook.com");
  assert.equal(isDisposableEmail("bot@mailinator.com"), true);
  assert.equal(isDisposableEmail("bot@sub.yopmail.com"), true);
  assert.equal(isDisposableEmail("motorista@gmail.com"), false);

  const dispReg = await call("/v1/auth/register", {
    email: "fake@mailinator.com", password: "senha-forte-1", ...profile, deviceId: "cel-DISP1"
  });
  assert.equal(dispReg.status, 400);
  assert.equal(dispReg.body.code, "DISPOSABLE_EMAIL");

  // Gmail dot/plus alias nao cria conta duplicada
  const g1 = await call("/v1/auth/register", {
    email: "carlos.motorista@gmail.com", password: "senha-forte-1", ...profile, deviceId: "cel-GM1"
  });
  assert.equal(g1.status, 200);
  const g2 = await call("/v1/auth/register", {
    email: "carlosmotorista+bonus@gmail.com", password: "senha-forte-2", ...profile, deviceId: "cel-GM2"
  });
  assert.equal(g2.status, 409);
  assert.equal(g2.body.code, "EMAIL_EXISTS");

  // 5) IP rate-limiting em x-admin-token
  for (let i = 0; i < 10; i++) {
    const r = await handler({
      rawPath: "/admin/api/overview",
      requestContext: { http: { method: "POST", sourceIp: "203.0.113.77" } },
      body: "{}",
      headers: { "x-admin-token": "errado-token-qualquer-" + i }
    });
    assert.equal(r.statusCode, 401);
  }
  const lockedAdmin = await handler({
    rawPath: "/admin/api/overview",
    requestContext: { http: { method: "POST", sourceIp: "203.0.113.77" } },
    body: "{}",
    headers: { "x-admin-token": process.env.ADMIN_TOKEN }
  });
  assert.equal(lockedAdmin.statusCode, 429);

  // 6) Log financeiro permanente (AUDIT_FIN#<YYYY-MM>) gravado SEM campo ttl
  await store.logFinancialAudit("test_event", { amountCents: 897 }, now);
  const month = new Date(now).toISOString().slice(0, 7);
  const b = await store._backend();
  const finItems = await b.query(`AUDIT_FIN#${month}`, 20);
  assert.ok(finItems.length >= 1);
  assert.equal(finItems[0].ttl, undefined, "AUDIT_FIN nunca pode ter ttl");
});

test("Phase 0: deleteAccount preserva referredBy, firstPaidAt, referralCode e trialExtUsed; DEVICE#|USER# registrado", async () => {
  const { store } = await import("./store.mjs");
  const inviter = await login("inv-pres@x.com", "cel-INV-P");
  const invMe = await call("/v1/referral/me", { session: inviter.body.session });
  assert.equal(invMe.status, 200);
  const invCode = invMe.body.code;
  assert.match(invCode, /^[A-Z0-9]{6,8}$/);

  const friend = await call("/v1/auth/register", {
    email: "friend-pres@x.com", password: "senha-forte-1", ...profile,
    deviceId: "cel-FR-P", refCode: invCode, refSource: "manual"
  });
  assert.equal(friend.status, 200);
  assert.equal(friend.body.trialDays, 10); // 7 + 3 dias bonus!

  const friendMe = await call("/v1/referral/me", { session: friend.body.session });
  const friendOwnCode = friendMe.body.code;
  const friendSub = (await call("/admin/api/overview", {}, true)).body.users.find((u) => u.email === "friend-pres@x.com").sub;

  // Verifica indice DEVICE#<did>|USER#<sub> gravado no login Android
  const usersOnDev = await store.getUsersForDevice("cel-FR-P");
  assert.ok(usersOnDev.includes(friendSub));

  // Marca firstPaidAt e trialExtUsed para testar preservacao na exclusao/recriacao
  const rawFriend = await store.getUser(friendSub);
  await store.putUser({ ...rawFriend, firstPaidAt: Date.now() - 5000, trialExtUsed: true });

  // Autoexclusao + recadastro
  const del = await call("/v1/account/delete", { session: friend.body.session, deviceId: "cel-FR-P" });
  assert.equal(del.status, 200);
  const revived = await call("/v1/auth/register", {
    email: "friend-pres@x.com", password: "nova-senha-2", ...profile,
    deviceId: "cel-FR-P2", refCode: "OUTRO99"
  });
  assert.equal(revived.status, 200);
  assert.equal(revived.body.trialGranted, false);

  const after = await store.getUser(friendSub);
  assert.equal(after.referredByCode, invCode, "referredByCode deve sobreviver a autoexclusao");
  assert.ok(after.referredBy, "referredBy deve sobreviver");
  assert.ok(after.firstPaidAt > 0, "firstPaidAt deve sobreviver (impede burlar firstPurchaseOnly)");
  assert.equal(after.referralCode, friendOwnCode, "referralCode proprio deve sobreviver");
  assert.equal(after.trialExtUsed, true, "trialExtUsed deve sobreviver");
});

test("Phase 0 + 1 Play Billing: testPurchase rejeitado em prod, fallback obfuscatedExternalAccountId na RTDN, free trial nao comissiona, revogacao apos cupom e defer", async () => {
  const { store } = await import("./store.mjs");
  const { dailyJob } = await import("./index.mjs");
  const origFetch = globalThis.fetch;
  const savedSa = process.env.GOOGLE_SA_JSON_B64;
  const savedPkg = process.env.PLAY_PACKAGE_NAME;
  const savedLambda = process.env.AWS_LAMBDA_FUNCTION_NAME;
  const savedAllowTest = process.env.ALLOW_TEST_PURCHASE;
  const savedRtdnSecret = process.env.RTDN_SECRET;

  process.env.GOOGLE_SA_JSON_B64 = makeFakeGoogleSaB64();
  process.env.PLAY_PACKAGE_NAME = "com.ligeirinho.filtrocorridas";
  process.env.RTDN_SECRET = "rtdn-sec-test";

  const mockSubs = {};
  const deferCalls = [];

  globalThis.fetch = async (url, opts = {}) => {
    const sUrl = String(url);
    if (sUrl === "https://oauth2.googleapis.com/token") {
      return new Response(JSON.stringify({ access_token: "ya29.fake-access-token" }), { status: 200 });
    }
    const deferMatch = sUrl.match(/\/purchases\/subscriptionsv2\/tokens\/([^/:]+):defer$/);
    if (deferMatch && opts.method === "POST") {
      const tok = decodeURIComponent(deferMatch[1]);
      const reqBody = JSON.parse(opts.body);
      deferCalls.push({ token: tok, body: reqBody });
      const curExp = Date.parse(mockSubs[tok]?.lineItems?.[0]?.expiryTime || "") || Date.now() + 30 * 86400_000;
      const secs = parseInt(String(reqBody.deferralContext?.deferDuration || "0"), 10) || 0;
      const nextExp = new Date(curExp + secs * 1000).toISOString();
      return new Response(JSON.stringify({ itemExpiryTimeDetails: [{ expiryTime: nextExp }] }), { status: 200 });
    }
    const getMatch = sUrl.match(/\/purchases\/subscriptionsv2\/tokens\/([^/:]+)$/);
    if (getMatch) {
      const tok = decodeURIComponent(getMatch[1]);
      const data = mockSubs[tok];
      if (!data) return new Response("{}", { status: 404 });
      return new Response(JSON.stringify(data), { status: 200, headers: { ETag: data.etag || "etag-v1" } });
    }
    return new Response("{}", { status: 404 });
  };

  try {
    const aff = await login("play-aff@x.com", "cel-PAFF1");
    const affSub = (await call("/admin/api/overview", {}, true)).body.users.find((u) => u.email === "play-aff@x.com").sub;
    const affCode = (await call("/v1/referral/me", { session: aff.body.session })).body.code;

    // 1) testPurchase rejeitado em producao (AWS_LAMBDA_FUNCTION_NAME ligado)
    const buyer1 = await call("/v1/auth/register", {
      email: "play-b1@x.com", password: "senha-forte-1", ...profile,
      deviceId: "cel-PB1", dist: "play", refCode: affCode
    });
    const buyer1Sub = (await call("/admin/api/overview", {}, true)).body.users.find((u) => u.email === "play-b1@x.com").sub;
    const exp30 = new Date(Date.now() + 30 * 86400_000).toISOString();
    mockSubs["tok-test-purchase"] = {
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
      testPurchase: {},
      latestOrderId: "GPA.TEST-001",
      lineItems: [{ productId: "plano_pro", expiryTime: exp30, autoRenewingPlan: {} }]
    };
    process.env.AWS_LAMBDA_FUNCTION_NAME = "ligeirinho-prod";
    const rejTest = await call("/v1/billing/verify", { session: buyer1.body.session, purchaseToken: "tok-test-purchase" });
    assert.equal(rejTest.status, 402);
    assert.equal(rejTest.body.code, "TEST_PURCHASE_REJECTED");
    delete process.env.AWS_LAMBDA_FUNCTION_NAME;

    // 2) Play free trial (paymentState=2 / offerId com trial) NAO gera comissao de indicacao
    mockSubs["tok-free-trial"] = {
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
      paymentState: 2,
      latestOrderId: "GPA.TRIAL-001",
      externalAccountIdentifiers: { obfuscatedExternalAccountId: buyer1Sub },
      lineItems: [{ productId: "plano_pro", expiryTime: exp30, offerDetails: { offerId: "free-trial-7d" } }]
    };
    const trialVerify = await call("/v1/billing/verify", { session: buyer1.body.session, purchaseToken: "tok-free-trial" });
    assert.equal(trialVerify.status, 200);
    assert.equal((await store.getWallet(affSub)).pendingCents, 0, "Play free trial nunca deve gerar comissao");

    // 3) RTDN sem owner previo cai no fallback obfuscatedExternalAccountId, extrai latestOrderId/offerId e credita 30% (897c)
    const buyer2 = await call("/v1/auth/register", {
      email: "play-b2@x.com", password: "senha-forte-1", ...profile,
      deviceId: "cel-PB2", dist: "play", refCode: affCode
    });
    const buyer2Sub = (await call("/admin/api/overview", {}, true)).body.users.find((u) => u.email === "play-b2@x.com").sub;
    mockSubs["tok-rtdn-real"] = {
      etag: "etag-play-123",
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
      latestOrderId: "GPA.REAL-200",
      externalAccountIdentifiers: { obfuscatedExternalAccountId: buyer2Sub },
      lineItems: [{
        productId: "plano_pro",
        expiryTime: exp30,
        offerDetails: { offerId: "launch-base" },
        autoRenewingPlan: { recurringPrice: { currencyCode: "BRL", units: "29", nanos: 900000000 } }
      }]
    };
    const rtdnActive = await handler({
      rawPath: "/v1/billing/rtdn",
      requestContext: { http: { method: "POST" } },
      headers: { "x-rtdn-secret": "rtdn-sec-test" },
      body: JSON.stringify({
        message: { data: Buffer.from(JSON.stringify({ subscriptionNotification: { notificationType: 4, purchaseToken: "tok-rtdn-real" } })).toString("base64") }
      })
    });
    assert.equal(rtdnActive.statusCode, 200);
    assert.equal(JSON.parse(rtdnActive.body).state, "SUBSCRIPTION_STATE_ACTIVE");
    assert.equal(await store.getPurchaseOwner("tok-rtdn-real"), buyer2Sub);
    const b2User = await store.getUser(buyer2Sub);
    assert.equal(b2User.lastPlayOrderId, "GPA.REAL-200");
    assert.equal(b2User.lastPlayOfferId, "launch-base");
    assert.equal((await store.getWallet(affSub)).pendingCents, 897); // 30% de R$ 29,90

    // 4) Buyer2 resgata cupom de dias -> plano continua "plano_pro" E revogacao RTDN AINDA revoga acesso!
    await call("/admin/api/coupon", { code: "BONUS5", type: "days", days: 5 }, true);
    const red = await call("/v1/coupon/redeem", { session: buyer2.body.session, code: "BONUS5" });
    assert.equal(red.status, 200);
    assert.equal(red.body.plan, "plano_pro", "Cupom nao pode rebaixar plano_pro para cupom");

    // Matura a comissao (15 dias depois) -> saldo vira available (897c)
    const job15 = await dailyJob(Date.now() + 16 * 86400_000);
    assert.ok(job15.comissoesLiberadas >= 1);
    assert.equal((await store.getWallet(affSub)).availableCents, 897);
    assert.equal((await store.getWallet(affSub)).pendingCents, 0);

    // 5) Afiliado com assinatura ativa na Play troca saldo por +15 dias Pro -> chama subscriptionsv2.defer com etag!
    mockSubs["tok-aff-sub"] = {
      etag: "etag-aff-999",
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
      latestOrderId: "GPA.AFF-001",
      lineItems: [{ productId: "plano_pro", expiryTime: exp30, autoRenewingPlan: {} }]
    };
    await call("/v1/billing/verify", { session: aff.body.session, purchaseToken: "tok-aff-sub" });
    const claimDays = await call("/v1/referral/claim-days", { session: aff.body.session, optionId: "pro_15" });
    assert.equal(claimDays.status, 200);
    assert.equal(claimDays.body.deferredViaPlay, true);
    assert.equal(deferCalls.length, 1);
    assert.equal(deferCalls[0].body.deferralContext.etag, "etag-aff-999");
    assert.equal(deferCalls[0].body.deferralContext.deferDuration, String(15 * 86400) + "s");
    assert.equal(claimDays.body.wallet.availableCents, 0);
    assert.equal(claimDays.body.wallet.daysClaimed, 15);
    assert.ok(claimDays.body.license, "claim-days deve retornar licenca atualizada");

    // 6) Revogacao tardia (SUBSCRIPTION_STATE_REVOKED) apos maturacao: revoga acesso do comprador (mesmo tendo cupom!) E trava carteira do afiliado (saldo negativo)!
    mockSubs["tok-rtdn-real"].subscriptionState = "SUBSCRIPTION_STATE_REVOKED";
    const rtdnRev = await handler({
      rawPath: "/v1/billing/rtdn",
      requestContext: { http: { method: "POST" } },
      headers: { "x-rtdn-secret": "rtdn-sec-test" },
      body: JSON.stringify({
        message: { data: Buffer.from(JSON.stringify({ subscriptionNotification: { notificationType: 12, purchaseToken: "tok-rtdn-real" } })).toString("base64") }
      })
    });
    assert.equal(rtdnRev.statusCode, 200);
    const b2AfterRev = await call("/v1/license", { session: buyer2.body.session });
    assert.equal(b2AfterRev.body.status, "expired", "Revogacao Play deve encerrar acesso mesmo apos cupom de dias");
    const affWalletAfterClawback = await store.getWallet(affSub);
    assert.equal(affWalletAfterClawback.availableCents, -897);
    assert.equal(affWalletAfterClawback.locked, true);
    const blockedClaim = await call("/v1/referral/claim-days", { session: aff.body.session, optionId: "pro_7" });
    assert.equal(blockedClaim.status, 403);
    assert.equal(blockedClaim.body.code, "WALLET_LOCKED");
  } finally {
    globalThis.fetch = origFetch;
    if (savedSa === undefined) delete process.env.GOOGLE_SA_JSON_B64; else process.env.GOOGLE_SA_JSON_B64 = savedSa;
    if (savedPkg === undefined) delete process.env.PLAY_PACKAGE_NAME; else process.env.PLAY_PACKAGE_NAME = savedPkg;
    if (savedLambda === undefined) delete process.env.AWS_LAMBDA_FUNCTION_NAME; else process.env.AWS_LAMBDA_FUNCTION_NAME = savedLambda;
    if (savedAllowTest === undefined) delete process.env.ALLOW_TEST_PURCHASE; else process.env.ALLOW_TEST_PURCHASE = savedAllowTest;
    if (savedRtdnSecret === undefined) delete process.env.RTDN_SECRET; else process.env.RTDN_SECRET = savedRtdnSecret;
  }
});

test("Phase 1 Indicacao completa: anti-autoindicacao, claim-code, MP Pix 15d vs Card 30d, plano_diario excluido, in_mediation clawback, Pix payout + Admin antifraude", async () => {
  const { store } = await import("./store.mjs");
  const { dailyJob } = await import("./index.mjs");
  const origFetch = globalThis.fetch;
  process.env.MERCADOPAGO_ACCESS_TOKEN = "APP_USR-ref-test";
  await call("/admin/api/settings", { trialDays: 7, priceDaily: 2.0, priceMonthly: 14.9, priceProMonthly: 29.9, priceQuarterlyMonthly: 24.9 }, true);

  let paySeq = 700000;
  const mockPayById = {};
  globalThis.fetch = async (url, opts = {}) => {
    const sUrl = String(url);
    const body = opts.body ? JSON.parse(opts.body) : null;
    if (sUrl.endsWith("/v1/payments") && opts.method === "POST") {
      const id = ++paySeq;
      mockPayById[String(id)] = {
        id, status: "pending", currency_id: "BRL", transaction_amount: body.transaction_amount,
        live_mode: true, payment_method_id: "pix", external_reference: body.external_reference
      };
      return new Response(JSON.stringify({
        id, status: "pending",
        point_of_interaction: { transaction_data: { qr_code: "000201PIX" + id, qr_code_base64: "AQID", ticket_url: "https://mp/t" } }
      }), { status: 201 });
    }
    if (sUrl.endsWith("/checkout/preferences") && opts.method === "POST") {
      return new Response(JSON.stringify({ id: "pref-" + (++paySeq), init_point: "https://mp/checkout" }), { status: 201 });
    }
    if (/\/v1\/payments\/\d+$/.test(sUrl)) {
      const id = sUrl.split("/").pop();
      return mockPayById[id]
        ? new Response(JSON.stringify(mockPayById[id]), { status: 200 })
        : new Response("{}", { status: 404 });
    }
    return new Response("{}", { status: 404 });
  };

  const webCall = async (path, body, webSession = "", method = "POST") => {
    const r = await handler({
      rawPath: path,
      requestContext: { http: { method } },
      body: body ? JSON.stringify(body) : undefined,
      headers: webSession ? { "x-web-session": webSession } : {}
    });
    return { status: r.statusCode, body: JSON.parse(r.body) };
  };

  try {
    // Indicador cria conta e pega seu codigo
    const aff = await call("/v1/auth/register", {
      email: "aff-main@x.com", password: "senha-forte-1", ...profile, firstName: "Ruan", deviceId: "cel-AFF-M"
    });
    const affMe = await call("/v1/referral/me", { session: aff.body.session });
    assert.equal(affMe.status, 200);
    assert.equal(affMe.body.commissionPct, 30);
    assert.equal(affMe.body.friendBonusDays, 3);
    assert.equal(affMe.body.minPayoutCents, 2500);
    assert.equal(affMe.body.holdDaysPlayPix, 15);
    assert.equal(affMe.body.holdDaysCard, 30);
    assert.equal(affMe.body.daysOptions.length, 3);
    const code = affMe.body.code;
    assert.match(affMe.body.playShareUrl, new RegExp(code));
    const affSub = (await call("/admin/api/overview", {}, true)).body.users.find((u) => u.email === "aff-main@x.com").sub;

    // Anti-autoindicacao 1: proprio codigo
    const selfClaim = await call("/v1/referral/claim-code", { session: aff.body.session, refCode: code });
    assert.equal(selfClaim.status, 400);
    assert.equal(selfClaim.body.code, "SELF_REFERRAL");

    // Anti-autoindicacao 2: mesma maquina/aparelho (cel-AFF-M)
    const samePhone = await call("/v1/auth/register", {
      email: "clone-phone@x.com", password: "senha-forte-1", ...profile, deviceId: "cel-AFF-M"
    });
    const samePhoneClaim = await call("/v1/referral/claim-code", { session: samePhone.body.session, refCode: code });
    assert.equal(samePhoneClaim.status, 400);
    assert.equal(samePhoneClaim.body.code, "SELF_REFERRAL");

    // Indicado A (cadastro sem codigo -> claim-code dentro de 72h ganha +3 dias -> vira 10d!)
    const buyerA = await call("/v1/auth/register", {
      email: "buyerA@x.com", password: "senha-forte-1", ...profile, firstName: "Pedro", deviceId: "cel-BA"
    });
    assert.equal(buyerA.body.trialDays, 7);
    const claimA = await call("/v1/referral/claim-code", { session: buyerA.body.session, refCode: code });
    assert.equal(claimA.status, 200);
    assert.equal(claimA.body.bonusDaysGranted, 3);
    assert.equal(Math.round((claimA.body.until - Date.now()) / 86400_000), 10);

    // Zero recompensa no cadastro/clique!
    assert.equal((await store.getWallet(affSub)).pendingCents, 0);
    assert.equal((await store.getWallet(affSub)).availableCents, 0);

    // plano_diario SEMPRE excluido de comissao!
    const diarioOrder = await call("/v1/billing/mp/create", { session: buyerA.body.session, productId: "plano_diario", method: "pix" });
    const diarioPid = Object.keys(mockPayById).find((k) => mockPayById[k].external_reference === diarioOrder.body.orderId);
    mockPayById[diarioPid].status = "approved";
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: diarioPid } });
    assert.equal((await store.getWallet(affSub)).pendingCents, 0, "plano_diario nunca pode gerar comissao");

    // 1a assinatura paga (plano_trimestral R$74,70 via Pix -> 30% = 2241c, hold 15d)
    const trimOrder = await call("/v1/billing/mp/create", { session: buyerA.body.session, productId: "plano_trimestral", method: "pix" });
    const trimPid = Object.keys(mockPayById).find((k) => mockPayById[k].external_reference === trimOrder.body.orderId);
    mockPayById[trimPid].status = "approved";
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: trimPid } });
    // Reenvio do webhook NAO duplica comissao
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: trimPid } });
    assert.equal((await store.getWallet(affSub)).pendingCents, 2241);

    // 2a compra do mesmo comprador NAO gera segunda comissao (REF_BUYER# trava)
    const secondOrder = await call("/v1/billing/mp/create", { session: buyerA.body.session, productId: "plano_pro", method: "pix" });
    const secondPid = Object.keys(mockPayById).find((k) => mockPayById[k].external_reference === secondOrder.body.orderId);
    mockPayById[secondPid].status = "approved";
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: secondPid } });
    assert.equal((await store.getWallet(affSub)).pendingCents, 2241);

    // Indicado B (web-only sem login no app -> gera alerta ZERO_LOGIN_BUYER no Admin; paga Pro no CARTAO -> hold 30d!)
    const buyerBWeb = await webCall("/web/api/register", {
      firstName: "Lucas", lastName: "Card", email: "buyerB@x.com", password: "senha-forte-1", refCode: code, refSource: "web_url"
    });
    assert.equal(buyerBWeb.status, 200);
    const cardOrder = await webCall("/web/api/mp/create", { productId: "plano_pro", method: "checkout" }, buyerBWeb.body.session);
    const cardPid = String(++paySeq);
    mockPayById[cardPid] = {
      id: Number(cardPid), status: "approved", currency_id: "BRL", transaction_amount: 29.9,
      live_mode: true, payment_method_id: "visa", payment_type_id: "credit_card", external_reference: cardOrder.body.orderId
    };
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: cardPid } });
    assert.equal((await store.getWallet(affSub)).pendingCents, 2241 + 897);

    // Indicado C paga Pro via Pix e entra em in_mediation -> revoga plano E cancela comissao pendente!
    const buyerC = await call("/v1/auth/register", {
      email: "buyerC@x.com", password: "senha-forte-1", ...profile, deviceId: "cel-BC", refCode: code
    });
    const cOrder = await call("/v1/billing/mp/create", { session: buyerC.body.session, productId: "plano_pro", method: "pix" });
    const cPid = Object.keys(mockPayById).find((k) => mockPayById[k].external_reference === cOrder.body.orderId);
    mockPayById[cPid].status = "approved";
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: cPid } });
    assert.equal((await store.getWallet(affSub)).pendingCents, 2241 + 897 + 897);
    // BuyerC resgata cupom de dias e depois abre in_mediation no MP -> deve revogar plano E clawback!
    await call("/admin/api/coupon", { code: "MED3", type: "days", days: 3 }, true);
    await call("/v1/coupon/redeem", { session: buyerC.body.session, code: "MED3" });
    mockPayById[cPid].status = "in_mediation";
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: cPid } });
    assert.equal((await store.getWallet(affSub)).pendingCents, 2241 + 897, "in_mediation deve cancelar comissao pendente");

    // 16 dias depois: Pix (2241c) matura; Cartao (897c, hold 30d) AINDA fica em pending!
    await dailyJob(Date.now() + 16 * 86400_000);
    let w = await store.getWallet(affSub);
    assert.equal(w.availableCents, 2241);
    assert.equal(w.pendingCents, 897);

    // 31 dias depois: Cartao (897c) matura! Total disponivel = 3138c (R$ 31,38)
    await dailyJob(Date.now() + 31 * 86400_000);
    w = await store.getWallet(affSub);
    assert.equal(w.availableCents, 3138);
    assert.equal(w.pendingCents, 0);

    // Verifica que saldo NUNCA esta gravado em USER#<sub>|PROFILE
    const rawAffUser = await store.getUser(affSub);
    assert.equal(rawAffUser.availableCents, undefined);
    assert.equal(rawAffUser.wallet, undefined);

    // Play flavor bloqueado de pedir saque Pix (403 PLAY_NO_PIX)!
    const playNoPix = await call("/v1/referral/payout", {
      session: aff.body.session, dist: "play", amountCents: 2500,
      pixType: "cpf", pixKey: "12345678901", holderName: "Ruan Motorista", cpf: "12345678901"
    });
    assert.equal(playNoPix.status, 403);
    assert.equal(playNoPix.body.code, "PLAY_NO_PIX");

    // Sideload: abaixo do minimo (< 2500) e CPF invalido sao recusados
    const lowPayout = await call("/v1/referral/payout", {
      session: aff.body.session, dist: "sideload", amountCents: 1500,
      pixType: "cpf", pixKey: "12345678901", holderName: "Ruan Motorista", cpf: "12345678901"
    });
    assert.equal(lowPayout.status, 400);
    const badCpf = await call("/v1/referral/payout", {
      session: aff.body.session, dist: "sideload", amountCents: 2500,
      pixType: "cpf", pixKey: "12345678901", holderName: "Ruan Motorista", cpf: "00000000000"
    });
    assert.equal(badCpf.status, 400);

    // Saque valido + idempotencyKey + bloqueio de 2o saque aberto (openPayoutId)
    const pay1 = await call("/v1/referral/payout", {
      session: aff.body.session, dist: "sideload", amountCents: 2500,
      pixType: "cpf", pixKey: "12345678901", holderName: "Ruan Motorista", cpf: "12345678901", idempotencyKey: "idem-001"
    });
    assert.equal(pay1.status, 200);
    assert.equal(pay1.body.wallet.availableCents, 638);
    assert.equal(pay1.body.wallet.openPayoutId, pay1.body.payout.id);

    // Mesmo idempotencyKey retorna o mesmo saque sem debitar de novo
    const pay1Dup = await call("/v1/referral/payout", {
      session: aff.body.session, dist: "sideload", amountCents: 2500,
      pixType: "cpf", pixKey: "12345678901", holderName: "Ruan Motorista", cpf: "12345678901", idempotencyKey: "idem-001"
    });
    assert.equal(pay1Dup.status, 200);
    assert.equal(pay1Dup.body.idempotent, true);
    assert.equal(pay1Dup.body.payout.id, pay1.body.payout.id);

    // Novo saque com chave diferente enquanto existe openPayoutId -> 409 OPEN_PAYOUT_EXISTS
    const pay2 = await call("/v1/referral/payout", {
      session: aff.body.session, dist: "sideload", amountCents: 2500,
      pixType: "cpf", pixKey: "12345678901", holderName: "Ruan Motorista", cpf: "12345678901", idempotencyKey: "idem-002"
    });
    assert.equal(pay2.status, 409);
    assert.equal(pay2.body.code, "OPEN_PAYOUT_EXISTS");

    // Admin GET /admin/api/referrals mostra saque pendente com flag ZERO_LOGIN_BUYER e topReferrers
    const admRefs = await call("/admin/api/referrals", null, true, "GET");
    assert.equal(admRefs.status, 200);
    assert.ok(admRefs.body.summary.pendingPayoutsCount >= 1);
    const pRow = admRefs.body.pendingPayouts.find((p) => p.id === pay1.body.payout.id);
    assert.ok(pRow);
    assert.equal(pRow.buyerZeroLoginCount, 1);
    assert.ok(pRow.flags.some((f) => f.code === "ZERO_LOGIN_BUYER"));

    // Admin rejeita saque -> devolve 2500c e limpa openPayoutId; segunda resolucao falha com 409
    const rej = await call("/admin/api/payout", { payoutId: pay1.body.payout.id, action: "rejected", note: "Chave divergente" }, true);
    assert.equal(rej.status, 200);
    assert.equal(rej.body.payout.status, "rejected");
    assert.equal(rej.body.wallet.availableCents, 3138);
    assert.equal(rej.body.wallet.openPayoutId, null);
    const doubleResolve = await call("/admin/api/payout", { payoutId: pay1.body.payout.id, action: "paid" }, true);
    assert.equal(doubleResolve.status, 409);

    // Afiliado pede novo saque pelo portal web (GET /web/api/referral/me + POST /web/api/referral/payout) e Admin aprova (paid)
    const affWebLogin = await webCall("/web/api/login", { email: "aff-main@x.com", password: "senha-forte-1" });
    const webRefMe = await webCall("/web/api/referral/me", null, affWebLogin.body.session, "GET");
    assert.equal(webRefMe.status, 200);
    assert.equal(webRefMe.body.code, code);
    assert.equal(webRefMe.body.wallet.availableCents, 3138);

    const webPay = await webCall("/web/api/referral/payout", {
      amountCents: 2600, pixType: "email", pixKey: "ruan@pix.com", holderName: "Ruan Motorista", cpf: "12345678901"
    }, affWebLogin.body.session);
    assert.equal(webPay.status, 200);
    const paid = await call("/admin/api/payout", { payoutId: webPay.body.payout.id, action: "paid", receiptRef: "E2E123456" }, true);
    assert.equal(paid.status, 200);
    assert.equal(paid.body.payout.status, "paid");
    assert.equal(paid.body.wallet.paidCents, 2600);
    assert.equal(paid.body.wallet.availableCents, 538);

    // Troca o restante (447c) por +7 dias Profissional no fallback (sem Play token) -> estende paidUntil + referralBonusMs
    const claimFallback = await call("/v1/referral/claim-days", { session: aff.body.session, optionId: "pro_7" });
    assert.equal(claimFallback.status, 200);
    assert.equal(claimFallback.body.deferredViaPlay, false);
    assert.equal(claimFallback.body.plan, "plano_pro");
    assert.equal(claimFallback.body.wallet.availableCents, 538 - 447);
    assert.equal((await store.getUser(affSub)).referralBonusMs, 7 * 86400_000);
  } finally {
    delete process.env.MERCADOPAGO_ACCESS_TOKEN;
    globalThis.fetch = origFetch;
  }
});

test("Phase 1 Cupons Admin (trial_ext, discount_pct, preview, reserva 30min, stacking 35%, rate-limit total) e Comunidade", async () => {
  const { store } = await import("./store.mjs");
  const { computeCommissionCents } = await import("./index.mjs");
  const origFetch = globalThis.fetch;
  process.env.MERCADOPAGO_ACCESS_TOKEN = "APP_USR-coup-test";
  await call("/admin/api/settings", { trialDays: 7, priceDaily: 2.0, priceMonthly: 14.9, priceProMonthly: 29.9, priceQuarterlyMonthly: 24.9 }, true);

  let paySeq = 800000;
  const mockPayById = {};
  globalThis.fetch = async (url, opts = {}) => {
    const sUrl = String(url);
    const body = opts.body ? JSON.parse(opts.body) : null;
    if (sUrl.endsWith("/v1/payments") && opts.method === "POST") {
      const id = ++paySeq;
      mockPayById[String(id)] = {
        id, status: "pending", currency_id: "BRL", transaction_amount: body.transaction_amount,
        live_mode: true, payment_method_id: "pix", external_reference: body.external_reference
      };
      return new Response(JSON.stringify({
        id, status: "pending",
        point_of_interaction: { transaction_data: { qr_code: "000201C" + id, qr_code_base64: "AQID", ticket_url: "https://mp/c" } }
      }), { status: 201 });
    }
    if (/\/v1\/payments\/\d+$/.test(sUrl)) {
      const id = sUrl.split("/").pop();
      return mockPayById[id]
        ? new Response(JSON.stringify(mockPayById[id]), { status: 200 })
        : new Response("{}", { status: 404 });
    }
    return new Response("{}", { status: 404 });
  };

  try {
    // 1) Criar cupons via /admin/api/coupons (trial_ext + discount_pct)
    const cTrial = await call("/admin/api/coupons", {
      code: "YT14DIAS", type: "trial_ext", days: 7, maxUses: 100, note: "Campanha YouTube"
    }, true);
    assert.equal(cTrial.status, 200);
    assert.equal(cTrial.body.coupon.type, "trial_ext");
    assert.equal(cTrial.body.coupon.firstPurchaseOnly, true);

    const cDisc20 = await call("/admin/api/coupons", {
      code: "OFF20", type: "discount_pct", discountPct: 20, maxUses: 1,
      allowReferralStack: true, // > 15% DEVE forcar allowReferralStack = false!
      allowedPlans: ["plano_pro", "plano_diario"] // plano_diario DEVE ser removido!
    }, true);
    assert.equal(cDisc20.status, 200);
    assert.equal(cDisc20.body.coupon.allowReferralStack, false);
    assert.deepEqual(cDisc20.body.coupon.allowedPlans, ["plano_pro"]);

    const cDisc15 = await call("/admin/api/coupons", {
      code: "STACK15", type: "discount_pct", discountPct: 15, maxUses: 10,
      allowReferralStack: true, allowedPlans: ["plano_pro", "plano_mensal"]
    }, true);
    assert.equal(cDisc15.status, 200);
    assert.equal(cDisc15.body.coupon.allowReferralStack, true);

    // 2) trial_ext estende trial (7 -> 14d), bloqueia 2a conta no MESMO aparelho (sub + deviceId), e acumula com indicacao!
    const yt = await login("yt-creator@x.com", "cel-YT0");
    const ytSub = (await call("/admin/api/overview", {}, true)).body.users.find((u) => u.email === "yt-creator@x.com").sub;
    const ytCode = (await call("/v1/referral/me", { session: yt.body.session })).body.code;

    const u1 = await call("/v1/auth/register", {
      email: "u-trialext1@x.com", password: "senha-forte-1", ...profile, deviceId: "cel-TE1", refCode: ytCode
    });
    assert.equal(u1.body.trialDays, 10); // 7 + 3 ref
    const rTe1 = await call("/v1/coupon/redeem", { session: u1.body.session, code: "YT14DIAS" });
    assert.equal(rTe1.status, 200);
    assert.equal(rTe1.body.status, "trial");
    assert.equal(Math.round((rTe1.body.until - Date.now()) / 86400_000), 17); // 10 + 7

    // 2a conta no MESMO celular nao consegue usar YT14DIAS (device lock)
    const u1SameDev = await call("/v1/auth/register", {
      email: "u-trialext2@x.com", password: "senha-forte-1", ...profile, deviceId: "cel-TE1"
    });
    const rTeSameDev = await call("/v1/coupon/redeem", { session: u1SameDev.body.session, code: "YT14DIAS" });
    assert.equal(rTeSameDev.status, 409);
    assert.equal(rTeSameDev.body.code, "COUPON_ALREADY");

    // 3) Preview & reserva 30min (COUPON_RES#) + plano_diario bloqueado
    const u2 = await call("/v1/auth/register", {
      email: "u-disc1@x.com", password: "senha-forte-1", ...profile, deviceId: "cel-DC1", refCode: ytCode
    });
    const u3 = await call("/v1/auth/register", {
      email: "u-disc2@x.com", password: "senha-forte-1", ...profile, deviceId: "cel-DC2", refCode: ytCode
    });

    const prevDiario = await call("/v1/billing/mp/preview", { session: u2.body.session, planId: "plano_diario", couponCode: "OFF20" });
    assert.equal(prevDiario.status, 400);
    assert.equal(prevDiario.body.code, "COUPON_PLAN_NOT_ALLOWED");

    const prev20 = await call("/v1/billing/mp/preview", { session: u2.body.session, planId: "plano_pro", couponCode: "OFF20" });
    assert.equal(prev20.status, 200);
    assert.equal(prev20.body.discountPct, 20);
    assert.equal(prev20.body.originalAmount, 29.9);
    assert.equal(prev20.body.discountAmount, 5.98);
    assert.equal(prev20.body.finalAmount, 23.92);
    assert.equal(prev20.body.allowReferralStack, false);

    // u2 gera Pix com OFF20 (maxUses=1) -> cria reserva de 30min; u3 fica temporariamente bloqueado (410)
    const ord20 = await call("/v1/billing/mp/create", { session: u2.body.session, productId: "plano_pro", method: "pix", couponCode: "OFF20" });
    assert.equal(ord20.status, 200);
    assert.equal(ord20.body.amount, 23.92);
    assert.equal(ord20.body.originalAmount, 29.9);
    assert.equal(ord20.body.discountAmount, 5.98);
    const u3BlockedByRes = await call("/v1/billing/mp/preview", { session: u3.body.session, planId: "plano_pro", couponCode: "OFF20" });
    assert.equal(u3BlockedByRes.status, 410);

    // Simula expiracao da reserva de 30min (QR nao pago nao esgota maxUses!) -> u3 agora consegue usar OFF20!
    const b = await store._backend();
    const resKey = `ORDER#${ord20.body.orderId}`;
    const resItem = await b.get("COUPON_RES#OFF20", resKey);
    await b.put("COUPON_RES#OFF20", resKey, { ...resItem, expiresAt: Date.now() - 1000 });
    const u3AfterExp = await call("/v1/billing/mp/create", { session: u3.body.session, productId: "plano_pro", method: "pix", couponCode: "OFF20" });
    assert.equal(u3AfterExp.status, 200);
    assert.equal(u3AfterExp.body.amount, 23.92);

    // u3 paga OFF20 (allowReferralStack=false) -> cupom consolidado permanentemente, 0 comissao para yt!
    const pid3 = Object.keys(mockPayById).find((k) => mockPayById[k].external_reference === u3AfterExp.body.orderId);
    mockPayById[pid3].status = "approved";
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: pid3 } });
    assert.equal((await store.getCoupon("OFF20")).uses, 1);
    assert.equal((await store.getWallet(ytSub)).pendingCents, 0, "OFF20 com allowReferralStack=false nao deve creditar comissao");

    // 4) STACK15 (15% OFF com allowReferralStack=true) -> envelope 35% (15% OFF + 20% = 598c no Pro)!
    const u4 = await call("/v1/auth/register", {
      email: "u-stack15@x.com", password: "senha-forte-1", ...profile, deviceId: "cel-ST15", refCode: ytCode
    });
    const ord15 = await call("/v1/billing/mp/create", { session: u4.body.session, productId: "plano_pro", method: "pix", couponCode: "STACK15" });
    assert.equal(ord15.status, 200);
    assert.equal(ord15.body.amount, 25.41); // 2990 - Math.round(2990*0.15=449) = 2541
    const pid4 = Object.keys(mockPayById).find((k) => mockPayById[k].external_reference === ord15.body.orderId);
    mockPayById[pid4].status = "approved";
    await call("/v1/billing/mp/webhook", { type: "payment", data: { id: pid4 } });
    // Envelope 35%: Math.floor(2990 * 0.35) - 449 = 1046 - 449 = 597c!
    assert.equal((await store.getWallet(ytSub)).pendingCents, 597);
    // Invariante duro: comissao sempre <= 40% da receita liquida apos taxa do gateway
    assert.ok(computeCommissionCents({ originalCents: 2990, netPaidCents: 2990, gatewayFeeRate: 0.50 }) <= Math.floor(2990 * 0.50 * 0.40));

    // 5) Rate limit em /v1/coupon/redeem conta TODAS as falhas (EXPIRED, ALREADY, USED_UP, 404)
    await call("/admin/api/coupons", { code: "EXPIRADO1", type: "days", days: 5, expiresAt: "2020-01-01" }, true);
    const uRl = await login("coupon-rl-all@x.com", "cel-CRL");
    for (let i = 0; i < 10; i++) {
      const r = await call("/v1/coupon/redeem", { session: uRl.body.session, code: "EXPIRADO1" });
      assert.equal(r.status, 410);
      assert.equal(r.body.code, "COUPON_EXPIRED");
    }
    const rLocked = await call("/v1/coupon/redeem", { session: uRl.body.session, code: "EXPIRADO1" });
    assert.equal(rLocked.status, 429);

    // 6) Comunidade (/admin/api/community + GET /v1/community)
    const badUrl = await call("/admin/api/community", { whatsappUrl: "javascript:alert(1)" }, true);
    assert.equal(badUrl.status, 400);
    const savedComm = await call("/admin/api/community", {
      whatsappUrl: "https://chat.whatsapp.com/ligeirinho",
      whatsappMembers: "240 motoristas",
      telegramUrl: "https://t.me/ligeirinho_oficial",
      supportUrl: "https://wa.me/5521999999999",
      addNotice: { title: "Bem-vindos!", body: "Novo programa Indique e Ganhe no ar.", pinned: false }
    }, true);
    assert.equal(savedComm.status, 200);
    const n1Id = savedComm.body.notices[0].id;
    const addPinned = await call("/admin/api/community", {
      addNotice: { title: "Aviso fixado", body: "Atualize para a versao 3.50.", pinned: true }
    }, true);
    assert.equal(addPinned.status, 200);
    const pubComm = await call("/v1/community", null, false, "GET");
    assert.equal(pubComm.status, 200);
    assert.equal(pubComm.body.whatsappUrl, "https://chat.whatsapp.com/ligeirinho");
    assert.equal(pubComm.body.whatsappMembers, "240 motoristas");
    assert.equal(pubComm.body.notices.length, 2);
    assert.equal(pubComm.body.notices[0].pinned, true);
    assert.ok(pubComm.body.notices[0].createdAt > 0);
    const delComm = await call("/admin/api/community", { deleteNoticeId: n1Id }, true);
    assert.equal(delComm.body.notices.length, 1);
    const admGetComm = await call("/admin/api/community", null, true, "GET");
    assert.equal(admGetComm.status, 200);
    assert.equal(admGetComm.body.notices.length, 1);
  } finally {
    delete process.env.MERCADOPAGO_ACCESS_TOKEN;
    globalThis.fetch = origFetch;
  }
});

test("FCM Push Notifications: register, segments, mock FCM + UNREGISTERED cleanup, Mural, RS256 JWT, 503 sem segredo e logout", async () => {
  const { createHandler, resetFcmCacheForTest } = await import("./index.mjs");
  const { SECRET_PARAMS } = await import("./secrets.mjs");
  const { store } = await import("./store.mjs");

  assert.equal(SECRET_PARAMS.FCM_SA_JSON_B64, "fcm_sa_json_b64");

  const callWith = async (h, path, body, admin = false, method = "POST") => {
    const [rawPath, qs] = path.split("?");
    const r = await h({
      rawPath,
      queryStringParameters: qs ? Object.fromEntries(new URLSearchParams(qs)) : undefined,
      requestContext: { http: { method } },
      body: body !== undefined && body !== null ? JSON.stringify(body) : undefined,
      headers: admin ? { "x-admin-token": process.env.ADMIN_TOKEN } : {}
    });
    return { status: r.statusCode, body: r.headers["Content-Type"].includes("json") ? JSON.parse(r.body) : r.body };
  };

  // Garante ambiente limpo de segredo FCM
  const savedFcmSa = process.env.FCM_SA_JSON_B64;
  delete process.env.FCM_SA_JSON_B64;
  resetFcmCacheForTest();

  try {
    // 1) Admin endpoints exigem autenticacao
    assert.equal((await call("/admin/api/push/history", null, false, "GET")).status, 401);
    assert.equal((await call("/admin/api/push/send", { title: "Oi", body: "Msg" }, false, "POST")).status, 401);

    // 2) Criar 4 usuarios em segmentos distintos: trial (play), active essencial (sideload), pro (play), expired (sideload)
    const uTrial = await login("push-trial@x.com", "cel-PT1", 72);
    const uEss = await login("push-ess@x.com", "cel-PE1", 72);
    const uPro = await login("push-pro@x.com", "cel-PP1", 72);
    const uExp = await login("push-exp@x.com", "cel-PX1", 72);

    const ov = await call("/admin/api/overview", {}, true);
    const subOf = (em) => ov.body.users.find((u) => u.email === em).sub;

    // Essencial ativo (plano_mensal)
    const essUser = await store.getUser(subOf("push-ess@x.com"));
    await store.putUser({ ...essUser, paidUntil: Date.now() + 30 * 86400_000, plan: "plano_mensal" });

    // Profissional ativo (plano_pro)
    const proUser = await store.getUser(subOf("push-pro@x.com"));
    await store.putUser({ ...proUser, paidUntil: Date.now() + 30 * 86400_000, plan: "plano_pro" });

    // Expirado
    await call("/admin/api/user", { sub: subOf("push-exp@x.com"), endPlan: true }, true);

    // 3) POST /v1/push/register — validacoes + registro
    assert.equal((await call("/v1/push/register", { session: "invalida", fcmToken: "t".repeat(40) })).status, 401);
    assert.equal((await call("/v1/push/register", { session: uTrial.body.session, fcmToken: "curto" })).status, 400);
    assert.equal((await call("/v1/push/register", { session: uTrial.body.session, fcmToken: "token com espaco invalido 12345" })).status, 400);

    const tokTrial = "fcm_token_trial_play_" + "a".repeat(30);
    const tokEss = "fcm_token_ess_sideload_" + "b".repeat(30);
    const tokPro = "fcm_token_pro_play_" + "c".repeat(30);
    const tokExp = "fcm_token_exp_sideload_" + "d".repeat(30);

    assert.equal((await call("/v1/push/register", { session: uTrial.body.session, fcmToken: tokTrial, dist: "play", appVersion: 72 })).status, 200);
    assert.equal((await call("/v1/push/register", { session: uEss.body.session, fcmToken: tokEss, dist: "sideload", appVersion: 72 })).status, 200);
    assert.equal((await call("/v1/push/register", { session: uPro.body.session, fcmToken: tokPro, dist: "play", appVersion: 72 })).status, 200);
    assert.equal((await call("/v1/push/register", { session: uExp.body.session, fcmToken: tokExp, dist: "sideload", appVersion: 72 })).status, 200);

    // Re-registrar mesmo (sub, did) atualiza sem duplicar
    assert.equal((await call("/v1/push/register", { session: uTrial.body.session, fcmToken: tokTrial, dist: "play", appVersion: 72 })).status, 200);
    assert.equal((await store.listPushTokens()).length, 4);

    // 4) GET /admin/api/push/history sem FCM_SA_JSON_B64 -> configured: false + KPIs exatos
    const histBefore = await call("/admin/api/push/history", null, true, "GET");
    assert.equal(histBefore.status, 200);
    assert.equal(histBefore.body.configured, false);
    assert.deepEqual(histBefore.body.stats, {
      total: 4, play: 2, sideload: 2, trial: 1, active: 2, pro: 1, expired: 1
    });

    // 5) POST /admin/api/push/send sem segredo -> 503 FCM_NOT_CONFIGURED (e NAO posta no Mural!)
    const commBefore503 = (await call("/v1/community", null, false, "GET")).body.notices.length;
    const notCfg = await call("/admin/api/push/send", {
      title: "Aviso sem segredo", body: "Teste 503", target: "all", action: "open_app", alsoPostToMural: true
    }, true);
    assert.equal(notCfg.status, 503);
    assert.equal(notCfg.body.code, "FCM_NOT_CONFIGURED");
    assert.match(notCfg.body.message, /\/ligeirinho\/fcm_sa_json_b64/);
    assert.equal((await call("/v1/community", null, false, "GET")).body.notices.length, commBefore503);

    // Validacao de campos
    assert.equal((await call("/admin/api/push/send", { title: "", body: "ok" }, true)).status, 400);
    assert.equal((await call("/admin/api/push/send", { title: "a".repeat(81), body: "ok" }, true)).status, 400);
    assert.equal((await call("/admin/api/push/send", { title: "ok", body: "b".repeat(301) }, true)).status, 400);
    assert.equal((await call("/admin/api/push/send", { title: "ok", body: "ok", target: "user", targetEmail: "invalido" }, true)).status, 400);

    // 6) Filtragem por todos os segmentos + seguranca Play Store (strip /conta, mercadopago, pix)
    const sentBatches = [];
    const mockHandler = createHandler({
      fcmSend: async (payload, tokenObj) => {
        sentBatches.push({ payload, tokenObj });
        return { ok: true };
      }
    });

    const expectTargets = async (target, expectedTokens, extra = {}) => {
      sentBatches.length = 0;
      const r = await callWith(mockHandler, "/admin/api/push/send", {
        title: `Seg ${target}`, body: `Msg ${target}`, target, action: "plans", ...extra
      }, true);
      assert.equal(r.status, 200, `segmento ${target} falhou: ${JSON.stringify(r.body)}`);
      assert.equal(r.body.matched, expectedTokens.length);
      assert.equal(r.body.sent, expectedTokens.length);
      assert.equal(r.body.failed, 0);
      assert.equal(r.body.cleaned, 0);
      const got = sentBatches.map((x) => x.payload.message.token).sort();
      assert.deepEqual(got, [...expectedTokens].sort(), `tokens divergentes no segmento ${target}`);
    };

    await expectTargets("all", [tokTrial, tokEss, tokPro, tokExp], { url: "https://ligeirinho.app/conta" });
    // Confirma Play Store safety: tokens dist="play" tiveram url /conta removida; sideload manteve!
    for (const item of sentBatches) {
      if (item.tokenObj.dist === "play") {
        assert.equal(item.payload.message.data.url, "", "Play Store nunca pode receber link /conta");
      } else {
        assert.equal(item.payload.message.data.url, "https://ligeirinho.app/conta");
      }
      assert.equal(item.payload.message.android.priority, "HIGH");
      assert.equal(item.payload.message.android.notification.channel_id, "ligeirinho_avisos");
      assert.equal(item.payload.message.android.notification.sound, "default");
    }

    await expectTargets("trial", [tokTrial]);
    await expectTargets("active", [tokEss, tokPro]);
    await expectTargets("pro", [tokPro]);
    await expectTargets("expired", [tokExp]);
    await expectTargets("play", [tokTrial, tokPro], { url: "https://www.mercadopago.com.br/pix" });
    assert.ok(sentBatches.every((x) => x.payload.message.data.url === ""), "Play Store deve remover url mercadopago/pix");
    await expectTargets("sideload", [tokEss, tokExp]);
    await expectTargets("user", [tokPro], { targetEmail: "PUSH-PRO@X.COM" });

    // 7) UNREGISTERED auto-cleanup + alsoPostToMural + historico newest-first + auditoria
    const cleanupHandler = createHandler({
      fcmSend: async (payload) => {
        if (payload.message.token === tokExp) {
          return {
            ok: false,
            status: 404,
            error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] }
          };
        }
        return { ok: true };
      }
    });
    const broadcastRes = await callWith(cleanupHandler, "/admin/api/push/send", {
      title: "Novidade v3.50!",
      body: "Notificações instantâneas liberadas para todos os motoristas.",
      target: "all",
      action: "community",
      alsoPostToMural: true
    }, true);
    assert.equal(broadcastRes.status, 200);
    assert.equal(broadcastRes.body.matched, 4);
    assert.equal(broadcastRes.body.sent, 3);
    assert.equal(broadcastRes.body.failed, 1);
    assert.equal(broadcastRes.body.cleaned, 1);
    assert.equal(broadcastRes.body.log.alsoPostToMural, true);

    // Token UNREGISTERED foi removido automaticamente!
    const histAfterClean = await callWith(cleanupHandler, "/admin/api/push/history", null, true, "GET");
    assert.equal(histAfterClean.status, 200);
    assert.equal(histAfterClean.body.configured, true);
    assert.deepEqual(histAfterClean.body.stats, {
      total: 3, play: 2, sideload: 1, trial: 1, active: 2, pro: 1, expired: 0
    });
    assert.ok(histAfterClean.body.history.length >= 2);
    assert.equal(histAfterClean.body.history[0].title, "Novidade v3.50!");

    // Mural da comunidade recebeu o aviso
    const commAfter = await call("/v1/community", null, false, "GET");
    assert.ok(commAfter.body.notices.some((n) => n.title === "Novidade v3.50!"));

    // Auditoria admin registrou push/send
    const audit = await call("/admin/api/audit", {}, true);
    assert.ok(audit.body.events.some((e) => e.what === "push/send"));

    // 8) Teste real de RS256 JWT + cache de 50 min + FCM HTTP v1 endpoint via fetchImpl
    const rsa = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
    const saObj = {
      project_id: "ligeirinho-fcm-test",
      client_email: "fcm-sender@ligeirinho-fcm-test.iam.gserviceaccount.com",
      private_key: rsa.privateKey.export({ type: "pkcs8", format: "pem" })
    };
    process.env.FCM_SA_JSON_B64 = Buffer.from(JSON.stringify(saObj)).toString("base64");
    resetFcmCacheForTest();

    let oauthCalls = 0;
    const fcmHttpPayloads = [];
    const realFlowHandler = createHandler({
      fetchImpl: async (url, opts = {}) => {
        const sUrl = String(url);
        if (sUrl === "https://oauth2.googleapis.com/token") {
          oauthCalls++;
          const params = new URLSearchParams(opts.body);
          const assertion = params.get("assertion");
          const [hB64, cB64, sB64] = assertion.split(".");
          const verified = crypto.verify("sha256", Buffer.from(`${hB64}.${cB64}`), rsa.publicKey, Buffer.from(sB64, "base64url"));
          assert.equal(verified, true, "Assinatura RS256 do JWT FCM deve verificar com a chave publica");
          const claims = JSON.parse(Buffer.from(cB64, "base64url").toString("utf8"));
          assert.equal(claims.scope, "https://www.googleapis.com/auth/firebase.messaging");
          assert.equal(claims.iss, saObj.client_email);
          return new Response(JSON.stringify({ access_token: "ya29.mock-fcm-token" }), { status: 200 });
        }
        if (sUrl === "https://fcm.googleapis.com/v1/projects/ligeirinho-fcm-test/messages:send") {
          assert.equal(opts.headers.Authorization, "Bearer ya29.mock-fcm-token");
          const body = JSON.parse(opts.body);
          fcmHttpPayloads.push(body);
          return new Response(JSON.stringify({ name: "projects/ligeirinho-fcm-test/messages/123" }), { status: 200 });
        }
        return new Response("not found", { status: 404 });
      }
    });

    const realSend1 = await callWith(realFlowHandler, "/admin/api/push/send", {
      title: "JWT Real 1", body: "Testando RS256", target: "pro", action: "referral"
    }, true);
    assert.equal(realSend1.status, 200);
    assert.equal(realSend1.body.sent, 1);
    assert.equal(fcmHttpPayloads.length, 1);
    assert.equal(fcmHttpPayloads[0].message.token, tokPro);
    assert.equal(fcmHttpPayloads[0].message.data.action, "referral");

    const realSend2 = await callWith(realFlowHandler, "/admin/api/push/send", {
      title: "JWT Real 2", body: "Usando cache OAuth", target: "trial", action: "open_app"
    }, true);
    assert.equal(realSend2.status, 200);
    assert.equal(realSend2.body.sent, 1);
    assert.equal(oauthCalls, 1, "Token OAuth do FCM deve ficar em cache (1 chamada OAuth para 2 envios)");

    // 9) Remocao de token no logout, unregister e deleteAccount
    const outTrial = await call("/v1/auth/logout", { session: uTrial.body.session });
    assert.equal(outTrial.status, 200);
    assert.equal((await store.listPushTokens()).some((t) => t.fcmToken === tokTrial), false);

    const unregEss = await call("/v1/push/unregister", { session: uEss.body.session });
    assert.equal(unregEss.status, 200);
    assert.equal((await store.listPushTokens()).some((t) => t.fcmToken === tokEss), false);

    const delPro = await call("/v1/account/delete", { session: uPro.body.session, deviceId: "cel-PP1" });
    assert.equal(delPro.status, 200);
    assert.equal((await store.listPushTokens()).length, 0);

    const histFinal = await call("/admin/api/push/history", null, true, "GET");
    assert.equal(histFinal.status, 200);
    assert.equal(histFinal.body.stats.total, 0);
  } finally {
    if (savedFcmSa === undefined) delete process.env.FCM_SA_JSON_B64;
    else process.env.FCM_SA_JSON_B64 = savedFcmSa;
    resetFcmCacheForTest();
  }
});

test("ai_parse (/v1/ai-parse e /admin/api/ai-parse): timeout alinhado em 1900 ms (< budget 2500 ms do Android) e sem Bedrock fallback por padrao", async () => {
  const { AI_PARSE_TIMEOUT_MS } = await import("./index.mjs");
  const { DEFAULT_AI_PARSE_TIMEOUT_MS, parseOfferLinesWithAi } = await import("./ai_parse.mjs");

  assert.equal(DEFAULT_AI_PARSE_TIMEOUT_MS, 1900);
  assert.equal(AI_PARSE_TIMEOUT_MS, 1900);

  // 1) Default do helper parseOfferLinesWithAi deve ser 1900 ms
  let seenInvokerTimeout = null;
  const direct = await parseOfferLinesWithAi({
    lines: ["Rua Teste Timeout, 12, Bonsucesso", "Avenida Brasil, 400, Ramos"],
    skipCache: true,
    invoker: async (opts) => {
      seenInvokerTimeout = opts.timeoutMs;
      return {
        modelId: "mock-gemini",
        latencyMs: 120,
        inputTokens: 10,
        outputTokens: 10,
        parsed: {
          pickup: { poi: "", street: "Rua Teste Timeout", number: "12", bairro: "Bonsucesso", city: "" },
          dropoff: { poi: "", street: "Avenida Brasil", number: "400", bairro: "Ramos", city: "" }
        }
      };
    }
  });
  assert.equal(direct.ok, true);
  assert.equal(seenInvokerTimeout, 1900);

  // 2) Rotas /v1/ai-parse e /admin/api/ai-parse chamam Gemini com AbortSignal.timeout(1900)
  const u = await login("ai-timeout@x.com", "cel-AI1900", 72);
  const origFetch = globalThis.fetch;
  const origTimeout = AbortSignal.timeout;
  const savedGeminiKey = process.env.GEMINI_API_KEY;
  const savedBedrockFallback = process.env.BEDROCK_FALLBACK;

  const observedTimeouts = [];
  const fetchedUrls = [];
  let fetchMode = "ok";

  process.env.GEMINI_API_KEY = "test-gemini-key-only";
  delete process.env.BEDROCK_FALLBACK;
  AbortSignal.timeout = (ms) => {
    observedTimeouts.push(ms);
    return origTimeout.call(AbortSignal, ms);
  };
  globalThis.fetch = async (url) => {
    fetchedUrls.push(String(url));
    if (fetchMode === "timeout") {
      const err = new DOMException("The operation was aborted due to timeout", "TimeoutError");
      throw err;
    }
    if (fetchMode === "503") {
      return new Response(JSON.stringify({ error: { code: 503, status: "UNAVAILABLE" } }), { status: 503 });
    }
    return new Response(JSON.stringify({
      candidates: [{
        content: {
          parts: [{
            text: JSON.stringify({
              pickup: { poi: "", street: "Rua Cardoso de Morais", number: "61", bairro: "Bonsucesso", city: "Rio de Janeiro" },
              dropoff: { poi: "", street: "Rua Sargento Pinto de Oliveira", number: "95", bairro: "Ramos", city: "Rio de Janeiro" }
            })
          }]
        }
      }],
      usageMetadata: { promptTokenCount: 120, candidatesTokenCount: 45 }
    }), { status: 200, headers: { "Content-Type": "application/json" } });
  };

  try {
    const linesOk = [
      "3 min (600 m)",
      "Rua Cardoso de Morais, 61, Bonsucesso - Rio de Janeiro",
      "6 min (2,1 km)",
      "Rua Sargento Pinto de Oliveira, 95, Ramos - Rio de Janeiro"
    ];

    const r1 = await call("/v1/ai-parse", { session: u.body.session, app: "99", hintCity: "Rio de Janeiro", lines: linesOk });
    assert.equal(r1.status, 200);
    assert.equal(r1.body.ok, true);
    assert.equal(r1.body.used, 1);
    assert.equal(r1.body.pickup.street, "Rua Cardoso de Morais");
    assert.equal(r1.body.dropoff.number, "95");
    assert.equal(observedTimeouts.length, 1);
    assert.equal(observedTimeouts[0], 1900, "/v1/ai-parse deve aplicar timeout de 1900 ms no Gemini");
    assert.match(fetchedUrls[0], /^https:\/\/generativelanguage\.googleapis\.com\//);

    // Segunda chamada igual vem do cache sem chamar fetch nem descontar cota
    const rCached = await call("/v1/ai-parse", { session: u.body.session, app: "99", hintCity: "Rio de Janeiro", lines: linesOk });
    assert.equal(rCached.status, 200);
    assert.equal(rCached.body.cached, "mem");
    assert.equal(rCached.body.used, 1);
    assert.equal(fetchedUrls.length, 1);

    // /admin/api/ai-parse tambem usa 1900 ms
    const rAdm = await call("/admin/api/ai-parse", { app: "99", hintCity: "Rio de Janeiro", lines: linesOk, skipCache: true }, true);
    assert.equal(rAdm.status, 200);
    assert.equal(observedTimeouts[1], 1900, "/admin/api/ai-parse deve aplicar timeout de 1900 ms");

    // Gemini timeout -> falha rapida com 502 e NAO chama Bedrock (BEDROCK_FALLBACK desligado)
    fetchMode = "timeout";
    const beforeTimeoutCalls = fetchedUrls.length;
    const rTimeout = await call("/v1/ai-parse", {
      session: u.body.session,
      app: "99",
      lines: ["Rua Timeout Caso Unico, 11, Olaria", "Rua Destino Timeout, 22, Penha"]
    });
    assert.equal(rTimeout.status, 502);
    assert.equal(rTimeout.body.code, "AI_UNAVAILABLE");
    assert.equal(observedTimeouts[2], 1900);
    assert.equal(fetchedUrls.length, beforeTimeoutCalls + 1, "Sem BEDROCK_FALLBACK nao deve tentar Bedrock apos timeout");

    // Gemini HTTP 503 -> falha rapida com 502 e NAO chama Bedrock
    fetchMode = "503";
    const before503Calls = fetchedUrls.length;
    const r503 = await call("/v1/ai-parse", {
      session: u.body.session,
      app: "99",
      lines: ["Rua Quinhentos E Tres, 33, Ramos", "Rua Destino Quinhentos, 44, Bonsucesso"]
    });
    assert.equal(r503.status, 502);
    assert.equal(r503.body.code, "AI_UNAVAILABLE");
    assert.equal(observedTimeouts[3], 1900);
    assert.equal(fetchedUrls.length, before503Calls + 1, "Sem BEDROCK_FALLBACK nao deve tentar Bedrock apos 503");
  } finally {
    AbortSignal.timeout = origTimeout;
    globalThis.fetch = origFetch;
    if (savedGeminiKey === undefined) delete process.env.GEMINI_API_KEY;
    else process.env.GEMINI_API_KEY = savedGeminiKey;
    if (savedBedrockFallback === undefined) delete process.env.BEDROCK_FALLBACK;
    else process.env.BEDROCK_FALLBACK = savedBedrockFallback;
  }
});

test("atualizacao obrigatoria por canal: APK sideload obrigatorio NUNCA trava Google Play", async () => {
  const { versionGate } = await import("./index.mjs");
  const { store } = await import("./store.mjs");

  const versions = [
    { versionCode: 78, versionName: "3.56", active: true, uploaded: true, mandatory: true, notes: "APK urgente sideload", s3Key: "apks/78.apk", sha256: "aa".repeat(32), size: 123456 }
  ];

  // 1) Pure versionGate: Play NAO e travado por APK sideload obrigatorio
  const playGate = versionGate(77, {}, versions, () => "https://s3/78.apk", "play");
  assert.equal(playGate.mustUpdate, false);
  assert.equal(playGate.hasUpdate, false);
  assert.equal(playGate.apk, false);
  assert.equal(playGate.sha256, "");
  assert.equal(playGate.size, 0);
  assert.equal(playGate.updateUrl, "https://play.google.com/store/apps/details?id=com.ligeirinho.filtrocorridas");
  assert.equal(playGate.channel, "play");

  // 2) Sideload e legado (canal omitido) continuam travados pelo APK obrigatorio
  const sideGate = versionGate(77, {}, versions, () => "https://s3/78.apk", "sideload");
  assert.equal(sideGate.mustUpdate, true);
  assert.equal(sideGate.hasUpdate, true);
  assert.equal(sideGate.apk, true);
  assert.equal(sideGate.updateUrl, "https://s3/78.apk");
  assert.equal(sideGate.channel, "sideload");

  const legacyGate = versionGate(77, {}, versions, () => "https://s3/78.apk");
  assert.equal(legacyGate.mustUpdate, true);
  assert.equal(legacyGate.apk, true);

  // 3) minVersionCodePlay e minVersionCodeSideload independentes
  const cfgSplit = {
    minVersionCodeSideload: 78,
    minVersionCodePlay: 76,
    latestVersionCodePlay: 77,
    playUpdateUrl: "https://play.google.com/store/apps/details?id=com.ligeirinho.filtrocorridas&hl=pt_BR",
    message: "Atualize na loja"
  };
  const play77 = versionGate(77, cfgSplit, versions, () => "https://s3/78.apk", "play");
  assert.equal(play77.mustUpdate, false);
  assert.equal(play77.hasUpdate, false);
  assert.equal(play77.apk, false);
  assert.equal(play77.updateUrl, cfgSplit.playUpdateUrl);

  const play75 = versionGate(75, cfgSplit, versions, () => "https://s3/78.apk", "play");
  assert.equal(play75.mustUpdate, true);
  assert.equal(play75.hasUpdate, true);
  assert.equal(play75.apk, false);
  assert.equal(play75.minVersionCode, 76);
  assert.equal(play75.latestVersionCode, 77);

  // 4) Integracao HTTP: /v1/auth, /v1/license, /v1/status, /v1/app-config, /admin/api/app-config e /admin HTML
  await store.putVersion(versions[0]);
  try {
    await call("/admin/api/app-config", { minVersionCode: 0, minVersionCodeSideload: 78, minVersionCodePlay: 0, latestVersionCodePlay: 77 }, true);

    const playLogin = await call("/admin/api/test-login", { email: "play-ch@x.com", deviceId: "cel-PLAY-CH", appVersion: 77, channel: "play" }, true);
    assert.equal(playLogin.status, 200);
    assert.equal(playLogin.body.update.mustUpdate, false);
    assert.equal(playLogin.body.update.apk, false);
    assert.ok(playLogin.body.license, "Usuario Play v77 NAO pode perder licenca por APK sideload obrigatorio v78");

    // Chamada seguinte em /v1/status sem repetir channel usa user.lastChannel salvo ("play")
    const playStatus = await call("/v1/status", { session: playLogin.body.session, appVersion: 77 });
    assert.equal(playStatus.status, 200);
    assert.equal(playStatus.body.update.mustUpdate, false);
    assert.equal(playStatus.body.update.channel, "play");
    assert.ok(playStatus.body.license);

    const sideLogin = await call("/admin/api/test-login", { email: "side-ch@x.com", deviceId: "cel-SIDE-CH", appVersion: 77, channel: "sideload" }, true);
    assert.equal(sideLogin.status, 200);
    assert.equal(sideLogin.body.update.mustUpdate, true);
    assert.equal(sideLogin.body.update.apk, true);
    assert.equal(sideLogin.body.license, null);

    // /v1/app-config respeita query ?channel=play vs ?channel=sideload
    const pubPlay = await call("/v1/app-config?v=77&channel=play", null, false, "GET");
    assert.equal(pubPlay.status, 200);
    assert.equal(pubPlay.body.update.mustUpdate, false);
    assert.equal(pubPlay.body.update.apk, false);

    const pubSide = await call("/v1/app-config?v=77&channel=sideload", null, false, "GET");
    assert.equal(pubSide.status, 200);
    assert.equal(pubSide.body.update.mustUpdate, true);

    // Aumentar minVersionCodePlay para 78 trava Play v77 e mantem apk=false + URL Play Store
    const cfgRes = await call("/admin/api/app-config", { minVersionCodePlay: 78, latestVersionCodePlay: 78 }, true);
    assert.equal(cfgRes.status, 200);
    assert.equal(cfgRes.body.appConfig.minVersionCodePlay, 78);
    assert.equal(cfgRes.body.appConfig.minVersionCodeSideload, 78);

    const playLocked = await call("/v1/license", { session: playLogin.body.session, appVersion: 77, channel: "play" });
    assert.equal(playLocked.status, 200);
    assert.equal(playLocked.body.update.mustUpdate, true);
    assert.equal(playLocked.body.update.apk, false);
    assert.match(playLocked.body.update.updateUrl, /^https:\/\/play\.google\.com\//);
    assert.equal(playLocked.body.license, null);

    // Verifica que /admin HTML contem controles de canal + painel de uso/BETA e JS sintaticamente valido
    const adminRes = await call("/admin", null, false, "GET");
    assert.equal(adminRes.status, 200);
    assert.ok(adminRes.body.includes('id="cfgMinPlay"'));
    assert.ok(adminRes.body.includes('id="cfgMinSideload"'));
    assert.ok(adminRes.body.includes('id="usageKpis"'));
    assert.ok(adminRes.body.includes('id="betaReadinessBody"'));
    const scriptMatch = adminRes.body.match(/<script>([\s\S]+?)<\/script>/);
    assert.ok(scriptMatch, "admin.html deve ter bloco <script>");
    // Compila o JS do painel sem executar (garante zero erro de sintaxe)
    new Function(scriptMatch[1]);
  } finally {
    await store.delVersion(78);
    await call("/admin/api/app-config", {}, true);
  }
});

test("telemetria por conta (/v1/usage-summary): sanitizacao estrita, 4KB cap, idempotencia, zonas OFF e prontidao BETA no admin", async () => {
  const { sanitizeUsageSummary } = await import("./index.mjs");
  const todayBrt = new Date(Date.now() - 3 * 3_600_000).toISOString().slice(0, 10);

  // 1) Sem sessao -> 401
  const unauth = await call("/v1/usage-summary", { date: todayBrt, vehicle: "moto", zonesEnabled: false });
  assert.equal(unauth.status, 401);

  const u1 = await call("/admin/api/test-login", { email: "tel1@x.com", deviceId: "cel-TEL1", appVersion: 78, channel: "play" }, true);
  const u2 = await call("/admin/api/test-login", { email: "tel2@x.com", deviceId: "cel-TEL2", appVersion: 78, channel: "sideload" }, true);

  // 2) Payload > 4 KB -> 413 PAYLOAD_TOO_LARGE
  const huge = await call("/v1/usage-summary", {
    session: u1.body.session,
    date: todayBrt,
    junk: "x".repeat(4200)
  });
  assert.equal(huge.status, 413);
  assert.equal(huge.body.code, "PAYLOAD_TOO_LARGE");

  // 3) Data invalida -> 400 BAD_DATE
  const badDate = await call("/v1/usage-summary", {
    session: u1.body.session,
    date: "2026-99-99"
  });
  assert.equal(badDate.status, 400);
  assert.equal(badDate.body.code, "BAD_DATE");

  // 4) Sanitizacao estrita descarta qualquer PII, endereco, coordenada ou plataforma fora da allowlist
  const dirtyPayload = {
    session: u1.body.session,
    date: todayBrt,
    channel: "play",
    appVersion: 78,
    vehicle: "moto",
    zonesEnabled: false,
    onlineMinutes: 9999, // clamped para 1440
    reason: "first_accept",
    address: "Rua Secreta 123, Copacabana",
    lat: -22.9711,
    lng: -43.1822,
    rawText: "Passageiro Joao Silva",
    platforms: {
      uber: { offersSeen: 10, offersAcceptedAuto: 1, offersAcceptedManual: 2, offersRejected: 7, ocrP50Ms: 120, ocrP95Ms: 80, secretNote: "nao guardar" },
      ifood_beta: { offersSeen: 5, offersAcceptedAuto: 0, offersAcceptedManual: 0, offersRejected: 0, betaParseOk: 4, betaParseIncomplete: 1, betaParseErrors: 0, ocrP50Ms: 180, ocrP95Ms: 340 },
      "Rua das Flores 99": { offersSeen: 99 }
    }
  };
  const s = sanitizeUsageSummary(dirtyPayload);
  assert.ok(!s.err);
  const serialized = JSON.stringify(s.data);
  assert.ok(!serialized.includes("Rua Secreta"));
  assert.ok(!serialized.includes("Copacabana"));
  assert.ok(!serialized.includes("Joao Silva"));
  assert.ok(!serialized.includes("Rua das Flores"));
  assert.ok(!serialized.includes("secretNote"));
  assert.ok(!serialized.includes("-22.9711"));
  assert.equal(s.data.onlineMinutes, 1440);
  assert.equal(s.data.platforms.uber.ocrP95Ms, 120, "ocrP95Ms deve ser >= ocrP50Ms");

  // 5) Envio real + idempotencia (reenvio identico nao dobra; flush maior avanca para max)
  const r1 = await call("/v1/usage-summary", { ...dirtyPayload, onlineMinutes: 45 });
  assert.equal(r1.status, 200);
  assert.equal(r1.body.ok, true);
  assert.equal(r1.body.usage.totalOffersAccepted, 3);
  assert.equal(r1.body.usage.zonesEnabled, false);
  assert.ok(!JSON.stringify(r1.body).includes("Rua Secreta"));

  // Reenvio duplicado -> exatamente os mesmos contadores
  const r1Dup = await call("/v1/usage-summary", { ...dirtyPayload, onlineMinutes: 45 });
  assert.equal(r1Dup.status, 200);
  assert.equal(r1Dup.body.usage.totalOffersAccepted, 3);
  assert.equal(r1Dup.body.usage.platforms.uber.offersSeen, 10);

  // Flush posterior com contadores maiores -> atualiza para max
  const r1Next = await call("/v1/usage-summary", {
    session: u1.body.session,
    date: todayBrt,
    channel: "play",
    appVersion: 78,
    vehicle: "moto",
    zonesEnabled: false,
    onlineMinutes: 90,
    reason: "periodic",
    platforms: {
      uber: { offersSeen: 18, offersAcceptedAuto: 2, offersAcceptedManual: 3, offersRejected: 13 },
      ifood_beta: { betaParseOk: 8, betaParseIncomplete: 1, betaParseErrors: 1, ocrP50Ms: 170, ocrP95Ms: 310 }
    }
  });
  assert.equal(r1Next.status, 200);
  assert.equal(r1Next.body.usage.totalOffersAccepted, 5);
  assert.equal(r1Next.body.usage.onlineMinutes, 90);
  assert.equal(r1Next.body.usage.platforms.ifood_beta.betaParseOk, 8);

  // Segundo motorista (carro, zonas ligadas, indrive_beta)
  const r2 = await call("/v1/usage-summary", {
    session: u2.body.session,
    date: todayBrt,
    channel: "sideload",
    appVersion: 78,
    vehicle: "carro",
    zonesEnabled: true,
    onlineMinutes: 60,
    reason: "shift_end",
    platforms: {
      "99": { offersSeen: 12, offersAcceptedAuto: 0, offersAcceptedManual: 4, offersRejected: 8 },
      uber_delivery_beta: { betaParseOk: 3, betaParseIncomplete: 0, betaParseErrors: 0, ocrP50Ms: 0, ocrP95Ms: 0 },
      "99_food_beta": { betaParseOk: 2, betaParseIncomplete: 0, betaParseErrors: 0, ocrP50Ms: 0, ocrP95Ms: 0 },
      "99_options_beta": { betaParseOk: 4, betaParseIncomplete: 0, betaParseErrors: 0, ocrP50Ms: 0, ocrP95Ms: 0 },
      indrive_beta: { betaParseOk: 9, betaParseIncomplete: 0, betaParseErrors: 1, ocrP50Ms: 210, ocrP95Ms: 420 }
    }
  });
  assert.equal(r2.status, 200);

  // 6) Admin overview expoe uso agregado (ativos com zonas OFF, aceitas, prontidao BETA) e ficha do usuario
  const ov = await call("/admin/api/overview", { usageDate: todayBrt }, true);
  assert.equal(ov.status, 200);
  const us = ov.body.usageSummary;
  assert.ok(us);
  assert.equal(us.date, todayBrt);
  assert.ok(us.reportingUsers >= 2);
  assert.ok(us.activeUsersZonesDisabled >= 1);
  assert.ok(us.activeAcceptingZonesDisabled >= 1);
  assert.ok(us.totalOffersAccepted >= 9);
  const ifood = us.betaReadiness.find((b) => b.platform === "ifood_beta");
  const indrive = us.betaReadiness.find((b) => b.platform === "indrive_beta");
  assert.ok(ifood);
  assert.equal(ifood.parseOk, 8);
  assert.equal(ifood.parseIncomplete, 1);
  assert.equal(ifood.parseErrors, 1);
  assert.equal(ifood.okRatePct, 80);
  assert.ok(indrive);
  assert.equal(indrive.parseOk, 9);
  assert.equal(indrive.parseErrors, 1);
  assert.equal(indrive.okRatePct, 90);

  const u1Row = ov.body.users.find((x) => x.email === "tel1@x.com");
  assert.ok(u1Row.lastUsageAt > 0);
  assert.equal(u1Row.lastUsageSummary.zonesEnabled, false);
  assert.equal(u1Row.lastUsageSummary.totalOffersAccepted, 5);

  // 7) Exclusao de conta LGPD remove resumo de uso do usuario
  const del = await call("/v1/account/delete", { session: u1.body.session });
  assert.equal(del.status, 200);
  const ovAfterDel = await call("/admin/api/overview", { usageDate: todayBrt }, true);
  assert.equal(ovAfterDel.body.usageSummary.reportingUsers, us.reportingUsers - 1);
});

test("regras declarativas remotas (/v1/platform-rules): sanitizacao estrita, sem scripts e sem pacotes Uber/99", async () => {
  const pub0 = await handler({
    rawPath: "/v1/platform-rules",
    requestContext: { http: { method: "GET", path: "/v1/platform-rules" } }
  });
  const j0 = JSON.parse(pub0.body);
  assert.equal(pub0.statusCode, 200);
  assert.equal(j0.ok, true);
  assert.equal(j0.version, 1);
  assert.deepEqual(j0.overrides, {});

  const admSave = await call("/admin/api/platform-rules", {
    overrides: {
      IFOOD: {
        triggerViewIds: ["br.com.ifood.driver.app:id/offer_card", "bad id with spaces"],
        extraPositiveMarkers: ["Aceitar corrida", "x"],
        extraNegativeMarkers: ["Extrato semanal"],
        extraPriceRegexes: ["valor:\\s*(\\d+,\\d{2})", "(a+)+", "no_group", "(?<=x)(\\d+)"],
        extraDistanceRegexes: ["dist:\\s*(\\d+[.,]?\\d*)\\s*km"],
        extraDurationRegexes: ["tempo:\\s*(\\d+)\\s*m"],
        extraPackages: ["com.ubercab.driver", "br.com.ifood.driver.alt"],
        script: "return evil()",
        lua: "print(1)",
        sadThreshold: 999,
        forceRefreshMs: 500
      },
      UNKNOWN_APP: {
        triggerViewIds: ["foo:id/bar"]
      }
    }
  }, true);
  assert.equal(admSave.status, 200);
  assert.equal(admSave.body.version, 2);
  const ifood = admSave.body.overrides.IFOOD;
  assert.deepEqual(ifood.triggerViewIds, ["br.com.ifood.driver.app:id/offer_card"]);
  assert.deepEqual(ifood.extraPositiveMarkers, ["Aceitar corrida"]);
  assert.deepEqual(ifood.extraNegativeMarkers, ["Extrato semanal"]);
  assert.deepEqual(ifood.extraPriceRegexes, ["valor:\\s*(\\d+,\\d{2})"]);
  assert.deepEqual(ifood.extraDistanceRegexes, ["dist:\\s*(\\d+[.,]?\\d*)\\s*km"]);
  assert.deepEqual(ifood.extraDurationRegexes, ["tempo:\\s*(\\d+)\\s*m"]);
  assert.equal(ifood.extraPackages, undefined);
  assert.equal(ifood.script, undefined);
  assert.equal(ifood.lua, undefined);
  assert.equal(ifood.sadThreshold, 20.0);
  assert.equal(ifood.forceRefreshMs, 3000);
  assert.equal(admSave.body.overrides.UNKNOWN_APP, undefined);

  const pub1 = await handler({
    rawPath: "/v1/platform-rules",
    requestContext: { http: { method: "GET", path: "/v1/platform-rules" } }
  });
  const j1 = JSON.parse(pub1.body);
  assert.equal(pub1.statusCode, 200);
  assert.equal(j1.version, 2);
  assert.deepEqual(j1.overrides.IFOOD.triggerViewIds, ["br.com.ifood.driver.app:id/offer_card"]);
});
