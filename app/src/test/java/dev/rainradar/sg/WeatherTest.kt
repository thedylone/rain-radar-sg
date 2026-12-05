package dev.rainradar.sg

import dev.rainradar.sg.Weather.Sky
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class WeatherTest {
    private fun sgt(h: Int, m: Int) = ZonedDateTime.of(2026, 12, 5, h, m, 0, 0, Radar.SGT)
    private fun area(text: String, lat: Double = 1.35, lon: Double = 103.8) = Weather.Area("X", lat, lon, text)

    // --- forecast wording ------------------------------------------------------------------

    @Test
    fun classifiesNeaForecastWording() {
        assertEquals(Sky.FAIR, Weather.classify("Fair"))
        assertEquals(Sky.FAIR, Weather.classify("Fair (Day)"))
        assertEquals(Sky.FAIR, Weather.classify("Fair (Night)"))
        assertEquals(Sky.FAIR, Weather.classify("Fair & Warm"))
        assertEquals(Sky.FAIR, Weather.classify("Partly Cloudy (Day)"))
        assertEquals(Sky.FAIR, Weather.classify("Partly Cloudy (Night)"))
        assertEquals(Sky.FAIR, Weather.classify("Windy"))
        assertEquals(Sky.CLOUDY, Weather.classify("Cloudy"))
        assertEquals(Sky.CLOUDY, Weather.classify("Overcast"))
        assertEquals(Sky.RAIN, Weather.classify("Light Rain"))
        assertEquals(Sky.RAIN, Weather.classify("Showers"))
        assertEquals(Sky.RAIN, Weather.classify("Light Showers"))
        assertEquals(Sky.RAIN, Weather.classify("Passing Showers"))
        assertEquals(Sky.RAIN, Weather.classify("Moderate Rain"))
        assertEquals(Sky.STORM, Weather.classify("Thundery Showers"))
        assertEquals(Sky.STORM, Weather.classify("Heavy Thundery Showers with Gusty Winds"))
        assertEquals(Sky.HAZE, Weather.classify("Hazy"))
        assertEquals(Sky.HAZE, Weather.classify("Slightly Hazy"))
        assertEquals(Sky.HAZE, Weather.classify("Mist"))
    }

    @Test
    fun unknownWordingCountsAsCloudy() {
        assertEquals(Sky.CLOUDY, Weather.classify("Something new"))
    }

    @Test
    fun labelDropsDayNightSuffix() {
        assertEquals("Partly Cloudy", Weather.label("Partly Cloudy (Night)"))
        assertEquals("Fair", Weather.label("Fair (Day)"))
        assertEquals("Thundery Showers", Weather.label("Thundery Showers"))
    }

    // --- parsing ---------------------------------------------------------------------------

    private val sample = """
        {"code":0,"errorMsg":"","data":{
          "area_metadata":[
            {"name":"Ang Mo Kio","label_location":{"latitude":1.375,"longitude":103.839}},
            {"name":"Bedok","label_location":{"latitude":1.321,"longitude":103.924}},
            {"name":"Jurong West","label_location":{"latitude":1.34039,"longitude":103.705}}
          ],
          "items":[{
            "update_timestamp":"2026-12-05T11:38:00+08:00",
            "timestamp":"2026-12-05T11:30:00+08:00",
            "valid_period":{"start":"2026-12-05T11:30:00+08:00","end":"2026-12-05T13:30:00+08:00","text":"11.30 am to 1.30 pm"},
            "forecasts":[
              {"area":"Ang Mo Kio","forecast":"Partly Cloudy (Day)"},
              {"area":"Bedok","forecast":"Thundery Showers"},
              {"area":"Jurong West","forecast":"Light Rain"}
            ]
          }]
        }}
    """.trimIndent()

    @Test
    fun parsesAreasWithPositions() {
        val fc = Weather.parse(sample)!!
        assertEquals(3, fc.areas.size)
        assertEquals(Weather.Area("Bedok", 1.321, 103.924, "Thundery Showers"), fc.areas[1])
        assertEquals("11.30 am to 1.30 pm", fc.period)
    }

    @Test
    fun parseKeepsAreasWithoutMetadata() {
        val json = """{"data":{"items":[{"forecasts":[{"area":"Nowhere","forecast":"Fair"}]}]}}"""
        val a = Weather.parse(json)!!.areas.single()
        assertEquals("Nowhere", a.name)
        assertTrue(a.lat.isNaN())
    }

    @Test
    fun parseRejectsEmptyOrBrokenResponses() {
        assertNull(Weather.parse("""{"code":0,"data":{"items":[]}}"""))
        assertNull(Weather.parse("""{"code":0,"data":{"items":[{"forecasts":[]}]}}"""))
        assertNull(Weather.parse("""{"code":4,"errorMsg":"rate limited"}"""))
        assertNull(Weather.parse("<html>busy</html>"))
    }

    // --- picking an area -------------------------------------------------------------------

    @Test
    fun nearestPicksTheClosestArea() {
        val areas = Weather.parse(sample)!!.areas
        assertEquals("Bedok", Weather.nearest(areas, 1.33, 103.93)?.name) // Bedok Reservoir-ish
        assertEquals("Jurong West", Weather.nearest(areas, 1.34, 103.70)?.name)
        assertEquals("Ang Mo Kio", Weather.nearest(areas, 1.37, 103.85)?.name)
    }

    @Test
    fun nearestIgnoresAreasWithoutPosition() {
        val areas = listOf(Weather.Area("Lost", Double.NaN, Double.NaN, "Fair"), area("Cloudy"))
        assertEquals("Cloudy", Weather.nearest(areas, 1.35, 103.8)?.text)
        assertNull(Weather.nearest(emptyList(), 1.35, 103.8))
    }

    @Test
    fun overallIsTheCommonestSky() {
        assertEquals(Sky.FAIR, Weather.overall(listOf(area("Fair"), area("Partly Cloudy (Day)"), area("Cloudy"))))
        assertEquals(Sky.CLOUDY, Weather.overall(listOf(area("Cloudy"), area("Overcast"), area("Fair"))))
        assertNull(Weather.overall(emptyList()))
    }

    @Test
    fun overallTurnsWetOnceAQuarterOfAreasExpectRain() {
        val dry = List(6) { area("Fair") }
        assertEquals(Sky.FAIR, Weather.overall(dry + area("Showers")))
        assertEquals(Sky.RAIN, Weather.overall(dry + List(2) { area("Showers") }))
        assertEquals(Sky.STORM, Weather.overall(dry + area("Showers") + area("Thundery Showers")))
    }

    // --- radar + forecast ------------------------------------------------------------------

    @Test
    fun rainOnTheRadarWins() {
        assertEquals(Sky.RAIN, Weather.decide(Sky.FAIR, raining = true))
        assertEquals(Sky.RAIN, Weather.decide(null, raining = true))
        assertEquals(Sky.STORM, Weather.decide(Sky.STORM, raining = true))
    }

    @Test
    fun forecastRainWithADryRadarShowsCloudy() {
        assertEquals(Sky.CLOUDY, Weather.decide(Sky.RAIN, raining = false))
        assertEquals(Sky.CLOUDY, Weather.decide(Sky.STORM, raining = false))
    }

    @Test
    fun forecastIsUsedWhenRadarAgreesOrIsMissing() {
        assertEquals(Sky.HAZE, Weather.decide(Sky.HAZE, raining = false))
        assertEquals(Sky.STORM, Weather.decide(Sky.STORM, raining = null))
        assertEquals(Sky.FAIR, Weather.decide(null, raining = null))
        assertEquals(Sky.FAIR, Weather.decide(null, raining = false))
    }

    @Test
    fun rainCoverCountsOpaquePixels() {
        val clear = 0x00000000
        val rain = 0x8000FF00.toInt()
        // 4x2 frame, left half raining
        val px = intArrayOf(rain, rain, clear, clear, rain, rain, clear, clear)
        assertEquals(0.5f, Weather.rainCover(px, 4, 2), 1e-6f)
        // circle around the left half only
        assertEquals(1f, Weather.rainCover(px, 4, 2, 1f, 1f, 1f), 1e-6f)
        // circle around the right half only
        assertEquals(0f, Weather.rainCover(px, 4, 2, 3f, 1f, 1f), 1e-6f)
    }

    @Test
    fun rainCoverIgnoresNearlyTransparentPixels() {
        assertEquals(0f, Weather.rainCover(intArrayOf(0x10FFFFFF), 1, 1), 0f)
        assertEquals(0f, Weather.rainCover(IntArray(0), 0, 0), 0f)
    }

    // --- time of day -----------------------------------------------------------------------

    @Test
    fun nightIsBetweenSunsetAndSunriseInSingapore() {
        assertTrue(Weather.isNight(sgt(5, 30)))
        assertTrue(Weather.isNight(sgt(6, 59)))
        assertFalse(Weather.isNight(sgt(7, 0)))
        assertFalse(Weather.isNight(sgt(13, 0)))
        assertFalse(Weather.isNight(sgt(19, 9)))
        assertTrue(Weather.isNight(sgt(19, 10)))
        assertTrue(Weather.isNight(sgt(23, 59)))
    }

    @Test
    fun nightUsesSingaporeTimeWhateverTheZone() {
        // 12:00 UTC is 20:00 in Singapore.
        assertTrue(Weather.isNight(ZonedDateTime.of(2026, 12, 5, 12, 0, 0, 0, ZoneOffset.UTC)))
        // 01:00 UTC is 09:00 in Singapore.
        assertFalse(Weather.isNight(ZonedDateTime.of(2026, 12, 5, 1, 0, 0, 0, ZoneOffset.UTC)))
    }

    // --- colours ---------------------------------------------------------------------------

    @Test
    fun everyMoodHasAnOpaquePalette() {
        for (sky in Sky.values()) for (night in listOf(false, true)) {
            val p = Weather.palette(sky, night)
            assertNotNull(p)
            for (c in listOf(p.top, p.bottom, p.accent)) assertEquals("$sky night=$night", 0xFF, c ushr 24)
        }
    }

    @Test
    fun nightSkiesAreDarkerThanDaySkies() {
        fun lum(c: Int) = 0.2126 * ((c shr 16) and 0xFF) + 0.7152 * ((c shr 8) and 0xFF) + 0.0722 * (c and 0xFF)
        for (sky in Sky.values()) {
            val day = Weather.palette(sky, false)
            val night = Weather.palette(sky, true)
            assertTrue("$sky top", lum(night.top) < lum(day.top))
            assertTrue("$sky bottom", lum(night.bottom) < lum(day.bottom))
        }
    }

    @Test
    fun skiesLookDifferent() {
        val tops = Sky.values().map { Weather.palette(it, false).top }
        assertEquals(tops.size, tops.toSet().size)
        assertNotEquals(Weather.palette(Sky.FAIR, false), Weather.palette(Sky.FAIR, true))
    }

    @Test
    fun blendMixesChannels() {
        assertEquals(0xFF000000.toInt(), Weather.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0f))
        assertEquals(0xFFFFFFFF.toInt(), Weather.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 1f))
        assertEquals(0xFF808080.toInt(), Weather.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.5f))
    }
}
