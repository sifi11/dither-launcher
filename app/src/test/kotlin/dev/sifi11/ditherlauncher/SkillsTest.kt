package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.skills.Frontmatter
import dev.sifi11.ditherlauncher.skills.Origin
import dev.sifi11.ditherlauncher.skills.SkillFiles
import dev.sifi11.ditherlauncher.skills.SkillLink
import dev.sifi11.ditherlauncher.skills.SkillPrompt
import dev.sifi11.ditherlauncher.skills.SkillSources
import dev.sifi11.ditherlauncher.skills.SkillZip
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillsTest {
    private val here = Origin(Origin.Kind.Imported)
    private fun md(name: String, description: String = "d") = "---\nname: $name\ndescription: $description\n---\nDo it.\n"
    private fun files(vararg files: Pair<String, String>) = SkillFiles(files.associate { it.first to it.second.encodeToByteArray() }, here)

    @Test fun readsTheFieldsSkillsReallyUse() {
        val fields = Frontmatter.parse(
            """
            ---
            name: copywriting
            description: "When the user wants copy. No 'x', it's \"y\"."
            license: 'It''s MIT'
            metadata:
              name: not-this
              version: 2.4.1
            folded: >-
              one
              two
            plain: starts here
              and goes on # not this
            ---
            description: not this either
            """.trimIndent(),
        )
        assertEquals("copywriting", fields["name"])
        assertEquals("When the user wants copy. No 'x', it's \"y\".", fields["description"])
        assertEquals("It's MIT", fields["license"])
        assertEquals("one two", fields["folded"])
        assertEquals("starts here and goes on", fields["plain"])
        assertTrue(Frontmatter.parse("# No frontmatter").isEmpty())
        assertTrue(Frontmatter.parse("---\nname: never closed").isEmpty())
    }

    @Test fun whatIsWrittenReadsBackTheSame() {
        val description = "Use for: \"reports\" # weekly\nand \\ more"
        val skill = SkillFiles.written("Weekly Report!", description, "Step 1\n---\nStep 2")
        assertEquals("weekly-report", skill.name)
        assertEquals(description, skill.description)
        assertEquals("Step 1\n---\nStep 2", Frontmatter.body(skill.instructions))
        assertThrows(IOException::class.java) { SkillFiles.written("!!!", "d", "i") }
    }

    @Test fun nothingLandsOutsideTheSkillsFolder() {
        for (path in listOf("../x", "a/../../x", "/etc/x", "a//b", "./a", "a\\b", "a/..")) {
            assertFalse(path, SkillFiles.safe(path))
            assertThrows(IOException::class.java) { files("SKILL.md" to md("x"), path to "bad") }
        }
        assertEquals("evil", files("SKILL.md" to md("../../evil")).name)
        // Where a skill came from is the launcher's to say.
        assertFalse(Origin.FILE in files("SKILL.md" to md("x"), Origin.FILE to "{}").files)
    }

    @Test fun readsLinks() {
        assertEquals(SkillLink.SkillsSh("mattpocock/skills/teach"), SkillLink.parse(" https://www.skills.sh/mattpocock/skills/teach/ "))
        assertEquals(SkillLink.GitHub("o", "r", "HEAD", ""), SkillLink.parse("github.com/o/r.git"))
        assertEquals(SkillLink.GitHub("o", "r", "main", "skills/a"), SkillLink.parse("https://github.com/o/r/blob/main/skills/a/SKILL.md?plain=1#L3"))
        assertEquals(SkillLink.GitHub("o", "r", "main", ""), SkillLink.parse("https://github.com/o/r/blob/main/SKILL.md"))
        for (bad in listOf("", "https://example.com/o/r", "https://github.com/o", "https://github.com.evil.com/o/r", "https://github.com/o/r/tree/main/../x", "https://github.com/o/r/issues/1")) {
            assertNull(bad, SkillLink.parse(bad))
        }
        // An update reads back the link it saved.
        val link = SkillLink.GitHub("o", "r", "main", "")
        assertEquals(link.copy(path = "skills/a"), SkillLink.parse(link.to("skills/a")))
        assertEquals(link, SkillLink.parse(link.to("")))
    }

    @Test fun findsEverySkillInARepository() {
        val zip = zip(
            "r-main/README.md" to "hi",
            "r-main/skills/b/SKILL.md" to md("b"), "r-main/skills/b/scripts/run.sh" to "#!/bin/sh",
            "r-main/skills/a/SKILL.md" to md("a"), "r-main/skills/a/example/SKILL.md" to md("inner"),
            "r-main/broken/SKILL.md" to "",
            "r-main/../../escape/SKILL.md" to md("escape"),
        )
        val all = SkillZip.read(zip, "", strip = true, name = "r") { Origin(Origin.Kind.GitHub, it) }
        assertEquals(listOf("a", "b", "broken"), all.map { it.name })
        assertEquals("skills/b", all[1].origin.ref)
        assertEquals(listOf("scripts/run.sh"), all[1].others)
        assertEquals(listOf("b"), SkillZip.read(zip, "skills/b", strip = true, name = "b") { here }.map { it.name })
        assertThrows(IOException::class.java) { SkillZip.read(zip, "skills/c", strip = true, name = "c") { here } }
    }

    @Test fun aZipThatUnpacksHugeIsRefused() {
        val zip = zip("SKILL.md" to md("bomb"), "big" to "0".repeat(SkillFiles.MOST_BYTES.toInt() + 1))
        assertTrue(zip.length() < 200_000)
        assertThrows(IOException::class.java) { SkillZip.read(zip, "", strip = false, name = "bomb") { here } }
    }

    @Test fun readsWhatSkillsShAnswers() {
        val found = SkillSources.parseSearch(
            """{"skills":[{"id":"o/r/a","source":"o/r","name":"a","installs":5},{"id":"open.feishu.cn/lark","source":"open.feishu.cn","name":"lark","installs":9},{"id":"o/r/a","name":"a"}]}""",
        )
        assertEquals(listOf("o/r/a"), found.map { it.id })
        val skill = SkillSources.parseDownload("o/r/a", """{"files":[{"path":"SKILL.md","contents":"---\nname: a\n---\nx"},{"path":"b/c.md","contents":"é"}],"hash":"1"}""")
        assertEquals("a", skill.name)
        assertEquals(Origin(Origin.Kind.SkillsSh, "o/r/a"), Origin.parse(skill.origin.toJson()))
        assertTrue(skill.sameAs(mapOf("SKILL.md" to "---\nname: a\n---\nx".encodeToByteArray(), "b/c.md" to "é".encodeToByteArray())))
        assertFalse(skill.sameAs(mapOf("SKILL.md" to "---\nname: a\n---\nx".encodeToByteArray())))
        assertEquals(Origin.Kind.Found, Origin.parse("not json").kind)
    }

    @Test fun aSkillTypedAsACommandReachesAgentsThatDontKnowIt() {
        val skills = listOf("teach", "review")
        fun expand(prompt: String, knows: Boolean = false) = SkillPrompt.expand(prompt, skills, knows) { it == "review" }
        assertEquals("Use the \"teach\" skill: read /home/dither/.agents/skills/teach/SKILL.md and follow it.\n\nme chess\nplease", expand("/teach me chess\nplease"))
        assertEquals("/teach me chess", expand("/teach me chess", knows = true))
        // The agent's own command by that name wins, and anything else is left as typed.
        for (same in listOf("/review", "/unknown x", "/etc/teach", "teach me", "say /teach")) assertEquals(same, expand(same))
    }

    private fun zip(vararg files: Pair<String, String>): File = File.createTempFile("skills", ".zip").apply {
        deleteOnExit()
        ZipOutputStream(outputStream()).use { out -> files.forEach { (path, text) -> out.putNextEntry(ZipEntry(path)); out.write(text.encodeToByteArray()); out.closeEntry() } }
    }

    @Test
    fun `editing a skill keeps its other files and settings`() {
        val before = mapOf(
            "SKILL.md" to "---\nname: report\ndescription: >\n  Old\n  text\nallowed-tools:\n  - Bash\nlicense: MIT\n---\nOld steps".encodeToByteArray(),
            "scripts/run.sh" to "#!/bin/sh".encodeToByteArray(),
        )
        val after = SkillFiles.written("report", "New", "New steps", before)
        assertEquals("---\nname: report\ndescription: \"New\"\nallowed-tools:\n  - Bash\nlicense: MIT\n---\n\nNew steps\n", after.instructions)
        assertEquals(listOf("scripts/run.sh"), after.others)
    }
}
