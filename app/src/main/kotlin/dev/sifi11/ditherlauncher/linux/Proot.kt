package dev.sifi11.ditherlauncher.linux

import android.content.Context
import android.os.Build
import java.io.File

/** Who a command runs as inside Ubuntu. Both are the app's own Android user underneath. */
enum class GuestUser(val uid: Int, val home: String, val login: String) {
    Root(0, "/root", "root"),
    Dither(1000, "/home/dither", "dither"),
}

/** A program ready to be started by Android: absolute executable, full argv, environment. */
class Launch(val executable: String, val argv: List<String>, val env: Map<String, String>)

/** Where Ubuntu lives on the phone. */
class GuestPaths(context: Context) {
    val base: File = context.filesDir
    val root = File(base, "ubuntu")
    /** Sockets shared with the guest, where it sees them as [GUEST_RUN]. Kept short: socket paths are limited to 108 bytes. */
    val run = File(base, "run")
    val fakeProc = File(base, "proc")
    val home = File(root, GuestUser.Dither.home)
    val nativeLibs = File(context.applicationInfo.nativeLibraryDir)
    val prootTmp = File(context.cacheDir, "proot")

    /** The host file behind an absolute guest path. Does not follow guest symlinks. */
    fun host(guestPath: String): File = File(root, guestPath.trimStart('/'))

    /** The root as the host may spell it: /data/user/0/<pkg> and /data/data/<pkg> are the same place. */
    private val rootSpellings = listOf(root.path, root.canonicalPath, root.path.replace("/data/user/0/", "/data/data/")).distinct()

    /**
     * A symlink target as the guest sees it. proot's hard-link emulation (link2symlink) writes
     * symlinks that hold host paths into the rootfs; those map back to guest paths here.
     */
    fun guestTarget(target: String): String {
        for (prefix in rootSpellings) {
            if (target == prefix) return "/"
            if (target.startsWith("$prefix/")) return target.removePrefix(prefix)
        }
        return target
    }

    companion object {
        const val GUEST_RUN = "/run/dither"
    }
}

/** Builds command lines that enter Ubuntu through proot. */
class Proot(private val paths: GuestPaths) {
    private val machine = if (Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "x86_64") "x86_64" else "aarch64"

    /**
     * [command] inside Ubuntu. The guest environment starts empty apart from what is listed here,
     * so nothing of Android's leaks in (LD_PRELOAD, LD_LIBRARY_PATH, ANDROID_*).
     */
    fun launch(
        command: List<String>,
        user: GuestUser = GuestUser.Dither,
        cwd: String = user.home,
        env: Map<String, String> = emptyMap(),
    ): Launch {
        paths.prootTmp.mkdirs()
        paths.run.mkdirs()
        val guestEnv = linkedMapOf(
            "HOME" to user.home,
            "USER" to user.login,
            "LOGNAME" to user.login,
            "SHELL" to "/bin/bash",
            "PATH" to "${user.home}/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG" to "C.UTF-8",
            "TERM" to "xterm-256color",
            "COLORTERM" to "truecolor",
            "TMPDIR" to "/tmp",
            "XDG_RUNTIME_DIR" to "/tmp/runtime-${user.login}",
            "BROWSER" to "xdg-open",
            "DISPLAY" to ":1",
            "XAUTHORITY" to "/home/dither/.Xauthority",
            "DITHER_LAUNCHER" to "1",
        )
        // Firefox under proot: its sandboxes can't start (as Chromium's can't), and its tabs crash on
        // shared memory they expect to be sealed, which proot keeps the main process from doing.
        FIREFOX_ENV.forEach { guestEnv[it] = "1" }
        guestEnv.putAll(env)

        val argv = buildList {
            add(File(paths.nativeLibs, "libproot.so").path)
            add("--kill-on-exit")
            add("--link2symlink") // SELinux refuses hard links, which dpkg, npm and git all use.
            add("--sysvipc")
            add("-L")
            add("--kernel-release=\\Linux\\dither\\6.17.0-dither\\#1 SMP PREEMPT_DYNAMIC\\$machine\\localdomain\\-1\\")
            add("--change-id=${user.uid}:${user.uid}")
            add("--rootfs=${paths.root.path}")
            add("--cwd=$cwd")
            listOf("/dev", "/proc", "/sys").forEach { add("--bind=$it") }
            add("--bind=/dev/urandom:/dev/random")
            add("--bind=/proc/self/fd:/dev/fd")
            add("--bind=${paths.host("/tmp").path}:/dev/shm")
            add("--bind=${paths.run.path}:${GuestPaths.GUEST_RUN}")
            // Android hides these from apps; plenty of programs give up without them.
            FAKE_PROC.keys.forEach { name ->
                if (!File("/proc/$name").canRead()) add("--bind=${File(paths.fakeProc, name).path}:/proc/$name")
            }
            add("/usr/bin/env")
            add("-i")
            guestEnv.forEach { (k, v) -> add("$k=$v") }
            addAll(command)
        }
        return Launch(
            argv.first(),
            argv,
            mapOf(
                "PROOT_LOADER" to File(paths.nativeLibs, "libproot_loader.so").path,
                "PROOT_TMP_DIR" to paths.prootTmp.path,
                "LD_LIBRARY_PATH" to paths.nativeLibs.path,
                "PATH" to "/system/bin",
                "HOME" to paths.base.path,
            ),
        )
    }

    fun writeFakeProc() {
        paths.fakeProc.mkdirs()
        FAKE_PROC.forEach { (name, text) -> File(paths.fakeProc, name).writeText(text) }
    }

    private companion object {
        val FIREFOX_ENV = listOf(
            "MOZ_SHM_NO_SEALS",
            "MOZ_DISABLE_CONTENT_SANDBOX",
            "MOZ_DISABLE_GMP_SANDBOX",
            "MOZ_DISABLE_RDD_SANDBOX",
            "MOZ_DISABLE_SOCKET_PROCESS_SANDBOX",
            "MOZ_DISABLE_UTILITY_SANDBOX",
        )

        val FAKE_PROC = mapOf(
            "loadavg" to "0.12 0.07 0.02 2/165 765\n",
            "uptime" to "124.08 932.80\n",
            "version" to "Linux version 6.17.0-dither (dither@launcher) (gcc 13.3.0) #1 SMP PREEMPT_DYNAMIC\n",
            "stat" to buildString {
                val cores = Runtime.getRuntime().availableProcessors()
                append("cpu  ${1957 * cores} 0 ${2877 * cores} ${93280 * cores} ${262 * cores} ${342 * cores} ${254 * cores} 0 0 0\n")
                repeat(cores) { append("cpu$it 1957 0 2877 93280 262 342 254 0 0 0\n") }
                append("intr 127541 38 290 0 0 0 0 4 0 1 0 0\nctxt 140223\nbtime 1765929600\nprocesses 772\n")
                append("procs_running 2\nprocs_blocked 0\nsoftirq 75663 0 5903 6 25375 10774 0 243 11685 0 21677\n")
            },
            "vmstat" to "nr_free_pages 1743136\nnr_zone_inactive_anon 179281\nnr_zone_active_anon 7183\npgpgin 890508\npgpgout 0\npswpin 0\npswpout 0\n",
        )
    }
}
