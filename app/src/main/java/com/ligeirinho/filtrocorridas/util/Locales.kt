package com.ligeirinho.filtrocorridas.util

import java.util.Locale

/**
 * Portugues do Brasil, criado do jeito atual. O construtor Locale("pt", "BR") ficou obsoleto no Java 19+.
 * Usado em datas, valores em reais e no Geocoder.
 */
val PT_BR: Locale = Locale.forLanguageTag("pt-BR")
