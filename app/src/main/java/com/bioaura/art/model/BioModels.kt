package com.bioaura.art.model

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class SoundAtmosphere(val displayName: String, val subtitle: String) {
    CATHEDRAL("Cattedrale", "Pad caldo, riverbero profondo, archi organici"),
    ABYSS("Abisso", "Sub-armoniche profonde, respiro oceanico, toni scuri"),
    CRYSTAL("Cristallo", "Armoniche vitree, shimmer binaurale luminoso"),
    CHOIR("Coro", "Formanti vocali eteree, risonanza avvolgente")
}

data class HarmonicSignature(
    val noteName: String,
    val chordLabel: String,
    val rootHz: Float
)

object HarmonicScale {
    val SIGNATURES = listOf(
        HarmonicSignature("D3",  "Dmaj9 · Aperto",     146.83f),
        HarmonicSignature("E3",  "Em11 · Sospeso",     164.81f),
        HarmonicSignature("F#3", "F#m9 · Intimo",      185.00f),
        HarmonicSignature("G#3", "D Lydian · Luce",    207.65f),
        HarmonicSignature("A3",  "Aadd9 · Ampio",      220.00f),
        HarmonicSignature("B3",  "Bm9 · Profondo",     246.94f),
        HarmonicSignature("C#4", "C#m7 · Etereo",      277.18f)
    )

    fun fromNormalized(norm: Float): HarmonicSignature {
        val clamped = norm.coerceIn(0f, 0.999f)
        val idx = (clamped * SIGNATURES.size).toInt().coerceIn(0, SIGNATURES.lastIndex)
        return SIGNATURES[idx]
    }
}

data class BioTelemetry(
    val isConnected: Boolean = false,
    val isDemoMode: Boolean = false,
    val connectionLabel: String = "Non connesso",
    val bpm: Float = 0f,
    val hrvRmssdMs: Float = 45f,
    val calmness: Float = 0.65f,          // 0..1 derived from HRV
    val breathWave: Float = 0.5f,         // 0..1 live chest expansion
    val breathRpm: Float = 12f,
    val impedanceNorm: Float = 0.42f,     // 0..1 unique body baseline
    val skinTempC: Float = 33.5f,
    val batteryPct: Int = -1,
    val stillness: Float = 0.9f,          // 0..1 from 3-axis IMU
    val signature: HarmonicSignature = HarmonicScale.SIGNATURES[0],
    val lastBeatTimestampMs: Long = 0L,
    val packetLossPct: Float = 0f
)

data class VisitorTrace(
    val id: Long,
    val name: String,
    val noteName: String,
    val rootHz: Float,
    val impedanceNorm: Float,
    val bpmSnapshot: Int,
    val hrvSnapshot: Int,
    val createdAtMs: Long,
    val pan: Float,
    val enabled: Boolean = true
) {
    fun currentStrength(nowMs: Long = System.currentTimeMillis()): Float {
        // Gentle decay over 12 hours, never drops below 0.25 while kept in gallery memory
        val ageMin = ((nowMs - createdAtMs).coerceAtLeast(0L) / 60000f)
        return (1.0f - (ageMin / 720f) * 0.65f).coerceIn(0.25f, 1.0f)
    }

    fun ageLabel(nowMs: Long = System.currentTimeMillis()): String {
        val mins = ((nowMs - createdAtMs).coerceAtLeast(0L) / 60000L)
        return when {
            mins < 1L -> "ora"
            mins < 60L -> "$mins min fa"
            mins < 1440L -> "${mins / 60L} h fa"
            else -> "${mins / 1440L} g fa"
        }
    }
}

class TraceStore(context: Context) {
    private val file = File(context.filesDir, "visitor_traces.json")

    fun loadTraces(): MutableList<VisitorTrace> {
        if (!file.exists()) {
            val now = System.currentTimeMillis()
            val defaults = mutableListOf(
                VisitorTrace(1L, "Eco Iniziale I", "D3", 146.83f, 0.12f, 64, 58, now - 14 * 60_000L, -0.55f, true),
                VisitorTrace(2L, "Eco Iniziale II", "A3", 220.00f, 0.62f, 70, 52, now - 35 * 60_000L, 0.48f, true)
            )
            saveTraces(defaults)
            return defaults
        }
        return try {
            val arr = JSONArray(file.readText())
            val out = mutableListOf<VisitorTrace>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    VisitorTrace(
                        id = o.optLong("id", i.toLong() + 1),
                        name = o.optString("name", "Visitatore"),
                        noteName = o.optString("noteName", "D3"),
                        rootHz = o.optDouble("rootHz", 146.83).toFloat(),
                        impedanceNorm = o.optDouble("impedanceNorm", 0.5).toFloat(),
                        bpmSnapshot = o.optInt("bpmSnapshot", 68),
                        hrvSnapshot = o.optInt("hrvSnapshot", 48),
                        createdAtMs = o.optLong("createdAtMs", System.currentTimeMillis()),
                        pan = o.optDouble("pan", 0.0).toFloat(),
                        enabled = o.optBoolean("enabled", true)
                    )
                )
            }
            out
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun saveTraces(traces: List<VisitorTrace>) {
        try {
            val arr = JSONArray()
            for (t in traces.take(6)) {
                val o = JSONObject()
                o.put("id", t.id)
                o.put("name", t.name)
                o.put("noteName", t.noteName)
                o.put("rootHz", t.rootHz.toDouble())
                o.put("impedanceNorm", t.impedanceNorm.toDouble())
                o.put("bpmSnapshot", t.bpmSnapshot)
                o.put("hrvSnapshot", t.hrvSnapshot)
                o.put("createdAtMs", t.createdAtMs)
                o.put("pan", t.pan.toDouble())
                o.put("enabled", t.enabled)
                arr.put(o)
            }
            file.writeText(arr.toString())
        } catch (_: Exception) {
        }
    }
}
