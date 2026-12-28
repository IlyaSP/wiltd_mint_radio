package com.example.radioplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object StationStore {
    private const val PREFS = "radio_prefs"
    private const val KEY = "stations"

    fun load(context: Context): MutableList<Station> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val json = prefs.getString(KEY, null) ?: return defaultStations()
        return try {
            val array = JSONArray(json)
            val list = mutableListOf<Station>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val name = obj.getString("name")
                var metaUrl = obj.optString("metaUrl", null)
                if (metaUrl == "null") metaUrl = null
                // Если это «Дикая Мята» без metaUrl — подставляем адрес API
                if (name == "Дикая Мята" && metaUrl == null) {
                    metaUrl = "https://meta.hostingradio.ru/microit/dikayamyata/native/current.json"
                }
                list.add(Station(
                    name,
                    obj.getString("url"),
                    obj.getInt("logo"),
                    metaUrl
                ))
            }
            if (list.isEmpty()) defaultStations() else list
        } catch (e: Exception) {
            defaultStations()
        }
    }

    fun save(context: Context, stations: List<Station>) {
        val array = JSONArray()
        for (s in stations) {
            array.put(JSONObject().apply {
                put("name", s.name)
                put("url", s.url)
                put("logo", s.logoResId)
                put("metaUrl", s.metaUrl)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, array.toString()).apply()
    }

    private fun defaultStations(): MutableList<Station> = mutableListOf(
        Station(
            name = "Дикая Мята",
            url = "http://87.244.47.90:8000/Mint",
            logoResId = R.drawable.logo_dikaya_myata,
            metaUrl = "https://meta.hostingradio.ru/microit/dikayamyata/native/current.json"
        )
    )
}