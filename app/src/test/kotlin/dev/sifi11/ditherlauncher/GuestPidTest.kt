package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.linux.pidIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuestPidTest {
    @Test fun readsThePidAProcessNamesItselfWith() {
        assertEquals(18472, pidIn("Process[pid=18472, hasExited=false]"))
        assertEquals(18472, pidIn("Process[pid=18472, exitValue=\"not exited\"]"))
    }

    /** Signalling pid 0, 1 or a guess would hit something else. */
    @Test fun refusesAnythingElse() {
        assertNull(pidIn("java.lang.UNIXProcess@1b2c6ec2"))
        assertNull(pidIn("Process[pid=0, hasExited=false]"))
        assertNull(pidIn("Process[pid=1, hasExited=false]"))
    }
}
