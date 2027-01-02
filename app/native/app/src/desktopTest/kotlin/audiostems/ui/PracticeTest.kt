package audiostems.ui

import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** tests/test_playback.mjs's cases for the same rules (its count-in clock starts at 100; here at the press, 0). */
class PracticeTest {
    private fun round(values: List<Double>) = values.map { (it * 1000).roundToLong() / 1000.0 }

    @Test
    fun `count-in - a silent beat, four clicks, and the song's first beat lands on the fifth`() {
        val plan = countInPlan(listOf(0.0, 0.5, 1.0, 1.5, 2.0, 2.5), 0.0)!!
        assertEquals(0.5, plan.period)
        assertEquals(listOf(0.5, 1.0, 1.5, 2.0), round(plan.clicks))
        assertEquals(2.5, plan.audioStart)
    }

    @Test
    fun `count-in follows the grid - a pickup plays during it, a long one moves it later`() {
        val beats = listOf(0.4, 0.9, 1.4, 1.9, 2.4)
        assertEquals(2.1, round(listOf(countInPlan(beats, 0.0)!!.audioStart))[0])
        assertEquals(2.1, round(listOf(countInPlan(beats, 1.0)!!.audioStart))[0])  // from a paused position: next beat 1.4
        val long = countInPlan(listOf(3.0, 3.5, 4.0, 4.5), 0.0)!!
        assertEquals(0.0, long.audioStart)
        assertEquals(listOf(1.0, 1.5, 2.0, 2.5), round(long.clicks))
        assertNull(countInPlan(listOf(1.0), 0.0))
    }

    @Test
    fun `count-in at half speed - a beat lasts twice as long`() {
        val plan = countInPlan(listOf(0.0, 0.5, 1.0, 1.5, 2.0), 0.0, 4, 0.5)!!
        assertEquals(1.0, plan.period)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), plan.clicks)
        assertEquals(5.0, plan.audioStart)
    }

    @Test
    fun `a dragged loop snaps both ends to the nearest beats, at least one beat long`() {
        val beats = listOf(0.0, 0.5, 1.0, 1.5, 2.0, 2.5)
        assertEquals(0.5 to 2.0, snapLoop(0.55, 1.9, beats))
        assertEquals(0.5 to 2.0, snapLoop(1.9, 0.55, beats))
        assertEquals(1.0 to 1.5, snapLoop(1.1, 1.2, beats))
        assertEquals(2.0 to 2.5, snapLoop(2.4, 9.0, beats))
        assertEquals(1.0 to 3.0, snapLoop(3.0, 1.0, emptyList()))
    }

    @Test
    fun `the tempo shown next to the metronome, at the speed, one decimal`() {
        val tempo = listOf(0.3 to 150.0, 1.9 to 151.1234, 3.5 to 149.96)
        assertEquals(150.0, tempoAt(tempo, 0.0))
        assertEquals(151.1234, tempoAt(tempo, 1.9))
        assertEquals(151.1234, tempoAt(tempo, 3.4))
        assertEquals(149.96, tempoAt(tempo, 99.0))
        assertNull(tempoAt(emptyList(), 1.0))
        assertEquals("150 BPM", formatBpm(150.0))
        assertEquals("150 BPM", formatBpm(150.0123))
        assertEquals("151.1 BPM", formatBpm(151.1234))
        assertEquals("75 BPM", formatBpm(150.0, 0.5))
        assertEquals("188.9 BPM", formatBpm(151.1, 1.25))
        assertEquals("", formatBpm(null))
    }

    @Test
    fun `no rhythm below 40 or above 240 BPM or with too few beats, and the metronome's volume`() {
        assertEquals(true, rhythmFound(120.0, 20))
        assertEquals(true, rhythmFound(40.0, 20))
        assertEquals(true, rhythmFound(240.0, 20))
        assertEquals(false, rhythmFound(20.7, 6))
        assertEquals(false, rhythmFound(260.0, 40))
        assertEquals(false, rhythmFound(120.0, 7))
        assertEquals(listOf(0f, 0.5f, 1f, 1f), listOf(0f, 50f, 100f, 150f).map(::metronomeGain))
    }
}
