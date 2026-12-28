package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.update.LanguagePacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguagePacksTest {
    @Test fun comeFromTheKeyboardsLanguageReleases() {
        assertEquals("https://github.com/sifi11/dither-keyboard/releases/download/languages-1/ru.ditherpack", LanguagePacks.url("ru", "languages-1"))
    }

    @Test fun nothingElseCanBeAskedFor() {
        for (code in listOf("", "RU", "../ru", "ru/x", "ru.apk", "russ")) assertNull(code, LanguagePacks.url(code, "languages-1"))
        for (release in listOf("", "v0.11.0", "latest", "languages-", "languages-1/../v1", "languages-1\n")) assertNull(release, LanguagePacks.url("ru", release))
    }
}
