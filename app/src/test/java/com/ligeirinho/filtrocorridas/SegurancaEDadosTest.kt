package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.account.LicenseVerifier
import com.ligeirinho.filtrocorridas.account.ServerConfig
import com.ligeirinho.filtrocorridas.ui.HelpCatalog
import com.ligeirinho.filtrocorridas.util.AppLog
import com.ligeirinho.filtrocorridas.util.JsonLists
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** Licenca com as duas chaves (antiga e KMS), leitura das listas salvas e privacidade do registro. */
class SegurancaEDadosTest {

    private val now = 1_795_000_000_000L
    private val device = "d0123456789abcdef0123456789abcdef"

    private fun keyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** Mesmo formato do servidor: corpo base64url + assinatura ECDSA P-256 (DER) em base64url. */
    private fun token(kp: KeyPair, claims: Map<String, Any?>): String {
        val body = Base64.getUrlEncoder().withoutPadding().encodeToString(JSONObject(claims).toString().toByteArray())
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(kp.private)
            update(body.toByteArray())
            sign()
        }
        return body + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sig)
    }

    private fun claims(vararg extra: Pair<String, Any?>): Map<String, Any?> = mapOf(
        "typ" to "lic", "sub" to "u1", "did" to device, "st" to "active", "plan" to "mensal",
        "until" to now + 30L * 86_400_000L, "iat" to now - 60_000L, "exp" to now + 3_600_000L
    ) + extra

    @Test
    fun licencaValeComQualquerDasDuasChaves() {
        val antiga = keyPair()
        val kms = keyPair()
        val chaves = listOf(antiga.public, kms.public)
        val a = LicenseVerifier.verifyWith(chaves, token(antiga, claims()), device, now)
        val b = LicenseVerifier.verifyWith(chaves, token(kms, claims()), device, now)
        assertNotNull("assinada com a chave antiga", a)
        assertNotNull("assinada pelo KMS", b)
        assertEquals("active", b!!.status)
        assertEquals("mensal", b.plan)
    }

    @Test
    fun licencaDeOutraChaveOuAlteradaNaoVale() {
        val chaves = listOf(keyPair().public, keyPair().public)
        assertNull("chave desconhecida", LicenseVerifier.verifyWith(chaves, token(keyPair(), claims()), device, now))
        val boa = keyPair()
        val t = token(boa, claims())
        val corpoTrocado = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(JSONObject(claims("st" to "active", "plan" to "vitalicio")).toString().toByteArray()) + "." + t.substringAfter('.')
        assertNull("corpo alterado depois de assinado", LicenseVerifier.verifyWith(listOf(boa.public), corpoTrocado, device, now))
        assertNull("lixo", LicenseVerifier.verifyWith(listOf(boa.public), "abc.def", device, now))
        assertNull("vazio", LicenseVerifier.verifyWith(listOf(boa.public), "", device, now))
    }

    @Test
    fun licencaVencidaDeOutroCelularBloqueadaOuComRelogioAtrasadoNaoVale() {
        val kp = keyPair()
        val k = listOf(kp.public)
        assertNull("vencida", LicenseVerifier.verifyWith(k, token(kp, claims("exp" to now - 1)), device, now))
        assertNull("outro celular", LicenseVerifier.verifyWith(k, token(kp, claims("did" to "outro")), device, now))
        assertNull("bloqueada", LicenseVerifier.verifyWith(k, token(kp, claims("st" to "blocked")), device, now))
        assertNull("nao e licenca", LicenseVerifier.verifyWith(k, token(kp, claims("typ" to "ses")), device, now))
        assertNull("relogio atrasado 1 h", LicenseVerifier.verifyWith(k, token(kp, claims("iat" to now + 3_600_000L)), device, now))
        assertNotNull("teste gratis vale", LicenseVerifier.verifyWith(k, token(kp, claims("st" to "trial")), device, now))
    }

    @Test
    fun chavesDoAppCarregam() {
        // Uma letra errada na chave embutida faria TODA licenca ser recusada: o teste pega isso antes
        val antiga = LicenseVerifier.publicKeyOf(ServerConfig.LICENSE_PUBLIC_KEY)
        val kms = LicenseVerifier.publicKeyOf(ServerConfig.LICENSE_PUBLIC_KEY_KMS)
        assertEquals("EC", antiga.algorithm)
        assertEquals("EC", kms.algorithm)
        assertFalse("as duas chaves sao diferentes", antiga.encoded.contentEquals(kms.encoded))
    }

    @Test
    fun listaComItemEstragadoPerdeSoAquele() {
        val raw = """[{"id":1,"name":"Zona 1"}, 42, {"name":"sem id"}, {"id":3,"name":"Zona 3"}]"""
        val r = JsonLists.parse(raw) { o, _ -> o.getLong("id") to o.getString("name") }
        assertEquals(listOf(1L to "Zona 1", 3L to "Zona 3"), r.items)
        assertEquals("o 42 e o item sem id", 2, r.badItems)
        assertNull(r.unreadable)
    }

    @Test
    fun textoIlegivelAvisaEListaVaziaNaoEErro() {
        val ruim = JsonLists.parse("""[{"id":1}, {"id":2""") { o, _ -> o.getLong("id") }
        assertTrue(ruim.items.isEmpty())
        assertNotNull("texto cortado: quem chama guarda uma copia", ruim.unreadable)
        val vazio = JsonLists.parse("") { o, _ -> o.getLong("id") }
        assertTrue(vazio.items.isEmpty())
        assertNull(vazio.unreadable)
        assertEquals(0, JsonLists.parse(null) { o, _ -> o }.badItems)
    }

    @Test
    fun registroDeFalhaNaoLevaAMensagemDoErro() {
        val e = IllegalStateException("Rua das Flores 123, Duque de Caxias")
        val b = AppLog.brief(e)
        assertTrue(b, b.startsWith("IllegalStateException"))
        assertFalse("endereco nunca vai para o registro", b.contains("Flores"))
        assertTrue("diz onde aconteceu no nosso codigo", b.contains("com.ligeirinho."))
    }

    @Test
    fun titulosDeAjudaApontamParaTextosQueExistem() {
        assertTrue(HelpCatalog.headingTitles.isNotEmpty())
        for ((key, id) in HelpCatalog.headingTitles) {
            assertTrue("$key tem ajuda", HelpCatalog.items.containsKey(key))
            assertTrue("$key tem texto", id != 0)
        }
    }
}
