package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.linux.TarExtractor
import org.junit.Assert.assertEquals
import org.junit.Test

class TarExtractorTest {
    @Test fun paxRecordsAreParsedByLength() {
        val path = "usr/lib/a very long name/with spaces/file.txt"
        val pathRecord = record("path", path)
        val linkRecord = record("linkpath", "../x")
        val pax = TarExtractor.paxRecords(pathRecord + linkRecord)
        assertEquals(path, pax["path"])
        assertEquals("../x", pax["linkpath"])
    }

    private fun record(key: String, value: String): String {
        val body = " $key=$value\n"
        var length = body.length + 1
        while ((length.toString() + body).length != length) length++
        return length.toString() + body
    }
}
