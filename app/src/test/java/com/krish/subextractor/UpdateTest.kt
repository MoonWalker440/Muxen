// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import com.krish.subextractor.core.BuildRun
import com.krish.subextractor.core.newerVersion
import com.krish.subextractor.core.parseArtifact
import com.krish.subextractor.core.parseRelease
import com.krish.subextractor.core.parseRuns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTest {
    @Test fun versionsCompareByNumber() {
        assertTrue(newerVersion("v2.13", "2.7"))
        assertTrue(newerVersion("2.14.1", "2.14"))
        assertFalse(newerVersion("v2.7", "2.13"))
        assertFalse(newerVersion("v2.13", "2.13"))
    }

    @Test fun aReleaseGivesItsApk() {
        val json = """{"tag_name":"v2.7","assets":[{"name":"notes.txt"},{"name":"app-release.apk","size":10,
            "digest":"sha256:AB12","browser_download_url":"https://example.com/a.apk"}]}"""
        val info = parseRelease(json)!!
        assertEquals("2.7", info.version)
        assertEquals("ab12", info.sha256)
        assertFalse(info.zipped)
        assertNull(parseRelease("""{"tag_name":"v1","assets":[]}"""))
    }

    @Test fun onlyPassedRunsAndKeptFilesCount() {
        val runs = parseRuns(
            """{"workflow_runs":[{"id":1,"run_number":30,"conclusion":"success","display_title":"a"},
               {"id":2,"run_number":32,"conclusion":"failure"},{"id":3,"run_number":33,"conclusion":"success","display_title":"c"}]}""",
        )
        assertEquals(listOf(33L, 30L), runs.map { it.number })
        val run = BuildRun(3, 33, "c")
        val kept = parseArtifact("""{"artifacts":[{"name":"Muxen-apk","expired":false,"digest":"sha256:cd","size_in_bytes":5}]}""", run, "o/r")!!
        assertEquals("https://nightly.link/o/r/actions/runs/3/Muxen-apk.zip", kept.url)
        assertNull(parseArtifact("""{"artifacts":[]}""", run, "o/r"))
        assertNull(parseArtifact("""{"artifacts":[{"name":"Muxen-apk","expired":true}]}""", run, "o/r"))
    }
}
