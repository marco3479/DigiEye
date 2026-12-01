package com.digieye.accessibility

import org.json.JSONObject
import kotlin.math.*

/** Matches a completed wake-phrase candidate against two enrolled pronunciations. */
internal class WakeProfile(raw: JSONObject) {
    private val threshold = raw.getDouble("threshold")
    private val templates: List<List<IntArray>>

    init {
        require(raw.getInt("version") == 1 && raw.getString("name") == "Moto" && threshold > 0 && threshold <= .32)
        val all = raw.getJSONArray("templates")
        require(all.length() == 2)
        templates = List(2) { i ->
            val rows = all.getJSONArray(i)
            require(rows.length() in 12..110)
            List(rows.length()) { j ->
                val row = rows.getJSONArray(j)
                require(row.length() == coefficients.size)
                IntArray(row.length()) { k -> row.getInt(k).also { require(it in -100..100) } }
            }
        }
    }

    fun matches(pcm: ShortArray): Boolean {
        val frames = features(pcm)
        return frames.isNotEmpty() && templates.all { distance(it, frames) <= threshold }
    }

    companion object {
        private val coefficients = intArrayOf(250,360,500,680,880,1120,1400,1750,2150,2600,3150,3700)
            .map { 2 * cos(2 * PI * it / 16000) }
        private val window = DoubleArray(400) { .5 - .5 * cos(2 * PI * it / 399) }
        internal fun features(pcm: ShortArray): List<IntArray> {
            val frames = mutableListOf<IntArray>()
            val powers = mutableListOf<Double>()
            val frame = DoubleArray(400)
            for (at in 0..pcm.size-400 step 320) {
                var energy = 0.0
                for (i in frame.indices) {
                    val x = pcm[at+i] / 32768.0
                    energy += x*x
                    frame[i] = x*window[i]
                }
                powers.add(energy/400)
                val bands = coefficients.map { c ->
                    var a = 0.0
                    var b = 0.0
                    for (x in frame) { val next = x+c*a-b; b=a; a=next }
                    ln(1e-10 + max(0.0,a*a+b*b-c*a*b))
                }
                val mean = bands.average()
                val norm = sqrt(bands.sumOf { (it-mean)*(it-mean) }).takeIf { it>0 } ?: 1.0
                frames.add(IntArray(bands.size) { (100*(bands[it]-mean)/norm).roundToInt() })
            }
            if (powers.isEmpty()) return emptyList()
            val sorted = powers.sorted()
            val peak = sorted.last()
            val limit = maxOf(1e-7,peak*.012,min(sorted[sorted.size/8],peak/8)*3)
            val first = powers.indexOfFirst { it>limit }
            val last = powers.indexOfLast { it>limit }
            if (first<0 || last-first !in 11..105) return emptyList()
            return frames.subList(max(0,first-2),min(frames.size,last+3))
        }

        private fun distance(a: List<IntArray>, b: List<IntArray>): Double {
            if (max(a.size,b.size)>1.85*min(a.size,b.size)) return 1.0
            var previous=DoubleArray(b.size+1) { Double.POSITIVE_INFINITY }
            previous[0]=0.0
            for (row in a) {
                val next=DoubleArray(b.size+1) { Double.POSITIVE_INFINITY }
                for (j in 1..b.size) {
                    val dot=row.indices.sumOf { row[it]*b[j-1][it] }
                    val cost=max(0.0,1.0-dot/10000.0)
                    next[j]=cost+minOf(previous[j-1],previous[j]+.055,next[j-1]+.055)
                }
                previous=next
            }
            return previous.last()/max(a.size,b.size)
        }
    }
}

internal object WakeProfileStore {
    private fun file(context: android.content.Context) =
        android.util.AtomicFile(java.io.File(context.noBackupFilesDir,"moto-pronunciation.json"))

    @Synchronized fun read(context: android.content.Context): JSONObject = try {
        JSONObject(file(context).openRead().bufferedReader().use { it.readText() })
    } catch (_: java.io.FileNotFoundException) { JSONObject() }

    @Synchronized fun apply(context: android.content.Context, revision: Int, raw: String): Boolean {
        require(revision>0 && raw.length<=24000)
        val profile = raw.takeIf { it.isNotEmpty() }?.let { JSONObject(it).also { value -> WakeProfile(value) } }
        if (revision <= read(context).optInt("revision")) return false
        val bytes=JSONObject().put("revision",revision).put("profile",profile).toString().toByteArray()
        val target=file(context)
        val output=target.startWrite()
        try { output.write(bytes);target.finishWrite(output) }
        catch (error:Exception) { target.failWrite(output);throw error }
        return true
    }
}
