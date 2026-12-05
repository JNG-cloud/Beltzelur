package com.jng.beltzelur

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Spot(val id: String, val name: String, val lat: Double, val lon: Double, val alt: Int)

data class Day(
    val date: String,        // "2026-12-05"
    val snowCm: Double?,     // nieve acumulada del día (cm)
    val tMin: Double?,
    val tMax: Double?,
    val precipMm: Double?,
    val prob: Int?,          // % prob. de precipitación
    val freezeMin: Int?      // isoterma 0 °C más baja del día (m)
)

data class Place(val name: String, val detail: String, val lat: Double, val lon: Double, val elev: Int)

object Store {
    private fun p(c: Context) = c.getSharedPreferences("beltzelur", Context.MODE_PRIVATE)

    // Coordenadas y altitudes aproximadas: se pueden cambiar desde la app (pulsación larga)
    val DEFAULTS = listOf(
        Spot("urkiola", "Urkiola (puerto)", 43.1008, -2.6444, 713),
        Spot("gorbeia", "Gorbeia (cima)", 43.0350, -2.7797, 1482),
        Spot("lunada", "Portillo de Lunada", 43.1564, -3.6464, 1316),
        Spot("altocampoo", "Alto Campoo (Brañavieja)", 43.0300, -4.3700, 1650),
        Spot("belagua", "Belagua (Larra-Belagua)", 42.9550, -0.8000, 1450),
        Spot("piedra", "La Piedra de San Martín", 42.9721, -0.7631, 1760)
    )

    fun spots(c: Context): List<Spot> {
        val raw = p(c).getString("spots", null) ?: return DEFAULTS
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Spot(o.getString("id"), o.getString("name"), o.getDouble("lat"), o.getDouble("lon"), o.getInt("alt"))
            }
        } catch (e: Exception) { DEFAULTS }
    }

    fun saveSpots(c: Context, list: List<Spot>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("lat", it.lat).put("lon", it.lon).put("alt", it.alt))
        }
        p(c).edit().putString("spots", a.toString()).apply()
    }

    fun resetSpots(c: Context) = p(c).edit().remove("spots").apply()

    fun model(c: Context): String = p(c).getString("model", "gfs") ?: "gfs"
    fun setModel(c: Context, m: String) = p(c).edit().putString("model", m).apply()

    fun threshold(c: Context): Int = p(c).getInt("threshold", 5)
    fun days(c: Context): Int = p(c).getInt("days", 10)
    fun alertsOn(c: Context): Boolean = p(c).getBoolean("alertsOn", true)
    fun setAlerts(c: Context, threshold: Int, days: Int, on: Boolean) =
        p(c).edit().putInt("threshold", threshold).putInt("days", days).putBoolean("alertsOn", on).apply()

    fun notified(c: Context): MutableSet<String> = HashSet(p(c).getStringSet("notified", emptySet()) ?: emptySet())
    fun setNotified(c: Context, s: Set<String>) = p(c).edit().putStringSet("notified", s).apply()
}

object SnowApi {
    // clave -> (nombre, identificadores de Open-Meteo a probar en orden)
    val MODELS = linkedMapOf(
        "gfs" to Pair("GFS (el de Snow-Forecast)", listOf("gfs_seamless")),
        "ecmwf" to Pair("ECMWF (europeo)", listOf("ecmwf_ifs", "ecmwf_ifs025")),
        "icon" to Pair("ICON (alemán)", listOf("icon_seamless")),
        "best" to Pair("Mejor combinación", listOf("best_match"))
    )

    fun label(key: String) = MODELS[key]?.first ?: key

    fun fetch(spot: Spot, modelKey: String): List<Day> {
        val ids = MODELS[modelKey]?.second ?: listOf("gfs_seamless")
        var last: Exception? = null
        for (id in ids) {
            // Primero con todo; si el modelo no admite alguna variable, versión reducida
            for (full in listOf(true, false)) {
                try {
                    return parse(get(url(spot, id, full)))
                } catch (e: Exception) {
                    last = e
                }
            }
        }
        throw last ?: Exception("Sin datos")
    }

    private fun url(s: Spot, model: String, full: Boolean): String {
        val daily = if (full)
            "snowfall_sum,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max"
        else "snowfall_sum,temperature_2m_max,temperature_2m_min,precipitation_sum"
        var u = "https://api.open-meteo.com/v1/forecast?latitude=${s.lat}&longitude=${s.lon}" +
                "&elevation=${s.alt}&daily=$daily&models=$model&forecast_days=16&timezone=Europe%2FMadrid"
        if (full) u += "&hourly=freezing_level_height"
        return u
    }

    private fun get(u: String): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 25000
        try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val reason = try { JSONObject(body).optString("reason") } catch (e: Exception) { "" }
                throw Exception("Error $code ${reason}".trim())
            }
            return body
        } finally {
            c.disconnect()
        }
    }

    private fun num(a: JSONArray?, i: Int): Double? =
        if (a == null || i >= a.length() || a.isNull(i)) null else a.optDouble(i).takeIf { !it.isNaN() }

    private fun parse(body: String): List<Day> {
        val o = JSONObject(body)
        val d = o.getJSONObject("daily")
        val time = d.getJSONArray("time")
        val snow = d.optJSONArray("snowfall_sum")
        val tmax = d.optJSONArray("temperature_2m_max")
        val tmin = d.optJSONArray("temperature_2m_min")
        val prec = d.optJSONArray("precipitation_sum")
        val prob = d.optJSONArray("precipitation_probability_max")

        // Isoterma 0 °C: mínimo de cada día a partir de los datos horarios
        val freeze = HashMap<String, Int>()
        o.optJSONObject("hourly")?.let { h ->
            val ht = h.optJSONArray("time")
            val fz = h.optJSONArray("freezing_level_height")
            if (ht != null && fz != null) {
                for (i in 0 until ht.length()) {
                    val v = num(fz, i) ?: continue
                    val day = ht.getString(i).take(10)
                    val m = v.toInt()
                    val cur = freeze[day]
                    if (cur == null || m < cur) freeze[day] = m
                }
            }
        }

        val out = ArrayList<Day>()
        for (i in 0 until time.length()) {
            val date = time.getString(i)
            val s = num(snow, i)
            val mx = num(tmax, i)
            // Los últimos días de algunos modelos vienen vacíos: se omiten
            if (s == null && mx == null) continue
            out.add(Day(date, s, num(tmin, i), mx, num(prec, i), num(prob, i)?.toInt(), freeze[date]))
        }
        if (out.isEmpty()) throw Exception("El modelo no devolvió datos")
        return out
    }

    fun search(q: String): List<Place> {
        val u = "https://geocoding-api.open-meteo.com/v1/search?name=" +
                URLEncoder.encode(q, "UTF-8") + "&count=10&language=es&format=json"
        val a = JSONObject(get(u)).optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).map {
            val r = a.getJSONObject(it)
            val detail = listOf(r.optString("admin2"), r.optString("admin1"), r.optString("country"))
                .filter { s -> s.isNotBlank() }.distinct().joinToString(", ")
            Place(r.getString("name"), detail, r.getDouble("latitude"), r.getDouble("longitude"),
                r.optDouble("elevation", 0.0).let { e -> if (e.isNaN()) 0 else e.toInt() })
        }
    }
}
