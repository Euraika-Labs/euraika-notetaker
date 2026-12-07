package net.euraika.notetaker.kit.recording

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

// The microphone meter, the same as desktop's (app/src/shared/wave.ts), so a voice moves the bars the same way.

private const val METER_GAIN = 10.0

/**
 * 0…1 for the meter from a level in dBFS: −51 dBFS and below is still, −12 and above is full, and quiet speech gets
 * more travel while loud speech keeps headroom.
 */
fun micLevel(dbfs: Double): Double {
    if (!dbfs.isFinite()) return 0.0
    // desktop's capture level is 1 + dBFS / 60
    val me = 1 + dbfs / 60
    val level = ((me - 0.15) / 0.65).coerceIn(0.0, 1.0)
    return METER_GAIN * level / (1 + (METER_GAIN - 1) * level)
}

/** dBFS of float samples (−1…1), by RMS; silence is −∞. */
fun dbfs(samples: FloatArray, offset: Int = 0, count: Int = samples.size - offset): Double {
    if (count <= 0) return Double.NEGATIVE_INFINITY
    var sum = 0.0
    for (i in offset until offset + count) sum += samples[i].toDouble() * samples[i]
    val rms = sqrt(sum / count)
    return if (rms > 0) 20 * log10(rms) else Double.NEGATIVE_INFINITY
}

/** dBFS of 16-bit samples (AudioRecord's ENCODING_PCM_16BIT), by RMS; silence is −∞. */
fun dbfs(samples: ShortArray, offset: Int = 0, count: Int = samples.size - offset): Double {
    if (count <= 0) return Double.NEGATIVE_INFINITY
    var sum = 0.0
    for (i in offset until offset + count) {
        val s = samples[i] / 32768.0
        sum += s * s
    }
    val rms = sqrt(sum / count)
    return if (rms > 0) 20 * log10(rms) else Double.NEGATIVE_INFINITY
}

/** Smooths the meter's ~10 Hz feed: quick to rise, gentle to fall. */
class Wave {
    var target: Double = 0.0
    var level: Double = 0.0
        private set

    fun step(dtMs: Double) {
        val tau = if (target > level) 60.0 else 220.0
        level += (target - level) * (1 - exp(-dtMs / tau))
        if (target == 0.0 && level < 0.002) level = 0.0
    }
}
