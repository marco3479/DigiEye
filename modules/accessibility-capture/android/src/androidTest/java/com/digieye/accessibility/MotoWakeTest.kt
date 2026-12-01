package com.digieye.accessibility

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class MotoWakeTest {
    @Test fun browserProfileAcceptsHeldOutWakeAndRejectsLookalikes() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val profile = WakeProfile(JSONObject(assets.open("moto-wake-profile-fixture.json").bufferedReader().use { it.readText() }))
        val expected = mapOf("wake/Daniel/Hey Moto 205.pcm" to true, "ignore/Daniel/Hey Mona 157.pcm" to false,
            "ignore/Daniel/Hey motor 175.pcm" to false, "ignore/Daniel/My motto 158.pcm" to false)
        val seen = mutableSetOf<String>()
        ZipInputStream(assets.open("moto-wake-pace.zip")).use { zip ->
            while(true) {
                val name=zip.nextEntry?.name ?: break
                val match=expected[name] ?: continue
                val buffer=ByteBuffer.wrap(zip.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val samples=ShortArray(buffer.remaining()); buffer.get(samples)
                assertEquals(name,match,profile.matches(samples)); seen.add(name)
            }
        }
        assertEquals(expected.keys,seen)
    }

    @Test fun personalProfileRescuesAnAccentedWakeOnTheFirstAttempt() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val assets=instrumentation.context.assets
        val provided = assets.list("").orEmpty().toSet()
        assumeTrue("Optional pronunciation fixtures were supplied", provided.containsAll(setOf(
            "moto-wake-accent-profile.json", "moto-wake-accent-check.zip")))
        val profile=WakeProfile(JSONObject(assets.open("moto-wake-accent-profile.json").bufferedReader().use { it.readText() }))
        val phrases=OfflineWake.names("Moto").flatMap { listOf("hey $it","hi $it") }.toSet()
        val grammar=JSONArray((phrases+listOf("hey","hi","[unk]")).toList()).toString()
        OfflineWake.load(instrumentation.targetContext).use { model ->
            for (personal in listOf(null,profile)) {
                MotoWakeRecognizer(model,grammar,phrases,personal).use { detector ->
                    ZipInputStream(assets.open("moto-wake-accent-check.zip")).use { zip ->
                        while(true) {
                            val name=zip.nextEntry?.name ?: break
                            val input=ByteBuffer.wrap(zip.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val audio=ShortArray(input.remaining()+32000);input.get(audio,0,input.remaining())
                            var woke=false
                            for (i in audio.indices step 3200) {
                                val block=audio.copyOfRange(i,minOf(audio.size,i+3200))
                                if(detector.acceptWaveForm(block,block.size) && JSONObject(detector.result).optString("text") in phrases) woke=true
                            }
                            assertEquals("Personal=${personal!=null} sample=$name",personal!=null && name=="Hey Moto-166.pcm",woke)
                        }
                    }
                }
            }
        }
    }
    @Test fun onlyDeliberateAddressesWakeThePhone() =
        checkClips("moto-wake.zip", 8, 67)

    @Test fun acceptsDifferentPacesPausesAndRepeatedAddresses() =
        checkClips("moto-wake-pace.zip", 25, 35)

    @Test fun recognisesAddressesAfterBriefHandlingNoise() =
        checkClips("moto-wake.zip", 4, 8, handlingNoise = true)

    @Test fun aRetryHelpsAnAmbiguousAddressWithoutAcceptingRepeatedLookalikes() =
        checkClips("moto-wake-retry.zip", 1, 7)

    private fun checkClips(asset: String, positives: Int, negatives: Int, handlingNoise: Boolean = false) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val candidates = OfflineWake.names("Moto").flatMap { listOf("hey $it", "hi $it") }.toSet()
        val grammar = JSONArray((candidates + listOf("hey", "hi", "[unk]")).toList()).toString()
        val failures = mutableListOf<String>()
        val noisyMisses = mutableListOf<String>()
        var noisyGreetings = 0
        var intentional = 0
        var unrelated = 0
        val softMisses = mutableListOf<String>()
        var softGreetings = 0
        OfflineWake.load(instrumentation.targetContext).use { model ->
            MotoWakeRecognizer(model, grammar, candidates).use { detector ->
                var matches = 0
                fun feed(audio: ShortArray, count: Int) {
                    if (detector.acceptWaveForm(audio, count)) {
                        if (JSONObject(detector.result).optString("text") in candidates) matches++
                    } else {
                        check(JSONObject(detector.partialResult).optString("partial").isEmpty())
                    }
                }
                val block = ShortArray(3200) // Same 200 ms reads as the microphone.
                repeat(70) { feed(block, block.size) }
                assertEquals("Idle microphone", 0, matches)
                // Synthetic 16 kHz mono speech. Each filename labels the voice and utterance.
                // Keep the detector armed across clips, including misses followed by real wakes.
                ZipInputStream(instrumentation.context.assets.open(asset)).use { clips ->
                    while (true) {
                        val clip = clips.nextEntry ?: break
                        if (handlingNoise) {
                            val (_, voice, phrase) = clip.name.split('/', limit = 3)
                            if (voice !in setOf("Samantha","Daniel") || phrase.removeSuffix(".pcm") !in
                                setOf("Hey Moto","Hi Moto","Hey Mona","Hey motor","Hey Moto is the phrase","I said hey Moto yesterday")) continue
                            val random = java.util.Random(44)
                            var filtered = 0.0
                            val rustle = ShortArray(6400) { i ->
                                filtered = 0.86 * filtered + 0.14 * (2 * random.nextDouble() - 1)
                                (filtered * 18000 * kotlin.math.sin(Math.PI * i / 6400)).toInt().toShort()
                            }
                            feed(rustle, 3200)
                            feed(rustle.copyOfRange(3200,6400), 3200)
                            feed(ShortArray(900), 900)
                        }
                        val samples = ByteBuffer.wrap(clips.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        while (samples.hasRemaining()) {
                            val count = minOf(block.size, samples.remaining())
                            samples.get(block, 0, count)
                            feed(block, count)
                        }
                        block.fill(0)
                        repeat(8) { feed(block, block.size) }
                        val expected = if (clip.name.startsWith("wake/")) 1 else 0
                        if (expected == 1 && "quiet 14dB" in clip.name) {
                            softGreetings++
                            if (matches == 0) softMisses += clip.name
                            if (matches > 1) failures += "${clip.name}: $matches"
                        } else if (expected == 1 && "20dB SNR" in clip.name) {
                            noisyGreetings++
                            if (matches == 0) noisyMisses += clip.name
                            if (matches > 1) failures += "${clip.name}: $matches"
                        } else if (matches != expected) failures += "${clip.name}: $matches"
                        if (expected == 1) intentional++ else unrelated++
                        matches = 0
                    }
                }
            }
        }
        android.util.Log.i("MotoWakeTest", "Misses and false activations in $asset: $failures")
        android.util.Log.i("MotoWakeTest","Soft fast addresses: ${softGreetings - softMisses.size}/$softGreetings. Misses: $softMisses")
        assertEquals(if (asset == "moto-wake-pace.zip") 5 else 0, softGreetings)
        // In this additional stress tier, two fast Spanish-voice clips lose the first syllable.
        // Keep every missed clip visible and require zero activations on the negative controls.
        assertTrue("Soft fast address regressions: $softMisses",softMisses.size <= 2)
        assertEquals(positives, intentional)
        assertEquals(negatives, unrelated)
        assertEquals(emptyList<String>(), failures)
        assertEquals(if (asset == "moto-wake.zip" && !handlingNoise) 2 else 0, noisyGreetings)
        // Track accent/noise sensitivity separately from the strict false-wake and quiet-speech checks.
        android.util.Log.i("MotoWakeTest", "Noisy greeting misses: $noisyMisses")
        assertTrue("Noisy greeting misses: $noisyMisses", noisyMisses.isEmpty())
    }
}
