package com.example.radioplayer

data class Station(
    val name: String,
    val url: String,
    val logoResId: Int,
    val metaUrl: String? = null // Адрес JSON с метаданными (если есть)
)