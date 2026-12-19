// Segredos no Parameter Store (SecureString, criptografados com a chave da AWS), lidos por
// "partida" da Lambda com TTL de 30 min e guardados em process.env. Se um parametro nao existir
// ou a leitura falhar, fica a variavel de ambiente antiga: a troca nao derruba o servidor.

const PREFIX = process.env.SECRETS_PREFIX || "/ligeirinho/";
const SECRETS_TTL_MS = 30 * 60_000;

/** Variavel de ambiente -> nome do parametro (sem o prefixo). */
export const SECRET_PARAMS = {
  SIGNING_PRIVATE_KEY_B64: "signing_private_key_b64",
  ADMIN_TOKEN: "admin_token",
  AWS_ROUTES_KEY: "aws_routes_key",
  ADMIN_EMAILS: "admin_emails",
  ADMIN_DEVICES: "admin_devices",
  RTDN_SECRET: "rtdn_secret",
  GOOGLE_SA_JSON_B64: "google_sa_json_b64",
  FCM_SA_JSON_B64: "fcm_sa_json_b64",
  MERCADOPAGO_ACCESS_TOKEN: "mercadopago_access_token",
  MERCADOPAGO_WEBHOOK_SECRET: "mercadopago_webhook_secret",
  GEMINI_API_KEY: "gemini_api_key"
};

let loading = null;
let loadedAt = 0;

/**
 * Carrega os segredos (com renovacao periodica a cada 30 min). Devolve quantos vieram do Parameter Store.
 * Se a leitura falhar (rede, limite da AWS), esquece a tentativa: o proximo pedido tenta de novo.
 */
export function loadSecrets(env = process.env) {
  const now = Date.now();
  if (!loading || (loadedAt > 0 && now - loadedAt > SECRETS_TTL_MS)) {
    loading = fetchSecrets(env).then((n) => {
      loadedAt = Date.now();
      return n;
    }).catch((e) => {
      console.error(`segredos: falha ao ler o Parameter Store (${e?.name || "erro"}); tenta de novo no proximo pedido`);
      loading = null;
      return 0;
    });
  }
  return loading;
}

async function fetchSecrets(env) {
  if (env.SECRETS_FROM_SSM === "0" || !env.AWS_LAMBDA_FUNCTION_NAME) return 0; // testes e uso local
  const { SSMClient, GetParametersCommand } = await import("@aws-sdk/client-ssm");
  const client = new SSMClient({});
  const names = Object.values(SECRET_PARAMS).map((n) => PREFIX + n);
  let n = 0;
  // SSM GetParameters aceita no maximo 10 nomes por chamada
  for (let i = 0; i < names.length; i += 10) {
    const out = await client.send(new GetParametersCommand({ Names: names.slice(i, i + 10), WithDecryption: true }));
    for (const p of out.Parameters || []) {
      const envName = Object.keys(SECRET_PARAMS).find((k) => PREFIX + SECRET_PARAMS[k] === p.Name);
      if (envName && p.Value) {
        env[envName] = p.Value;
        n++;
      }
    }
  }
  console.log(`segredos: ${n} do Parameter Store`);
  return n;
}

/** So para testes: esquece o que foi carregado. */
export function resetSecretsForTest() { loading = null; loadedAt = 0; }
