package com.krish.subextractor

import com.krish.subextractor.core.videoBitrate
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AndroidRegexTest {
    /** Android rejects a bare { or } in a pattern, although desktop Java accepts it. */
    @Test fun noBareBraces() {
        val root = listOf("src/main/java", "app/src/main/java").map { File(it) }.first { it.isDirectory }
        val raw = Regex("Regex\\(\"\"\"(.*?)\"\"\"")
        val bad = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            raw.findAll(file.readText()).map { it.groupValues[1] }.filter { pattern ->
                val rest = pattern
                    .replace(Regex("\\\\[pP]\\{[^}]*\\}"), "")
                    .replace(Regex("\\\\."), "")
                    .replace(Regex("\\[[^\\]]*\\]"), "")
                    .replace(Regex("\\{\\d+(,\\d*)?\\}"), "")
                rest.contains('{') || rest.contains('}')
            }.map { "${file.name}: $it" }
        }.toList()
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun bitrateIsNeverStarved() {
        // 6.7 Mbps of picture becomes about half; a thin source never grows.
        assertTrue(videoBitrate(1920, 1080, 24, 60, true, 6_700_000, 1.0) in 3_200_000..3_500_000)
        assertTrue(videoBitrate(1920, 1080, 24, 60, true, 500_000, 1.0) <= 500_000)
        assertTrue(videoBitrate(1920, 1080, 24, 90, false, 0, 1.0) > videoBitrate(1920, 1080, 24, 45, false, 0, 1.0))
    }
}
