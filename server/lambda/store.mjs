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
  const query = async (pk, limit = 50, ascending = false) => {
    const items = [...m.values()].filter((v) => v.pk === pk);
    items.sort((a, b) => (ascending ? (a.sk > b.sk ? 1 : a.sk < b.sk ? -1 : 0) : (a.sk < b.sk ? 1 : a.sk > b.sk ? -1 : 0)));
    return items.slice(0, limit).map((v) => structuredClone(v));
  };
  const queryAll = async (pk, skPrefix = "", ascending = true) => {
    const items = [...m.values()].filter((v) => v.pk === pk && (!skPrefix || String(v.sk).startsWith(skPrefix)));
    items.sort((a, b) => (ascending ? (a.sk > b.sk ? 1 : a.sk < b.sk ? -1 : 0) : (a.sk < b.sk ? 1 : a.sk > b.sk ? -1 : 0)));
    return items.map((v) => structuredClone(v));
  };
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
  const reserveCounter = async (pk, sk, field, limit) => {
    const it = (await get(pk, sk)) || {};
    const cur = Number(it[field]) || 0;
    if (cur >= limit) return { ok: false, n: cur };
    it[field] = cur + 1;
    await put(pk, sk, it);
    return { ok: true, n: it[field] };
  };
  const incrementCodeAttempt = async (pk, sk, maxAttempts) => {
    const it = await get(pk, sk);
    if (!it) return { ok: false, attempts: maxAttempts };
    const cur = Number(it.attempts) || 0;
    if (cur >= maxAttempts) return { ok: false, attempts: cur };
    it.attempts = cur + 1;
    await put(pk, sk, it);
    return { ok: true, attempts: it.attempts };
  };
  const claimLoginCode = async (pk, sk, did, now) => {
    const it = await get(pk, sk);
    if (!it || it.used || (it.expiresAt && it.expiresAt < now)) return null;
    it.used = true;
    it.usedAt = now;
    it.usedDevice = did;
    await put(pk, sk, it);
    return it;
  };
  const transitionStatus = async (pk, sk, expectedStatus, nextStatus, extra = {}) => {
    const it = await get(pk, sk);
    if (!it || it.status !== expectedStatus) return null;
    const updated = { ...it, ...extra, status: nextStatus };
    await put(pk, sk, updated);
    return updated;
  };
  const ensureWalletObj = (it) => ({
    availableCents: Number(it?.availableCents) || 0,
    pendingCents: Number(it?.pendingCents) || 0,
    paidCents: Number(it?.paidCents) || 0,
    daysClaimed: Number(it?.daysClaimed) || 0,
    openPayoutId: it?.openPayoutId || null,
    locked: !!it?.locked,
    clawbackCount: Number(it?.clawbackCount) || 0,
    updatedAt: it?.updatedAt || 0
  });
  const walletAddPending = async (sub, amountCents, now) => {
    const cur = ensureWalletObj(await get(`WALLET#${sub}`, "META"));
    cur.pendingCents += amountCents;
    cur.updatedAt = now;
    await put(`WALLET#${sub}`, "META", cur);
    return cur;
  };
  const walletMaturePending = async (sub, amountCents, now) => {
    const cur = ensureWalletObj(await get(`WALLET#${sub}`, "META"));
    if (cur.pendingCents < amountCents) return null;
    cur.pendingCents -= amountCents;
    cur.availableCents += amountCents;
    if (cur.availableCents >= 0 && cur.locked) cur.locked = false;
    cur.updatedAt = now;
    await put(`WALLET#${sub}`, "META", cur);
    return cur;
  };
  const walletClawbackPending = async (sub, amountCents, now) => {
    const cur = ensureWalletObj(await get(`WALLET#${sub}`, "META"));
    cur.pendingCents = Math.max(0, cur.pendingCents - amountCents);
    cur.clawbackCount += 1;
    cur.updatedAt = now;
    await put(`WALLET#${sub}`, "META", cur);
    return cur;
  };
  const walletClawbackAvailable = async (sub, amountCents, now) => {
    const cur = ensureWalletObj(await get(`WALLET#${sub}`, "META"));
    cur.availableCents -= amountCents;
    cur.clawbackCount += 1;
    if (cur.availableCents < 0) cur.locked = true;
    cur.updatedAt = now;
    await put(`WALLET#${sub}`, "META", cur);
    return cur;
  };
  const walletDebitForDays = async (sub, costCents, days, now) => {
    const cur = ensureWalletObj(await get(`WALLET#${sub}`, "META"));
    if (cur.locked) return { ok: false, code: "WALLET_LOCKED", wallet: cur };
    if (cur.availableCents < costCents) return { ok: false, code: "INSUFFICIENT_BALANCE", wallet: cur };
    cur.availableCents -= costCents;
    cur.daysClaimed += days;
    cur.updatedAt = now;
    await put(`WALLET#${sub}`, "META", cur);
    return { ok: true, wallet: cur };
  };
  const walletReservePayout = async (sub, amountCents, payoutItem, queueSk, idemKey, now) => {
    if (idemKey && m.has(k(`PAYOUT_IDEM#${sub}#${idemKey}`, "META"))) {
      return { ok: false, code: "IDEMPOTENT_DUPLICATE" };
    }
    if (m.has(k(`PAYOUT#${payoutItem.id}`, "META"))) {
      return { ok: false, code: "PAYOUT_EXISTS" };
    }
    const cur = ensureWalletObj(await get(`WALLET#${sub}`, "META"));
    if (cur.locked) return { ok: false, code: "WALLET_LOCKED", wallet: cur };
    if (cur.openPayoutId) return { ok: false, code: "OPEN_PAYOUT_EXISTS", wallet: cur };
    if (cur.availableCents < amountCents) return { ok: false, code: "INSUFFICIENT_BALANCE", wallet: cur };
    cur.availableCents -= amountCents;
    cur.openPayoutId = payoutItem.id;
    cur.updatedAt = now;
    await put(`WALLET#${sub}`, "META", cur);
    await put(`PAYOUT#${payoutItem.id}`, "META", payoutItem);
    await put("PAYOUTS#PENDING", queueSk, { payoutId: payoutItem.id, sub, amountCents, requestedAt: now });
    await put(`PAYOUT_USER#${sub}`, queueSk, { payoutId: payoutItem.id, requestedAt: now });
    if (idemKey) {
      await put(`PAYOUT_IDEM#${sub}#${idemKey}`, "META", { payoutId: payoutItem.id, at: now });
    }
    return { ok: true, wallet: cur, payout: payoutItem };
  };
  const walletResolvePayout = async (payoutId, action, meta, now) => {
    const payout = await get(`PAYOUT#${payoutId}`, "META");
    if (!payout) return { ok: false, code: "NOT_FOUND" };
    if (payout.status !== "requested") return { ok: false, code: "INVALID_STATE", payout };
    const cur = ensureWalletObj(await get(`WALLET#${payout.sub}`, "META"));
    if (cur.openPayoutId !== payoutId) return { ok: false, code: "INVALID_STATE", payout };
    if (action === "paid") {
      cur.paidCents += Number(payout.amountCents) || 0;
      cur.openPayoutId = null;
      cur.updatedAt = now;
      const updatedPayout = {
        ...payout, status: "paid", resolvedAt: now,
        resolvedBy: meta.resolvedBy || "", receiptRef: meta.receiptRef || "", note: meta.note || ""
      };
      await put(`WALLET#${payout.sub}`, "META", cur);
      await put(`PAYOUT#${payoutId}`, "META", updatedPayout);
      if (payout.queueSk) await del("PAYOUTS#PENDING", payout.queueSk);
      return { ok: true, wallet: cur, payout: updatedPayout };
    }
    if (action === "rejected") {
      cur.availableCents += Number(payout.amountCents) || 0;
      if (cur.availableCents >= 0 && cur.locked) cur.locked = false;
      cur.openPayoutId = null;
      cur.updatedAt = now;
      const updatedPayout = {
        ...payout, status: "rejected", resolvedAt: now,
        resolvedBy: meta.resolvedBy || "", note: meta.note || ""
      };
      await put(`WALLET#${payout.sub}`, "META", cur);
      await put(`PAYOUT#${payoutId}`, "META", updatedPayout);
      if (payout.queueSk) await del("PAYOUTS#PENDING", payout.queueSk);
      return { ok: true, wallet: cur, payout: updatedPayout };
    }
    return { ok: false, code: "BAD_ACTION" };
  };
  return {
    get, put, putIfAbsent, scan, query, queryAll, del, add, incrementCouponUses, reserveCounter,
    commitUsage: async (sub, version, item, prior, summary) => {
      const key = k('USER#' + sub, 'PROFILE');
      const user = m.get(key);
      const day = k(item.pk, item.sk);
      if (!user || user.deleted || (user.sessionVersion || 0) !== version ||
          (m.get(day)?.revision || 0) !== prior) return false;
      m.set(day, structuredClone(item));
      m.set(key, { ...user, lastUsageAt: summary.updatedAt, lastUsageSummary: structuredClone(summary) });
      return true;
    },
    incrementCodeAttempt, claimLoginCode, transitionStatus,
    walletAddPending, walletMaturePending, walletClawbackPending, walletClawbackAvailable,
    walletDebitForDays, walletReservePayout, walletResolvePayout, _m: m
  };
}

async function dynamoStore() {
  const { DynamoDBClient } = await import("@aws-sdk/client-dynamodb");
  const {
    DynamoDBDocumentClient, GetCommand, PutCommand, ScanCommand, UpdateCommand, QueryCommand, DeleteCommand, TransactWriteCommand
  } = await import("@aws-sdk/lib-dynamodb");
  const doc = DynamoDBDocumentClient.from(new DynamoDBClient({}), { marshallOptions: { removeUndefinedValues: true } });
  const get = async (pk, sk) => (await doc.send(new GetCommand({ TableName: TABLE, Key: { pk, sk } }))).Item || null;
  const del = async (pk, sk) => { await doc.send(new DeleteCommand({ TableName: TABLE, Key: { pk, sk } })); };
  return {
    get,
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
    commitUsage: async (sub, version, item, prior, summary) => {
      try {
        await doc.send(new TransactWriteCommand({ TransactItems: [
          { Update: {
            TableName: TABLE, Key: { pk: 'USER#' + sub, sk: 'PROFILE' },
            UpdateExpression: "SET lastUsageAt = :now, lastUsageSummary = :summary",
            ConditionExpression: "attribute_exists(pk) AND (attribute_not_exists(#deleted) OR #deleted = :no) AND " +
              (version === 0 ? "(attribute_not_exists(sessionVersion) OR sessionVersion = :v)" : "sessionVersion = :v"),
            ExpressionAttributeNames: { "#deleted": "deleted" },
            ExpressionAttributeValues: { ":v": version, ":no": false, ":now": summary.updatedAt, ":summary": summary }
          } },
          { Put: {
            TableName: TABLE, Item: item,
            ConditionExpression: prior ? "revision = :prior" : "attribute_not_exists(revision)",
            ...(prior ? { ExpressionAttributeValues: { ":prior": prior } } : {})
          } }
        ] }));
        return true;
      } catch (e) {
        if (e?.name === "TransactionCanceledException") return false;
        throw e;
      }
    },
    scan: async (prefix, skEq, consistent = false) => {
      const out = [];
      let start;
      do {
        const r = await doc.send(new ScanCommand({
          TableName: TABLE, ExclusiveStartKey: start,
          ConsistentRead: consistent,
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
          ConditionExpression: "attribute_exists(pk)",
          ExpressionAttributeNames: { "#u": "uses", "#t": "ttl" },
          ExpressionAttributeValues: { ":one": 1 }
        };
        if (maxUses > 0) {
          params.ConditionExpression = "attribute_exists(pk) AND (attribute_not_exists(#u) OR #u < :max)";
          params.ExpressionAttributeValues[":max"] = maxUses;
        }
        await doc.send(new UpdateCommand(params));
        return true;
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") return false;
        throw e;
      }
    },
    query: async (pk, limit = 50, ascending = false) => (await doc.send(new QueryCommand({
      TableName: TABLE, KeyConditionExpression: "pk = :p", ExpressionAttributeValues: { ":p": pk }, ScanIndexForward: !!ascending, Limit: limit
    }))).Items || [],
    queryAll: async (pk, skPrefix = "", ascending = true) => {
      const out = [];
      let start;
      do {
        const r = await doc.send(new QueryCommand({
          TableName: TABLE,
          ExclusiveStartKey: start,
          KeyConditionExpression: skPrefix ? "pk = :p AND begins_with(sk, :s)" : "pk = :p",
          ExpressionAttributeValues: skPrefix ? { ":p": pk, ":s": skPrefix } : { ":p": pk },
          ScanIndexForward: !!ascending
        }));
        out.push(...(r.Items || []));
        start = r.LastEvaluatedKey;
      } while (start);
      return out;
    },
    reserveCounter: async (pk, sk, field, limit) => {
      try {
        const r = await doc.send(new UpdateCommand({
          TableName: TABLE,
          Key: { pk, sk },
          UpdateExpression: "ADD #f :one SET #t = :ttl",
          ConditionExpression: "attribute_not_exists(#f) OR #f < :lim",
          ExpressionAttributeNames: { "#f": field, "#t": "ttl" },
          ExpressionAttributeValues: { ":one": 1, ":lim": limit, ":ttl": Math.floor(Date.now() / 1000) + 3 * 86400 },
          ReturnValues: "UPDATED_NEW"
        }));
        return { ok: true, n: Number(r.Attributes?.[field]) || 1 };
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") return { ok: false, n: limit };
        throw e;
      }
    },
    incrementCodeAttempt: async (pk, sk, maxAttempts) => {
      try {
        const r = await doc.send(new UpdateCommand({
          TableName: TABLE,
          Key: { pk, sk },
          UpdateExpression: "ADD #a :one",
          ConditionExpression: "attribute_exists(pk) AND (attribute_not_exists(#a) OR #a < :max)",
          ExpressionAttributeNames: { "#a": "attempts" },
          ExpressionAttributeValues: { ":one": 1, ":max": maxAttempts },
          ReturnValues: "UPDATED_NEW"
        }));
        return { ok: true, attempts: Number(r.Attributes?.attempts) || 1 };
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") return { ok: false, attempts: maxAttempts };
        throw e;
      }
    },
    claimLoginCode: async (pk, sk, did, now) => {
      try {
        const r = await doc.send(new UpdateCommand({
          TableName: TABLE,
          Key: { pk, sk },
          UpdateExpression: "SET #u = :true, usedAt = :now, usedDevice = :did",
          ConditionExpression: "attribute_exists(pk) AND (attribute_not_exists(#u) OR #u = :false) AND (attribute_not_exists(expiresAt) OR expiresAt >= :now)",
          ExpressionAttributeNames: { "#u": "used" },
          ExpressionAttributeValues: { ":true": true, ":false": false, ":now": now, ":did": did },
          ReturnValues: "ALL_NEW"
        }));
        return r.Attributes || null;
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") return null;
        throw e;
      }
    },
    transitionStatus: async (pk, sk, expectedStatus, nextStatus, extra = {}) => {
      try {
        const names = { "#st": "status" };
        const values = { ":expected": expectedStatus, ":next": nextStatus };
        const sets = ["#st = :next"];
        let idx = 0;
        for (const [field, val] of Object.entries(extra || {})) {
          if (field === "pk" || field === "sk" || field === "status" || val === undefined) continue;
          idx++;
          names[`#f${idx}`] = field;
          values[`:v${idx}`] = val;
          sets.push(`#f${idx} = :v${idx}`);
        }
        const r = await doc.send(new UpdateCommand({
          TableName: TABLE,
          Key: { pk, sk },
          UpdateExpression: "SET " + sets.join(", "),
          ConditionExpression: "attribute_exists(pk) AND #st = :expected",
          ExpressionAttributeNames: names,
          ExpressionAttributeValues: values,
          ReturnValues: "ALL_NEW"
        }));
        return r.Attributes || null;
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") return null;
        throw e;
      }
    },
    walletAddPending: async (sub, amountCents, now) => {
      const r = await doc.send(new UpdateCommand({
        TableName: TABLE,
        Key: { pk: `WALLET#${sub}`, sk: "META" },
        UpdateExpression: "SET availableCents = if_not_exists(availableCents, :z), paidCents = if_not_exists(paidCents, :z), daysClaimed = if_not_exists(daysClaimed, :z), pendingCents = if_not_exists(pendingCents, :z) + :amt, updatedAt = :now",
        ExpressionAttributeValues: { ":z": 0, ":amt": amountCents, ":now": now },
        ReturnValues: "ALL_NEW"
      }));
      return r.Attributes || null;
    },
    walletMaturePending: async (sub, amountCents, now) => {
      try {
        const r = await doc.send(new UpdateCommand({
          TableName: TABLE,
          Key: { pk: `WALLET#${sub}`, sk: "META" },
          UpdateExpression: "SET pendingCents = pendingCents - :amt, availableCents = if_not_exists(availableCents, :z) + :amt, updatedAt = :now",
          ConditionExpression: "attribute_exists(pk) AND pendingCents >= :amt",
          ExpressionAttributeValues: { ":z": 0, ":amt": amountCents, ":now": now },
          ReturnValues: "ALL_NEW"
        }));
        if (r.Attributes && r.Attributes.locked && (Number(r.Attributes.availableCents) || 0) >= 0) {
          await doc.send(new UpdateCommand({
            TableName: TABLE,
            Key: { pk: `WALLET#${sub}`, sk: "META" },
            UpdateExpression: "SET #l = :false",
            ConditionExpression: "availableCents >= :z",
            ExpressionAttributeNames: { "#l": "locked" },
            ExpressionAttributeValues: { ":false": false, ":z": 0 }
          })).catch(() => {});
          r.Attributes.locked = false;
        }
        return r.Attributes || null;
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") return null;
        throw e;
      }
    },
    walletClawbackPending: async (sub, amountCents, now) => {
      try {
        const r = await doc.send(new UpdateCommand({
          TableName: TABLE,
          Key: { pk: `WALLET#${sub}`, sk: "META" },
          UpdateExpression: "SET pendingCents = pendingCents - :amt, clawbackCount = if_not_exists(clawbackCount, :z) + :one, updatedAt = :now",
          ConditionExpression: "attribute_exists(pk) AND pendingCents >= :amt",
          ExpressionAttributeValues: { ":amt": amountCents, ":z": 0, ":one": 1, ":now": now },
          ReturnValues: "ALL_NEW"
        }));
        return r.Attributes || null;
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") {
          const r2 = await doc.send(new UpdateCommand({
            TableName: TABLE,
            Key: { pk: `WALLET#${sub}`, sk: "META" },
            UpdateExpression: "SET pendingCents = :z, clawbackCount = if_not_exists(clawbackCount, :z) + :one, updatedAt = :now",
            ExpressionAttributeValues: { ":z": 0, ":one": 1, ":now": now },
            ReturnValues: "ALL_NEW"
          }));
          return r2.Attributes || null;
        }
        throw e;
      }
    },
    walletClawbackAvailable: async (sub, amountCents, now) => {
      const r = await doc.send(new UpdateCommand({
        TableName: TABLE,
        Key: { pk: `WALLET#${sub}`, sk: "META" },
        UpdateExpression: "SET availableCents = if_not_exists(availableCents, :z) - :amt, clawbackCount = if_not_exists(clawbackCount, :z) + :one, updatedAt = :now",
        ExpressionAttributeValues: { ":z": 0, ":amt": amountCents, ":one": 1, ":now": now },
        ReturnValues: "ALL_NEW"
      }));
      if (r.Attributes && (Number(r.Attributes.availableCents) || 0) < 0) {
        await doc.send(new UpdateCommand({
          TableName: TABLE,
          Key: { pk: `WALLET#${sub}`, sk: "META" },
          UpdateExpression: "SET #l = :true",
          ConditionExpression: "availableCents < :z",
          ExpressionAttributeNames: { "#l": "locked" },
          ExpressionAttributeValues: { ":true": true, ":z": 0 }
        })).catch(() => {});
        r.Attributes.locked = true;
      }
      return r.Attributes || null;
    },
    walletDebitForDays: async (sub, costCents, days, now) => {
      try {
        const r = await doc.send(new UpdateCommand({
          TableName: TABLE,
          Key: { pk: `WALLET#${sub}`, sk: "META" },
          UpdateExpression: "SET availableCents = availableCents - :cost, daysClaimed = if_not_exists(daysClaimed, :z) + :days, updatedAt = :now",
          ConditionExpression: "attribute_exists(pk) AND availableCents >= :cost AND (attribute_not_exists(#l) OR #l = :false)",
          ExpressionAttributeNames: { "#l": "locked" },
          ExpressionAttributeValues: { ":cost": costCents, ":days": days, ":z": 0, ":now": now, ":false": false },
          ReturnValues: "ALL_NEW"
        }));
        return { ok: true, wallet: r.Attributes };
      } catch (e) {
        if (e?.name === "ConditionalCheckFailedException") {
          const cur = await get(`WALLET#${sub}`, "META");
          return { ok: false, code: cur?.locked ? "WALLET_LOCKED" : "INSUFFICIENT_BALANCE", wallet: cur };
        }
        throw e;
      }
    },
    walletReservePayout: async (sub, amountCents, payoutItem, queueSk, idemKey, now) => {
      const items = [
        {
          Update: {
            TableName: TABLE,
            Key: { pk: `WALLET#${sub}`, sk: "META" },
            UpdateExpression: "SET availableCents = availableCents - :amt, openPayoutId = :pid, updatedAt = :now",
            ConditionExpression: "attribute_exists(pk) AND availableCents >= :amt AND (attribute_not_exists(openPayoutId) OR openPayoutId = :null OR openPayoutId = :empty) AND (attribute_not_exists(#l) OR #l = :false)",
            ExpressionAttributeNames: { "#l": "locked" },
            ExpressionAttributeValues: { ":amt": amountCents, ":pid": payoutItem.id, ":now": now, ":null": null, ":empty": "", ":false": false }
          }
        },
        {
          Put: {
            TableName: TABLE,
            Item: { ...payoutItem, pk: `PAYOUT#${payoutItem.id}`, sk: "META" },
            ConditionExpression: "attribute_not_exists(pk)"
          }
        },
        {
          Put: {
            TableName: TABLE,
            Item: { pk: "PAYOUTS#PENDING", sk: queueSk, payoutId: payoutItem.id, sub, amountCents, requestedAt: now },
            ConditionExpression: "attribute_not_exists(pk)"
          }
        },
        {
          Put: {
            TableName: TABLE,
            Item: { pk: `PAYOUT_USER#${sub}`, sk: queueSk, payoutId: payoutItem.id, requestedAt: now }
          }
        }
      ];
      if (idemKey) {
        items.push({
          Put: {
            TableName: TABLE,
            Item: { pk: `PAYOUT_IDEM#${sub}#${idemKey}`, sk: "META", payoutId: payoutItem.id, at: now },
            ConditionExpression: "attribute_not_exists(pk)"
          }
        });
      }
      try {
        await doc.send(new TransactWriteCommand({ TransactItems: items }));
        const wallet = await get(`WALLET#${sub}`, "META");
        return { ok: true, wallet, payout: payoutItem };
      } catch (e) {
        if (e?.name === "TransactionCanceledException") {
          if (idemKey && await get(`PAYOUT_IDEM#${sub}#${idemKey}`, "META")) {
            return { ok: false, code: "IDEMPOTENT_DUPLICATE" };
          }
          const cur = await get(`WALLET#${sub}`, "META");
          if (cur?.locked) return { ok: false, code: "WALLET_LOCKED", wallet: cur };
          if (cur?.openPayoutId) return { ok: false, code: "OPEN_PAYOUT_EXISTS", wallet: cur };
          return { ok: false, code: "INSUFFICIENT_BALANCE", wallet: cur };
        }
        throw e;
      }
    },
    walletResolvePayout: async (payoutId, action, meta, now) => {
      const payout = await get(`PAYOUT#${payoutId}`, "META");
      if (!payout) return { ok: false, code: "NOT_FOUND" };
      if (payout.status !== "requested") return { ok: false, code: "INVALID_STATE", payout };
      const amt = Number(payout.amountCents) || 0;
      const items = [];
      if (action === "paid") {
        items.push(
          {
            Update: {
              TableName: TABLE,
              Key: { pk: `PAYOUT#${payoutId}`, sk: "META" },
              UpdateExpression: "SET #st = :paid, resolvedAt = :now, resolvedBy = :who, receiptRef = :ref, #nt = :note",
              ConditionExpression: "#st = :req",
              ExpressionAttributeNames: { "#st": "status", "#nt": "note" },
              ExpressionAttributeValues: { ":paid": "paid", ":req": "requested", ":now": now, ":who": meta.resolvedBy || "", ":ref": meta.receiptRef || "", ":note": meta.note || "" }
            }
          },
          {
            Update: {
              TableName: TABLE,
              Key: { pk: `WALLET#${payout.sub}`, sk: "META" },
              UpdateExpression: "SET paidCents = if_not_exists(paidCents, :z) + :amt, openPayoutId = :null, updatedAt = :now",
              ConditionExpression: "openPayoutId = :pid",
              ExpressionAttributeValues: { ":z": 0, ":amt": amt, ":null": null, ":now": now, ":pid": payoutId }
            }
          }
        );
      } else if (action === "rejected") {
        items.push(
          {
            Update: {
              TableName: TABLE,
              Key: { pk: `PAYOUT#${payoutId}`, sk: "META" },
              UpdateExpression: "SET #st = :rej, resolvedAt = :now, resolvedBy = :who, #nt = :note",
              ConditionExpression: "#st = :req",
              ExpressionAttributeNames: { "#st": "status", "#nt": "note" },
              ExpressionAttributeValues: { ":rej": "rejected", ":req": "requested", ":now": now, ":who": meta.resolvedBy || "", ":note": meta.note || "" }
            }
          },
          {
            Update: {
              TableName: TABLE,
              Key: { pk: `WALLET#${payout.sub}`, sk: "META" },
              UpdateExpression: "SET availableCents = if_not_exists(availableCents, :z) + :amt, openPayoutId = :null, updatedAt = :now",
              ConditionExpression: "openPayoutId = :pid",
              ExpressionAttributeValues: { ":z": 0, ":amt": amt, ":null": null, ":now": now, ":pid": payoutId }
            }
          }
        );
      } else {
        return { ok: false, code: "BAD_ACTION" };
      }
      if (payout.queueSk) {
        items.push({ Delete: { TableName: TABLE, Key: { pk: "PAYOUTS#PENDING", sk: payout.queueSk } } });
      }
      try {
        await doc.send(new TransactWriteCommand({ TransactItems: items }));
        const [updatedPayout, wallet] = await Promise.all([
          get(`PAYOUT#${payoutId}`, "META"),
          get(`WALLET#${payout.sub}`, "META")
        ]);
        if (action === "rejected" && wallet && wallet.locked && (Number(wallet.availableCents) || 0) >= 0) {
          await doc.send(new UpdateCommand({
            TableName: TABLE,
            Key: { pk: `WALLET#${payout.sub}`, sk: "META" },
            UpdateExpression: "SET #l = :false",
            ConditionExpression: "availableCents >= :z",
            ExpressionAttributeNames: { "#l": "locked" },
            ExpressionAttributeValues: { ":false": false, ":z": 0 }
          })).catch(() => {});
          wallet.locked = false;
        }
        return { ok: true, wallet, payout: updatedPayout };
      } catch (e) {
        if (e?.name === "TransactionCanceledException") {
          return { ok: false, code: "INVALID_STATE", payout: await get(`PAYOUT#${payoutId}`, "META") };
        }
        throw e;
      }
    },
    del
  };
}

let backendPromise = null;
const backend = () => (backendPromise ||= (process.env.STORE === "memory" ? Promise.resolve(memoryStore()) : dynamoStore()));
const strip = (it) => { if (!it) return it; const { pk, sk, ...rest } = it; return rest; };

// Cache curto em memoria (60 s) para evitar DynamoDB Scan em cada chamada de licenca / app-config
const CACHE_TTL_MS = 60_000;
let cfgCache = { at: 0, val: null };
let versionsCache = { at: 0, val: null };
let communityCache = { at: 0, val: null };
let pushLogSeq = 0;

export const store = {
  invalidateCache() {
    cfgCache = { at: 0, val: null };
    versionsCache = { at: 0, val: null };
    communityCache = { at: 0, val: null };
  },
  async getUser(sub) { return strip(await (await backend()).get(`USER#${sub}`, "PROFILE")); },
  async putUser(u) { await (await backend()).put(`USER#${u.sub}`, "PROFILE", u); },
  async listUsers() { return (await (await backend()).scan("USER#", "PROFILE")).map(strip); },
  async getDevice(did) { return did ? strip(await (await backend()).get(`DEVICE#${did}`, "META")) : null; },
  async putDevice(d) { await (await backend()).put(`DEVICE#${d.did}`, "META", d); },
  async listDevices() { return (await (await backend()).scan("DEVICE#", "META")).map(strip); },
  // Indice cruzado aparelho <-> usuario para anti-autoindicacao multi-canal
  async recordDeviceUser(did, sub, now = Date.now()) {
    if (!did || !sub) return;
    const b = await backend();
    await Promise.all([
      b.put(`DEVICE#${did}`, `USER#${sub}`, { did, sub, lastSeenAt: now }),
      b.put(`USERDEV#${sub}`, `DEV#${did}`, { did, sub, lastSeenAt: now })
    ]);
  },
  async getUsersForDevice(did) {
    if (!did) return [];
    const items = await (await backend()).query(`DEVICE#${did}`, 200);
    return items.filter((x) => String(x.sk).startsWith("USER#")).map((x) => x.sk.slice(5));
  },
  async getDevicesForUser(sub) {
    if (!sub) return [];
    const items = await (await backend()).query(`USERDEV#${sub}`, 200);
    return items.filter((x) => String(x.sk).startsWith("DEV#")).map((x) => x.sk.slice(4));
  },
  async haveSharedDevice(subA, subB) {
    if (!subA || !subB || subA === subB) return false;
    const [devsA, devsB] = await Promise.all([this.getDevicesForUser(subA), this.getDevicesForUser(subB)]);
    if (!devsA.length || !devsB.length) return false;
    const setA = new Set(devsA);
    return devsB.some((d) => setA.has(d));
  },
  async getCoupon(code) { return strip(await (await backend()).get(`COUPON#${code}`, "META")); },
  async putCoupon(c) {
    // Garante que nenhum campo ttl antigo permaneca no cupom ao salvar/editar
    const { ttl: _drop, ...clean } = c || {};
    await (await backend()).put(`COUPON#${clean.code}`, "META", clean);
  },
  async listCoupons() { return (await (await backend()).scan("COUPON#", "META")).map(strip); },
  async couponUsedBy(code, sub) { return !!(await (await backend()).get(`COUPON#${code}`, `USED#${sub}`)); },
  async couponUsedByDevice(code, did) { return did ? !!(await (await backend()).get(`COUPON#${code}`, `DEV#${did}`)) : false; },
  /** Resgate atomico de cupom: garante uso unico por conta (e aparelho quando lockDevice=true), respeita maxUses e nao coloca TTL no cupom. */
  async markCouponUsedAtomic(code, sub, maxUses, at, did = "", lockDevice = false) {
    const b = await backend();
    const inserted = await b.putIfAbsent(`COUPON#${code}`, `USED#${sub}`, { at, ...(did ? { did } : {}) });
    if (!inserted) return { ok: false, code: "COUPON_ALREADY" };
    let devInserted = false;
    if (lockDevice && did) {
      devInserted = await b.putIfAbsent(`COUPON#${code}`, `DEV#${did}`, { sub, at });
      if (!devInserted) {
        await b.del(`COUPON#${code}`, `USED#${sub}`);
        return { ok: false, code: "COUPON_DEVICE_ALREADY" };
      }
    }
    const incOk = await b.incrementCouponUses(`COUPON#${code}`, "META", Number(maxUses) || 0);
    if (!incOk) {
      await b.del(`COUPON#${code}`, `USED#${sub}`);
      if (devInserted && did) await b.del(`COUPON#${code}`, `DEV#${did}`);
      return { ok: false, code: "COUPON_USED_UP" };
    }
    return { ok: true };
  },
  /** Consolida uso de cupom de checkout apos pagamento ja aprovado (honra o pedido pago mesmo em corrida). */
  async commitCouponUsedForOrder(code, sub, did, at) {
    if (!code || !sub) return;
    const b = await backend();
    const inserted = await b.putIfAbsent(`COUPON#${code}`, `USED#${sub}`, { at, ...(did ? { did } : {}) });
    if (did) await b.putIfAbsent(`COUPON#${code}`, `DEV#${did}`, { sub, at });
    if (inserted) {
      await b.incrementCouponUses(`COUPON#${code}`, "META", 0);
    }
  },
  // Reservas temporarias (30 min) de cupons de desconto no checkout MP (QR nao pago nao esgota maxUses)
  async putCouponReservation(code, orderId, data) {
    const expiresAt = data?.expiresAt || (Date.now() + 30 * 60_000);
    const ttl = Math.floor(expiresAt / 1000) + 300;
    await (await backend()).put(`COUPON_RES#${code}`, `ORDER#${orderId}`, { ...data, orderId, expiresAt, ttl });
  },
  async delCouponReservation(code, orderId) {
    if (!code || !orderId) return;
    await (await backend()).del(`COUPON_RES#${code}`, `ORDER#${orderId}`);
  },
  async listCouponReservations(code, now = Date.now()) {
    const items = await (await backend()).query(`COUPON_RES#${code}`, 500);
    return items.map(strip).filter((r) => (r.expiresAt || 0) > now);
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
  /** Reivindica atomicamente o teste gratis de um celular (evita 2 logins simultaneos ganharem teste). */
  async claimDeviceTrialAtomic(did, sub, now) {
    if (!did) return true;
    return await (await backend()).putIfAbsent(`DEVICE#${did}`, "TRIAL_CLAIM", { sub, at: now });
  },
  async clearDeviceTrialClaim(did) {
    if (!did) return;
    await (await backend()).del(`DEVICE#${did}`, "TRIAL_CLAIM");
  },
  async claimLoginCodeAtomic(code, did, now) {
    return strip(await (await backend()).claimLoginCode(`LOGINCODE#${code}`, "META", did, now));
  },
  /** Reivindica atomicamente um purchaseToken (checa tambem chave legada slice-200). */
  async claimPurchaseOwner(token, sub) {
    const b = await backend();
    const legacy = await b.get(`PURCHASE#${String(token || "").slice(0, 200)}`, "META");
    if (legacy?.sub && legacy.sub !== sub) return { ok: false, owner: legacy.sub };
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
  /** Reserva atomica de cota (evita corrida TOCTOU em requisicoes simultaneas). */
  async reserveTrafficQuota(sub, day, limit) { return (await backend()).reserveCounter(`QUOTA#${sub}#${day}`, "TRAFFIC", "n", limit); },
  async reserveGlobalCap(kind, day, limit) { return (await backend()).reserveCounter(`GLOBALCAP#${kind}#${day}`, "N", "n", limit); },
  // Buscas de endereco na AWS: contador separado (o painel soma tudo que comeca com "QUOTA#" como transito)
  async getGeoQuota(sub, day) { return Number((await (await backend()).get(`GEOQ#${sub}#${day}`, "GEOCODE"))?.n) || 0; },
  async incrementGeoQuota(sub, day) { return (await backend()).add(`GEOQ#${sub}#${day}`, "GEOCODE", "n", 1); },
  async reserveGeoQuota(sub, day, limit) { return (await backend()).reserveCounter(`GEOQ#${sub}#${day}`, "GEOCODE", "n", limit); },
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
  // Organizador de OCR via Amazon Nova Micro (Bedrock): cota diaria separada + cache compartilhado (30 dias)
  async getAiQuota(sub, day) { return Number((await (await backend()).get(`AIQ#${sub}#${day}`, "AIPARSE"))?.n) || 0; },
  async reserveAiQuota(sub, day, limit) { return (await backend()).reserveCounter(`AIQ#${sub}#${day}`, "AIPARSE", "n", limit); },
  async getAiParseCache(key) {
    const it = strip(await (await backend()).get(`AIPC#${key}`, "V1"));
    if (!it) return null;
    if (it.ttl && it.ttl < Math.floor(Date.now() / 1000)) return null;
    return it;
  },
  async putAiParseCache(key, result, model = "nova-micro", ttlDays = 30) {
    const now = Date.now();
    const ttl = Math.floor(now / 1000) + ttlDays * 86400;
    await (await backend()).put(`AIPC#${key}`, "V1", { result, model, at: now, ttl });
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
  async claimEmailLink(email, sub) { return (await backend()).putIfAbsent(`EMAIL#${email}`, "META", { sub }); },
  // Indice de e-mail canonico (remove pontos do Gmail e +alias) para bloquear multi-conta / autoindicacao
  async subForCanonicalEmail(canon) { return canon ? (await (await backend()).get(`CANON_EMAIL#${canon}`, "META"))?.sub || null : null; },
  async linkCanonicalEmail(canon, sub) { if (canon && sub) await (await backend()).put(`CANON_EMAIL#${canon}`, "META", { sub }); },
  async claimCanonicalEmailLink(canon, sub) { return canon && sub ? (await backend()).putIfAbsent(`CANON_EMAIL#${canon}`, "META", { sub }) : true; },
  // Auditoria financeira PERMANENTE (sem TTL!)
  async logFinancialAudit(kind, detail, now = Date.now()) {
    const month = new Date(now).toISOString().slice(0, 7);
    const sk = `${String(now).padStart(13, "0")}#${crypto.randomBytes(3).toString("hex")}`;
    await (await backend()).put(`AUDIT_FIN#${month}`, sk, { kind: String(kind || ""), detail: detail || {}, at: now });
  },
  async listFinancialAudit(month, limit = 100) {
    const m = month || new Date().toISOString().slice(0, 7);
    return (await (await backend()).query(`AUDIT_FIN#${m}`, limit)).map(strip);
  },
  // codigos de 6 digitos (confirmar e-mail / trocar senha)
  async getCode(email, purpose) { return strip(await (await backend()).get(`CODE#${email}`, purpose)); },
  async putCode(email, purpose, c) { await (await backend()).put(`CODE#${email}`, purpose, c); },
  async incrementCodeAttemptsAtomic(email, purpose, maxAttempts = 5) {
    return (await backend()).incrementCodeAttempt(`CODE#${email}`, purpose, maxAttempts);
  },
  async delCode(email, purpose) { await (await backend()).put(`CODE#${email}`, purpose, { exp: 0, used: true, ttl: Math.floor(Date.now() / 1000) + 3600 }); },
  // Fila de limpeza pendente do S3 (se deleteObject falhar na exclusao da conta, dailyJob tenta de novo)
  async markPendingPurge(sub, keys) {
    await (await backend()).put("PURGE_PENDING", `U#${sub}`, { sub, keys: (keys || []).slice(0, 500), at: Date.now() });
  },
  async listPendingPurges() { return (await (await backend()).query("PURGE_PENDING", 200)).map(strip); },
  async clearPendingPurge(sub) { await (await backend()).del("PURGE_PENDING", `U#${sub}`); },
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
  // Programa de indicacao unificado (codigos, registros, quarentena, carteira atomica e saques Pix)
  async getReferralCode(code) { return code ? strip(await (await backend()).get(`REFCODE#${code}`, "META")) : null; },
  async claimReferralCodeAtomic(code, sub, now = Date.now()) {
    return (await backend()).putIfAbsent(`REFCODE#${code}`, "META", { code, sub, createdAt: now });
  },
  async putReferralRecord(rec) {
    await (await backend()).put(`REF_BY#${rec.referrerSub}`, `BUYER#${rec.buyerSub}`, rec);
  },
  async getReferralByPair(referrerSub, buyerSub) {
    if (!referrerSub || !buyerSub) return null;
    return strip(await (await backend()).get(`REF_BY#${referrerSub}`, `BUYER#${buyerSub}`));
  },
  async listReferralsByReferrer(referrerSub, limit = 200) {
    if (!referrerSub) return [];
    const items = await (await backend()).query(`REF_BY#${referrerSub}`, limit);
    return items.filter((x) => String(x.sk).startsWith("BUYER#")).map(strip).sort((a, b) => (b.createdAt || 0) - (a.createdAt || 0));
  },
  async listAllReferralRecords() {
    return (await (await backend()).scan("REF_BY#")).filter((x) => String(x.sk).startsWith("BUYER#")).map(strip);
  },
  async claimCommissionTx(source, txId, data) {
    return (await backend()).putIfAbsent(`COMMTX#${source}:${txId}`, "META", data);
  },
  async getCommissionTx(source, txId) {
    return strip(await (await backend()).get(`COMMTX#${source}:${txId}`, "META"));
  },
  async transitionCommissionTxStatus(source, txId, expectedStatus, nextStatus, extra = {}) {
    return strip(await (await backend()).transitionStatus(`COMMTX#${source}:${txId}`, "META", expectedStatus, nextStatus, extra));
  },
  async setPlayCommTxForToken(token, txId) {
    if (!token || !txId) return;
    await (await backend()).put(`COMMTX_PLAYTOK#${tokenHash(token)}`, "META", { source: "play", txId });
  },
  async getPlayCommTxForToken(token) {
    if (!token) return null;
    return strip(await (await backend()).get(`COMMTX_PLAYTOK#${tokenHash(token)}`, "META"));
  },
  async claimReferralBuyerOnce(buyerSub, data) {
    return (await backend()).putIfAbsent(`REF_BUYER#${buyerSub}`, "META", data);
  },
  async getReferralBuyerClaim(buyerSub) {
    return buyerSub ? strip(await (await backend()).get(`REF_BUYER#${buyerSub}`, "META")) : null;
  },
  async putPendingHold(holdSk, data) {
    await (await backend()).put("HOLDS#PENDING", holdSk, data);
  },
  async delPendingHold(holdSk) {
    if (!holdSk) return;
    await (await backend()).del("HOLDS#PENDING", holdSk);
  },
  async listPendingHolds(limit = 500) {
    return (await (await backend()).query("HOLDS#PENDING", limit, true)).map((x) => ({ ...strip(x), holdSk: x.sk }));
  },
  async getWallet(sub) {
    const raw = sub ? strip(await (await backend()).get(`WALLET#${sub}`, "META")) : null;
    return {
      availableCents: Number(raw?.availableCents) || 0,
      pendingCents: Number(raw?.pendingCents) || 0,
      paidCents: Number(raw?.paidCents) || 0,
      daysClaimed: Number(raw?.daysClaimed) || 0,
      openPayoutId: raw?.openPayoutId || null,
      locked: !!raw?.locked,
      clawbackCount: Number(raw?.clawbackCount) || 0
    };
  },
  async listWallets() {
    return (await (await backend()).scan("WALLET#", "META")).map((x) => ({
      sub: x.pk.slice(7),
      availableCents: Number(x.availableCents) || 0,
      pendingCents: Number(x.pendingCents) || 0,
      paidCents: Number(x.paidCents) || 0,
      daysClaimed: Number(x.daysClaimed) || 0,
      openPayoutId: x.openPayoutId || null,
      locked: !!x.locked,
      clawbackCount: Number(x.clawbackCount) || 0
    }));
  },
  async walletAddPending(sub, amountCents, now = Date.now()) {
    return strip(await (await backend()).walletAddPending(sub, amountCents, now));
  },
  async walletMaturePending(sub, amountCents, now = Date.now()) {
    return strip(await (await backend()).walletMaturePending(sub, amountCents, now));
  },
  async walletClawbackPending(sub, amountCents, now = Date.now()) {
    return strip(await (await backend()).walletClawbackPending(sub, amountCents, now));
  },
  async walletClawbackAvailable(sub, amountCents, now = Date.now()) {
    return strip(await (await backend()).walletClawbackAvailable(sub, amountCents, now));
  },
  async walletDebitForDays(sub, costCents, days, now = Date.now()) {
    const r = await (await backend()).walletDebitForDays(sub, costCents, days, now);
    return { ...r, wallet: r.wallet ? strip(r.wallet) : await this.getWallet(sub) };
  },
  async walletReservePayout(sub, amountCents, payoutItem, queueSk, idemKey, now = Date.now()) {
    const r = await (await backend()).walletReservePayout(sub, amountCents, payoutItem, queueSk, idemKey, now);
    return { ...r, wallet: r.wallet ? strip(r.wallet) : await this.getWallet(sub), payout: r.payout ? strip(r.payout) : null };
  },
  async walletResolvePayout(payoutId, action, meta, now = Date.now()) {
    const r = await (await backend()).walletResolvePayout(payoutId, action, meta, now);
    return { ...r, wallet: r.wallet ? strip(r.wallet) : null, payout: r.payout ? strip(r.payout) : null };
  },
  async getPayout(payoutId) { return payoutId ? strip(await (await backend()).get(`PAYOUT#${payoutId}`, "META")) : null; },
  async getPayoutByIdemKey(sub, idemKey) {
    if (!sub || !idemKey) return null;
    const ref = await (await backend()).get(`PAYOUT_IDEM#${sub}#${idemKey}`, "META");
    return ref?.payoutId ? this.getPayout(ref.payoutId) : null;
  },
  async listPayoutsByUser(sub, limit = 50) {
    if (!sub) return [];
    const idx = await (await backend()).query(`PAYOUT_USER#${sub}`, limit);
    const list = await Promise.all(idx.map((x) => this.getPayout(x.payoutId)));
    return list.filter(Boolean).sort((a, b) => (b.requestedAt || 0) - (a.requestedAt || 0));
  },
  async listPendingPayouts(limit = 200) {
    const idx = await (await backend()).query("PAYOUTS#PENDING", limit, true);
    const list = await Promise.all(idx.map((x) => this.getPayout(x.payoutId)));
    return list.filter(Boolean);
  },
  async listAllPayouts() {
    return (await (await backend()).scan("PAYOUT#", "META")).map(strip).sort((a, b) => (b.requestedAt || 0) - (a.requestedAt || 0));
  },
  // Comunidade oficial (CONFIG#COMMUNITY|META)
  async getCommunityConfig() {
    const now = Date.now();
    if (communityCache.val && now - communityCache.at < CACHE_TTL_MS) return structuredClone(communityCache.val);
    const raw = strip(await (await backend()).get("CONFIG#COMMUNITY", "META")) || {};
    const val = {
      whatsappUrl: String(raw.whatsappUrl || ""),
      whatsappMembers: String(raw.whatsappMembers || ""),
      telegramUrl: String(raw.telegramUrl || ""),
      supportUrl: String(raw.supportUrl || ""),
      notices: Array.isArray(raw.notices) ? raw.notices : []
    };
    communityCache = { at: now, val };
    return structuredClone(val);
  },
  async putCommunityConfig(cfg) {
    const clean = {
      whatsappUrl: String(cfg?.whatsappUrl || ""),
      whatsappMembers: String(cfg?.whatsappMembers || ""),
      telegramUrl: String(cfg?.telegramUrl || ""),
      supportUrl: String(cfg?.supportUrl || ""),
      notices: Array.isArray(cfg?.notices) ? cfg.notices : [],
      updatedAt: Date.now()
    };
    await (await backend()).put("CONFIG#COMMUNITY", "META", clean);
    communityCache = { at: Date.now(), val: structuredClone(clean) };
    return clean;
  },
  // Notificacoes push (FCM HTTP v1): particao unica PUSHALL + historico PUSHLOG (sem Scan!)
  async putPushToken({ sub, did, fcmToken, dist = "sideload", appVersion = 0, status = "", plan = "", now = Date.now() }) {
    if (!sub || !did || !fcmToken) return;
    const sk = `U#${sub}|D#${did}`;
    await (await backend()).put("PUSHALL", sk, {
      sub,
      did,
      fcmToken: String(fcmToken),
      dist: dist === "play" ? "play" : "sideload",
      appVersion: Number(appVersion) || 0,
      status: String(status || ""),
      plan: String(plan || ""),
      updatedAt: Number(now) || Date.now()
    });
  },
  async deletePushToken(sub, did) {
    if (!sub || !did) return;
    await (await backend()).del("PUSHALL", `U#${sub}|D#${did}`);
  },
  async deletePushTokensForUser(sub) {
    if (!sub) return 0;
    const b = await backend();
    const items = await b.queryAll("PUSHALL", `U#${sub}|`);
    await Promise.all(items.map((it) => b.del("PUSHALL", it.sk)));
    return items.length;
  },
  async listPushTokens() {
    return (await (await backend()).queryAll("PUSHALL")).map(strip);
  },
  async putPushLog(entry) {
    const sentAt = Number(entry?.sentAt || entry?.at) || Date.now();
    const id = String(entry?.id || ("push-" + crypto.randomBytes(6).toString("hex")));
    const seq = String((++pushLogSeq) % 1_000_000).padStart(6, "0");
    const sk = `${String(sentAt).padStart(13, "0")}#${seq}#${id}`;
    const item = { ...entry, id, sentAt };
    await (await backend()).put("PUSHLOG", sk, item);
    return item;
  },
  async listPushLogs(limit = 30) {
    return (await (await backend()).query("PUSHLOG", limit, false)).map(strip);
  },
  // Telemetria agregada de uso diario e prontidao BETA (zero PII, particao por dia USAGE#<YYYY-MM-DD>, TTL 90d)
  async commitUsageDay(sub, version, summary, compact, prior = 0) {
    const item = { ...summary, pk: 'USAGE#' + summary.date, sk: 'U#' + sub, sub,
      revision: prior + 1, ttl: Math.floor(Date.now() / 1000) + 90 * 86400 };
    return (await backend()).commitUsage(sub, version, item, prior, compact);
  },
  async deleteAllUsage(sub) {
    if (!sub) throw new Error("missing usage owner");
    const b = await backend();
    // Inclui registros antigos sem índice reverso e relatórios atrasados.
    const days = await b.scan("USAGE#", "U#" + sub, true);
    for (const day of days) await b.del(day.pk, day.sk);
  },
  async getUsageDay(date, sub) {
    if (!date || !sub) return null;
    return strip(await (await backend()).get(`USAGE#${date}`, `U#${sub}`));
  },
  async putUsageDay(date, sub, summary, ttlDays = 90) {
    if (!date || !sub || !summary) return null;
    const now = Date.now();
    const ttl = Math.floor(now / 1000) + ttlDays * 86400;
    const item = { ...summary, date, sub, updatedAt: Number(summary.updatedAt) || now, ttl };
    await (await backend()).put(`USAGE#${date}`, `U#${sub}`, item);
    return item;
  },
  async listUsageForDay(date) {
    if (!date) return [];
    return (await (await backend()).queryAll(`USAGE#${date}`, "U#")).map(strip);
  },
  async deleteUsageDay(date, sub) {
    if (!date || !sub) return;
    await (await backend()).del(`USAGE#${date}`, `U#${sub}`);
  },
  _backend: backend
};
