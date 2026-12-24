package com.nuvio.app.features.autosync

import com.nuvio.app.features.player.SubtitleSyncCue
import com.nuvio.app.features.player.embedded.EmbeddedSubtitleCue
import com.nuvio.app.features.player.embedded.EmbeddedTextCodec
import com.nuvio.app.features.player.embedded.EmbeddedTextTrack
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The Mentalist S3E7: the Spanish file's offset steps at two act breaks and the reference is SDH. */
class MentalistStepOffsetsTest {
    private val data = javaClass.getResourceAsStream("/autosync/mentalist-s2-timings.txt")!!.bufferedReader()
        .readLines().filter { it.isNotBlank() }.associate { line ->
            val (name, cues) = line.split('\t', limit = 2)
            name to cues.split(',').map { c -> c.split('-').let { it[0].toLong() to it[1].toLong() } }
        }

    private val result = assertNotNull(
        AutoSyncSelectedRun.retime(
            listOf(
                EmbeddedTextTrack(
                    language = null, name = null, forced = false, codec = EmbeddedTextCodec.SubRip,
                    cues = data.getValue("s3e07-ref").map { EmbeddedSubtitleCue(it.first, it.second, "") }, trackNumber = 3L,
                ),
            ),
            data.getValue("s3e07-1953278136").map { SubtitleSyncCue(it.first, it.second, "") },
        ),
    )

    private fun assertLine(originalStart: Long, spokenAt: Long) {
        val cue = result.cues.minBy { abs(it.originalStartTimeMs - originalStart) }
        assertTrue(abs(cue.startTimeMs - spokenAt) <= 300, "line at $originalStart -> ${cue.startTimeMs}, spoken at $spokenAt")
    }

    @Test
    fun linesLandOnTheirOwnDialogue() {
        assertLine(80_690, 81_820) // "así que su jefe": was held back 1.8 s
        assertLine(670_740, 673_240) // "Señora, tiene una casa": was put on [footsteps approaching] at 671.1
    }

    @Test
    fun sequentialLinesNeverOverlap() {
        val overlaps = result.cues.zipWithNext().filter { (a, b) ->
            a.originalEndTimeMs <= b.originalStartTimeMs && a.endTimeMs > b.startTimeMs
        }
        assertTrue(overlaps.isEmpty(), "$overlaps")
        assertTrue(result.cues.zipWithNext().none { (a, b) -> a.startTimeMs == b.startTimeMs })
    }

    /** The file parsed at display time can hold other cues than the matched one; they must follow the steps too. */
    @Test
    fun cuesParsedDifferentlyFollowTheSteps() {
        val matched = result.cues.drop(1)
        val bounds = retimedBounds(
            matched.map { SubtitleSyncCue(it.originalStartTimeMs, it.originalEndTimeMs, "") }, result,
        )
        matched.zip(bounds).forEach { (cue, bound) ->
            assertTrue(abs(bound.first - cue.startTimeMs) <= 100, "$cue -> $bound")
        }
    }

    @Test
    fun toleranceSeesTheLargestStep() {
        assertTrue(result.maxAlignmentShiftMs() >= 3_500.0, "${result.maxAlignmentShiftMs()}")
    }
}
