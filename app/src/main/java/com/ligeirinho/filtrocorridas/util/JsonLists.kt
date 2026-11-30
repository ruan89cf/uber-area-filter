package com.ligeirinho.filtrocorridas.util

import org.json.JSONArray
import org.json.JSONObject

/**
 * Le uma lista salva em JSON item por item: um item estragado e pulado em vez de zerar a lista toda.
 * Quem chama decide o que fazer com o resultado (registrar, guardar copia do texto ilegivel).
 */
object JsonLists {
    /**
     * [items]: os itens lidos. [badItems]: quantos foram pulados. [unreadable]: o erro quando o texto
     * inteiro nao e uma lista JSON (ai [items] vem vazio e convem guardar uma copia antes de sobrescrever).
     */
    class Parsed<T>(val items: List<T>, val badItems: Int, val unreadable: Exception?)

    inline fun <T : Any> parse(raw: String?, item: (JSONObject, Int) -> T?): Parsed<T> {
        if (raw.isNullOrBlank()) return Parsed(emptyList(), 0, null)
        val arr = try {
            JSONArray(raw)
        } catch (e: Exception) {
            return Parsed(emptyList(), 0, e)
        }
        val out = ArrayList<T>(arr.length())
        var bad = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
            if (obj == null) {
                bad++
                continue
            }
            try {
                item(obj, i)?.let { out.add(it) }
            } catch (_: Exception) {
                bad++
            }
        }
        return Parsed(out, bad, null)
    }
}
