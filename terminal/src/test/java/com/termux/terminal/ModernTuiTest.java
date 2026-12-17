package com.termux.terminal;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Tests for the additions made for modern agent TUIs (not part of upstream Termux). */
public class ModernTuiTest extends TerminalTestCase {

    // ---- Synchronized output (DECSET 2026) ----

    public void testSynchronizedOutputModeAndDecrqm() {
        withTerminalSized(10, 5);
        assertFalse(mTerminal.isSynchronizedOutputActive());
        assertEnteringStringGivesResponse("\033[?2026$p", "\033[?2026;2$y");
        enterString("\033[?2026h");
        assertTrue(mTerminal.isSynchronizedOutputActive());
        assertEnteringStringGivesResponse("\033[?2026$p", "\033[?2026;1$y");
        enterString("\033[?2026l");
        assertFalse(mTerminal.isSynchronizedOutputActive());
        assertEnteringStringGivesResponse("\033[?2026$p", "\033[?2026;2$y");
    }

    public void testSynchronizedOutputTimesOut() {
        withTerminalSized(10, 5);
        enterString("\033[?2026h");
        long now = System.nanoTime() / 1_000_000L;
        assertTrue(mTerminal.isSynchronizedOutputActive(now));
        // Application never ends the block: after the timeout the mode is forcibly reset.
        assertFalse(mTerminal.isSynchronizedOutputActive(now + TerminalEmulator.SYNCHRONIZED_OUTPUT_TIMEOUT_MILLIS + 5));
        assertFalse(mTerminal.isSynchronizedOutputActive());
        assertEnteringStringGivesResponse("\033[?2026$p", "\033[?2026;2$y");
    }

    public void testSynchronizedOutputStillDrawsContent() {
        withTerminalSized(5, 2);
        enterString("\033[?2026hab\033[?2026l");
        assertLinesAre("ab   ", "     ");
    }

    // ---- DECRQM ----

    public void testDecrqmCommonModes() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse("\033[?2004$p", "\033[?2004;2$y");
        enterString("\033[?2004h");
        assertEnteringStringGivesResponse("\033[?2004$p", "\033[?2004;1$y");
        assertEnteringStringGivesResponse("\033[?1004$p", "\033[?1004;2$y");
        enterString("\033[?1004h");
        assertEnteringStringGivesResponse("\033[?1004$p", "\033[?1004;1$y");
        assertEnteringStringGivesResponse("\033[?25$p", "\033[?25;1$y");
        assertEnteringStringGivesResponse("\033[?1049$p", "\033[?1049;2$y");
        assertEnteringStringGivesResponse("\033[?1003$p", "\033[?1003;4$y");
        assertEnteringStringGivesResponse("\033[?9999$p", "\033[?9999;0$y");
        // ANSI modes.
        assertEnteringStringGivesResponse("\033[4$p", "\033[4;2$y");
        enterString("\033[4h");
        assertEnteringStringGivesResponse("\033[4$p", "\033[4;1$y");
        assertEnteringStringGivesResponse("\033[20$p", "\033[20;2$y");
        assertEnteringStringGivesResponse("\033[77$p", "\033[77;0$y");
    }

    // ---- Focus events ----

    public void testFocusEvents() {
        withTerminalSized(10, 5);
        mTerminal.sendFocusEvent(true);
        assertEquals("", mOutput.getOutputAndClear());
        enterString("\033[?1004h");
        assertTrue(mTerminal.isFocusReportingEnabled());
        mTerminal.sendFocusEvent(true);
        assertEquals("\033[I", mOutput.getOutputAndClear());
        mTerminal.sendFocusEvent(false);
        assertEquals("\033[O", mOutput.getOutputAndClear());
        enterString("\033[?1004l");
        mTerminal.sendFocusEvent(false);
        assertEquals("", mOutput.getOutputAndClear());
    }

    // ---- Bracketed paste ----

    public void testBracketedPaste() {
        withTerminalSized(10, 5);
        mTerminal.paste("a\nb");
        assertEquals("a\rb", mOutput.getOutputAndClear());
        enterString("\033[?2004h");
        mTerminal.paste("x\033y");
        assertEquals("\033[200~xy\033[201~", mOutput.getOutputAndClear());
    }

    // ---- OSC 52 / OSC 8 / OSC 10, 11, 4 ----

    public void testOsc52SetAndIgnoredQuery() {
        withTerminalSized(10, 5);
        String b64 = Base64.getEncoder().encodeToString("héllo wörld".getBytes(StandardCharsets.UTF_8));
        enterString("\033]52;c;" + b64 + "\033\\");
        enterString("\033]52;;" + b64 + "\007");
        assertEquals(2, mOutput.clipboardPuts.size());
        assertEquals("héllo wörld", mOutput.clipboardPuts.get(0));
        assertEquals("héllo wörld", mOutput.clipboardPuts.get(1));
        // Clipboard read request is never answered and puts nothing.
        enterString("\033]52;c;?\007");
        assertEquals(2, mOutput.clipboardPuts.size());
        assertEquals("", mOutput.getOutputAndClear());
        // Garbage does not throw nor print.
        enterString("\033]52;c;!!!notbase64\007");
        assertLinesAre("          ", "          ", "          ", "          ", "          ");
    }

    public void testOsc52LargePayload() {
        withTerminalSized(10, 5);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 20000; i++) text.append((char) ('a' + i % 26));
        enterString("\033]52;c;" + Base64.getEncoder().encodeToString(text.toString().getBytes()) + "\007");
        assertEquals(1, mOutput.clipboardPuts.size());
        assertEquals(text.toString(), mOutput.clipboardPuts.get(0));
    }

    public void testOsc8HyperlinkIsParsedAndIgnored() {
        withTerminalSized(10, 2);
        enterString("\033]8;;https://example.com\033\\link\033]8;;\033\\!");
        assertLinesAre("link!     ", "          ");
        enterString("\r\033]8;id=1;file:///tmp/x\007ok\033]8;;\007");
        assertLinesAre("oknk!     ", "          ");
    }

    public void testOscColorQueries() {
        withTerminalSized(10, 5);
        mTerminal.mColors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND] = 0xFFFFFFFF;
        mTerminal.mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = 0xFF000000;
        assertEnteringStringGivesResponse("\033]10;?\007", "\033]10;rgb:ffff/ffff/ffff\007");
        assertEnteringStringGivesResponse("\033]11;?\033\\", "\033]11;rgb:0000/0000/0000\033\\");
        mTerminal.mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND] = 0xFFF5F0E6;
        assertEnteringStringGivesResponse("\033]11;?\007", "\033]11;rgb:f5f5/f0f0/e6e6\007");
        // Combined query.
        assertEnteringStringGivesResponse("\033]10;?;?\007", "\033]10;rgb:ffff/ffff/ffff\007\033]11;rgb:f5f5/f0f0/e6e6\007");
        // Palette query.
        mTerminal.mColors.mCurrentColors[1] = 0xFFFF0000;
        assertEnteringStringGivesResponse("\033]4;1;?\007", "\033]4;1;rgb:ffff/0000/0000\007");
    }

    // ---- SGR sub parameters ----

    public void testUnderlineStylesAndColour() {
        withTerminalSized(10, 2);
        enterString("\033[4:3mA\033[4:0mB\033[4mC\033[24mD");
        assertLineIs(0, "ABCD      ");
        assertEquals(TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE, effectAt(0, 0) & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE);
        assertEquals(0, effectAt(0, 1) & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE);
        assertEquals(TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE, effectAt(0, 2) & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE);
        assertEquals(0, effectAt(0, 3) & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE);
    }

    public void testUnderlineColourDoesNotCorruptForeground() {
        withTerminalSized(10, 2);
        // Colon forms with and without empty colour space id, then a semicolon form, then bold afterwards.
        enterString("\033[4:3;58:2::255:0:0;1mA");
        assertForegroundColorAt(0, 0, TextStyle.COLOR_INDEX_FOREGROUND);
        assertTrue((effectAt(0, 0) & TextStyle.CHARACTER_ATTRIBUTE_BOLD) != 0);
        enterString("\033[0;58:2:0:255:0;31mB");
        assertForegroundColorAt(0, 1, 1);
        enterString("\033[0;58;5;196;32mC");
        assertForegroundColorAt(0, 2, 2);
        enterString("\033[59mD");
        assertLineIs(0, "ABCD      ");
    }

    public void testColonTrueColour() {
        withTerminalSized(10, 2);
        enterString("\033[38:2::10:20:30;48:2:40:50:60mA");
        assertForegroundColorAt(0, 0, 0xFF0A141E);
        assertBackgroundColorAt(0, 0, 0xFF28323C);
        enterString("\033[38:5:196mB");
        assertForegroundColorAt(0, 1, 196);
        enterString("\033[38;2;1;2;3mC");
        assertForegroundColorAt(0, 2, 0xFF010203);
    }

    // ---- Kitty keyboard protocol and friends are ignored silently ----

    public void testKittyKeyboardSequencesIgnoredWithoutGarbage() {
        withTerminalSized(10, 2);
        enterString("\033[?u");           // query
        enterString("\033[>1u");          // push
        enterString("\033[<u");           // pop
        enterString("\033[=5;1u");        // set
        enterString("\033[>4;2m");        // modifyOtherKeys
        enterString("\033[?2031h");       // colour scheme notifications
        enterString("\033[?996n");        // colour scheme query
        enterString("ok");
        assertLinesAre("ok        ", "          ");
        assertEquals("", mOutput.getOutputAndClear());
    }

    // ---- Runtime colours ----

    public void testSetDefaultColors() {
        int[] saved = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        try {
            withTerminalSized(10, 2);
            int[] ansi = new int[16];
            for (int i = 0; i < 16; i++) ansi[i] = 0x010101 * i;
            TerminalColors.setDefaultColors(0x112233, 0xF0F0F0, 0x445566, ansi);
            mTerminal.mColors.reset();
            assertColor(TextStyle.COLOR_INDEX_FOREGROUND, 0xFF112233);
            assertColor(TextStyle.COLOR_INDEX_BACKGROUND, 0xFFF0F0F0);
            assertColor(TextStyle.COLOR_INDEX_CURSOR, 0xFF445566);
            assertColor(5, 0xFF050505);
            assertColor(15, 0xFF0F0F0F);
            assertEnteringStringGivesResponse("\033]11;?\007", "\033]11;rgb:f0f0/f0f0/f0f0\007");
        } finally {
            System.arraycopy(saved, 0, TerminalColors.COLOR_SCHEME.mDefaultColors, 0, saved.length);
        }
    }

    private int effectAt(int row, int col) {
        return TextStyle.decodeEffect(getStyleAt(row, col));
    }
}
