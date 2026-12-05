package dev.rainradar.sg

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Picks the app's look from the actual weather: NEA's 2-hour area forecast (data.gov.sg)
 * plus what the latest radar frame shows around you right now.
 *
 * Everything here is plain Kotlin (no Android objects), so it runs in JVM unit tests.
 */
object Weather {
    enum class Sky { FAIR, CLOUDY, RAIN, STORM, HAZE }

    /** One forecast area: its name, label position and NEA's text, e.g. "Thundery Showers". */
    data class Area(val name: String, val lat: Double, val lon: Double, val text: String)

    data class Forecast(val areas: List<Area>, val period: String?)

    /** What the screen shows: the sky to draw, whether it's night, and the forecast it came from. */
    data class Mood(val sky: Sky, val night: Boolean, val area: Area?, val period: String?)

    /** Colours for a mood. [top]/[bottom] are the sky gradient, [accent] tints controls. */
    data class Palette(val top: Int, val bottom: Int, val accent: Int)

    private const val URL_2H = "https://api-open.data.gov.sg/v2/real-time/api/two-hr-forecast"

    // --- forecast --------------------------------------------------------------------------

    /** Fetches the current 2-hour forecast; null on a bad response, throws on network failure. */
    @Throws(IOException::class)
    fun fetch(): Forecast? {
        val c = URL(URL_2H).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "RainRadarSG-Android/1.0")
        try {
            if (c.responseCode != 200) return null
            return parse(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } finally {
            c.disconnect()
        }
    }

    /** Parses data.gov.sg's v2 two-hr-forecast JSON. Returns null if it has no forecasts. */
    fun parse(json: String): Forecast? {
        val data = runCatching { JSONObject(json).getJSONObject("data") }.getOrNull() ?: return null
        val items = data.optJSONArray("items") ?: return null
        if (items.length() == 0) return null
        val item = items.getJSONObject(items.length() - 1)
        val forecasts = item.optJSONArray("forecasts") ?: return null

        val where = HashMap<String, Pair<Double, Double>>()
        data.optJSONArray("area_metadata")?.let { meta ->
            for (i in 0 until meta.length()) {
                val m = meta.getJSONObject(i)
                val loc = m.optJSONObject("label_location") ?: continue
                where[m.getString("name")] = loc.getDouble("latitude") to loc.getDouble("longitude")
            }
        }
        val areas = (0 until forecasts.length()).mapNotNull { i ->
            val f = forecasts.getJSONObject(i)
            val name = f.optString("area").ifEmpty { return@mapNotNull null }
            val text = f.optString("forecast").ifEmpty { return@mapNotNull null }
            val (lat, lon) = where[name] ?: (Double.NaN to Double.NaN)
            Area(name, lat, lon, text)
        }
        if (areas.isEmpty()) return null
        val period = item.optJSONObject("valid_period")?.optString("text")?.takeIf { it.isNotBlank() }
        return Forecast(areas, period)
    }

    /** NEA's forecast wording to a sky. Unknown wording counts as cloudy. */
    fun classify(text: String): Sky {
        val t = text.lowercase(Locale.ENGLISH)
        return when {
            "thunder" in t -> Sky.STORM
            "rain" in t || "shower" in t || "drizzle" in t -> Sky.RAIN
            "haz" in t || "mist" in t || "fog" in t || "smoke" in t -> Sky.HAZE
            "overcast" in t || t.trim() == "cloudy" || t.startsWith("cloudy") -> Sky.CLOUDY
            "fair" in t || "partly cloudy" in t || "sunny" in t || "windy" in t || "clear" in t -> Sky.FAIR
            else -> Sky.CLOUDY
        }
    }

    /** "Partly Cloudy (Night)" -> "Partly Cloudy". */
    fun label(text: String): String = text.replace(Regex("\\s*\\((day|night)\\)\\s*$", RegexOption.IGNORE_CASE), "").trim()

    /** The area whose label is closest to [lat]/[lon], ignoring areas with no known position. */
    fun nearest(areas: List<Area>, lat: Double, lon: Double): Area? {
        val k = cos(Math.toRadians(lat)) // shrink longitude degrees to match latitude degrees
        return areas.filter { !it.lat.isNaN() }.minByOrNull { hypot(it.lat - lat, (it.lon - lon) * k) }
    }

    /**
     * The sky for the whole island: the most common one, with ties going to the wetter sky.
     * Rain counts once at least a quarter of the areas expect it, since showers rarely cover all.
     */
    fun overall(areas: List<Area>): Sky? {
        if (areas.isEmpty()) return null
        val skies = areas.map { classify(it.text) }
        val wet = skies.count { it == Sky.RAIN || it == Sky.STORM }
        if (wet * 4 >= skies.size) return if (skies.count { it == Sky.STORM } * 2 >= wet) Sky.STORM else Sky.RAIN
        return skies.groupingBy { it }.eachCount().entries
            .maxWithOrNull(compareBy<Map.Entry<Sky, Int>> { it.value }.thenBy { it.key.ordinal })?.key
    }

    // --- time of day -----------------------------------------------------------------------

    // Singapore is near the equator: sunrise ~6:45-7:15 and sunset ~18:55-19:20 all year.
    private val SUNRISE: LocalTime = LocalTime.of(7, 0)
    private val SUNSET: LocalTime = LocalTime.of(19, 10)

    fun isNight(t: ZonedDateTime): Boolean {
        val local = t.withZoneSameInstant(Radar.SGT).toLocalTime()
        return local.isBefore(SUNRISE) || !local.isBefore(SUNSET)
    }

    // --- radar -----------------------------------------------------------------------------

    /**
     * Share (0..1) of radar pixels with rain inside a circle of [radius] pixels around ([cx], [cy]),
     * or across the whole frame when [cx] is null. [pixels] are ARGB, row by row, [w] wide; NEA's
     * frames are transparent where there's no rain.
     */
    fun rainCover(pixels: IntArray, w: Int, h: Int, cx: Float? = null, cy: Float? = null, radius: Float = 0f): Float {
        var rain = 0
        var all = 0
        val r2 = radius * radius
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (cx != null && cy != null) {
                    val dx = x + 0.5f - cx
                    val dy = y + 0.5f - cy
                    if (dx * dx + dy * dy > r2) continue
                }
                all++
                if ((pixels[y * w + x] ushr 24) > 16) rain++
            }
        }
        return if (all == 0) 0f else rain.toFloat() / all
    }

    /** Radar cover above which we call it raining: near you, or anywhere on the map. */
    const val RAIN_NEAR = 0.15f
    const val RAIN_ANYWHERE = 0.08f

    /**
     * Combines the forecast sky with the radar. Rain on the radar now wins (as a storm when
     * thunder is forecast); a forecast of rain with a dry radar shows as cloudy until it arrives.
     * With neither, it's a fair day or night.
     */
    fun decide(forecast: Sky?, raining: Boolean?): Sky = when {
        raining == true -> if (forecast == Sky.STORM) Sky.STORM else Sky.RAIN
        raining == false && (forecast == Sky.RAIN || forecast == Sky.STORM) -> Sky.CLOUDY
        forecast != null -> forecast
        else -> Sky.FAIR
    }

    // --- colours ---------------------------------------------------------------------------

    private const val NIGHT_INK = 0xFF0B1026.toInt()

    fun palette(sky: Sky, night: Boolean): Palette {
        if (sky == Sky.FAIR && night) return Palette(0xFF0B1026.toInt(), 0xFF2E3466.toInt(), 0xFF8C9EFF.toInt())
        val day = when (sky) {
            Sky.FAIR -> Palette(0xFF1E78D8.toInt(), 0xFF7CC4F5.toInt(), 0xFFF59E0B.toInt())
            Sky.CLOUDY -> Palette(0xFF4F6176.toInt(), 0xFF93A4B8.toInt(), 0xFF4A7BA7.toInt())
            Sky.RAIN -> Palette(0xFF183A5E.toInt(), 0xFF4D7499.toInt(), 0xFF2F80ED.toInt())
            Sky.STORM -> Palette(0xFF1C1733.toInt(), 0xFF443E6B.toInt(), 0xFF8B5CF6.toInt())
            Sky.HAZE -> Palette(0xFF7A6A55.toInt(), 0xFFC2AD8C.toInt(), 0xFFB7791F.toInt())
        }
        if (!night) return day
        return day.copy(top = blend(day.top, NIGHT_INK, 0.55f), bottom = blend(day.bottom, NIGHT_INK, 0.5f))
    }

    /** Mixes opaque colour [a] toward [b] by [t] (0 = a, 1 = b). */
    fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val x = (a shr shift) and 0xFF
            val y = (b shr shift) and 0xFF
            return (x + (y - x) * t + 0.5f).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
