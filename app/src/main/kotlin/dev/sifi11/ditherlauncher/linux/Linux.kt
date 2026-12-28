package dev.sifi11.ditherlauncher.linux

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.StatFs
import android.system.Os
import dev.sifi11.ditherlauncher.Keepalive
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.security.MessageDigest
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface LinuxState {
    data object Missing : LinuxState
    /** [fraction] is null while the step can't tell how far along it is. */
    data class Working(val step: String, val fraction: Float?, val detail: String = "") : LinuxState
    data object Ready : LinuxState
    data class Failed(val step: String, val message: String) : LinuxState
}

/** The launcher's Ubuntu: installing it, keeping its launcher-owned files current, and running in it. */
class Linux(private val context: Context, private val scope: CoroutineScope, private val saver: () -> Boolean) {
    val paths = GuestPaths(context)
    val proot = Proot(paths)
    val guest = Guest(paths, proot)

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<LinuxState> = _state.asStateFlow()

    /** The last lines of what setup printed, for the details view. */
    private val _log = MutableStateFlow("")
    val log: StateFlow<String> = _log.asStateFlow()

    private val lock = Mutex()
    private var job: Job? = null

    val ready get() = _state.value == LinuxState.Ready
    private val stageFile get() = paths.host("/etc/dither/stage")

    private fun initialState(): LinuxState =
        if (File(paths.root, "etc/dither/stage").takeIf { it.exists() }?.readText()?.trim() == STAGE_DONE) LinuxState.Ready
        else LinuxState.Missing

    /** Installs (or finishes installing) Ubuntu. Safe to call again: completed steps are skipped. */
    fun install(): Job = synchronized(this) {
        job?.takeIf { it.isActive }?.let { return it }
        scope.launch(Dispatchers.IO) {
            val hold = Keepalive.hold("Setting up Ubuntu")
            try { lock.withLock {
                var step = "Preparing"
                try {
                    val stage = stageFile.takeIf { it.exists() }?.readText()?.trim()
                    if (stage == null) {
                        step = "Downloading Ubuntu"
                        val archive = download()
                        step = "Unpacking Ubuntu"
                        unpack(archive)
                        archive.delete()
                    }
                    configure()
                    if (stage == null || stage == STAGE_UNPACKED) {
                        step = "Installing the base system"
                        provision("/usr/local/lib/dither/provision-base.sh", step)
                        mark(STAGE_BASE)
                    }
                    if (stage != STAGE_DONE) {
                        step = "Installing the Linux display"
                        provision("/usr/local/lib/dither/provision-display.sh", step)
                        mark(STAGE_DONE)
                    }
                    _state.value = LinuxState.Ready
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) {
                        _state.value = initialState()
                        throw e
                    }
                    appendLog("\n${e.javaClass.simpleName}: ${e.message}\n")
                    _state.value = LinuxState.Failed(step, e.message ?: e.javaClass.simpleName)
                }
            } } finally {
                hold.release()
            }
        }.also { job = it }
    }

    /** Runs the base setup again over the existing system, keeping everything the user installed. */
    fun repair(): Job {
        if (stageFile.exists()) stageFile.writeText(STAGE_UNPACKED)
        _state.value = LinuxState.Working("Repairing", null)
        return install()
    }

    /** Deletes Ubuntu and everything in it. */
    suspend fun erase() = withContext(Dispatchers.IO) {
        job?.cancel()
        lock.withLock {
            _state.value = LinuxState.Working("Removing Ubuntu", null)
            deleteTree(paths.root)
            _log.value = ""
            _state.value = LinuxState.Missing
        }
    }

    /** Rewrites what the launcher owns inside Ubuntu: DNS, users, scripts. Cheap; done at every start. */
    fun configure() {
        if (!paths.root.isDirectory) return
        proot.writeFakeProc()
        paths.run.mkdirs()
        Os.chmod(paths.run.path, 0x1C0)
        File(paths.root, "tmp").apply { mkdirs(); Os.chmod(path, 0x3FF or 0x200) }

        etc("resolv.conf", resolvConf())
        etc("hosts", "127.0.0.1 localhost dither\n::1 localhost ip6-localhost ip6-loopback\n")
        etc("hostname", "dither\n")
        users()
        asset("guest/etc/sudoers", "/etc/sudoers.d/dither", 0x120)
        asset("guest/etc/apt.conf", "/etc/apt/apt.conf.d/99dither", 0x1A4)
        asset("guest/etc/dpkg.cfg", "/etc/dpkg/dpkg.cfg.d/99dither", 0x1A4)
        asset("guest/etc/profile.sh", "/etc/profile.d/dither.sh", 0x1A4)
        asset("guest/etc/openbox.xml", "/etc/dither/openbox.xml", 0x1A4)
        // Chromium has to run without its sandbox here; the policy drops the bar that warns about it.
        asset("guest/etc/chromium.sh", "/etc/chromium.d/dither", 0x1A4)
        asset("guest/etc/chromium-policy.json", "/etc/chromium/policies/managed/dither.json", 0x1A4)
        // Only files: a stray folder (a Python __pycache__, say) would stop everything after it being copied.
        context.assets.list("guest/bin")!!.filter { context.assets.list("guest/bin/$it").isNullOrEmpty() }
            .forEach { asset("guest/bin/$it", "/usr/local/bin/$it", 0x1ED) }
        context.assets.list("guest/lib")!!.forEach { asset("guest/lib/$it", "/usr/local/lib/dither/$it", 0x1ED) }

        configureSaver()

        val home = paths.home
        if (!home.exists()) {
            home.mkdirs()
            listOf(".bashrc", ".profile").forEach { name ->
                paths.host("/etc/skel/$name").takeIf { it.exists() }?.copyTo(File(home, name))
            }
        }
        listOf(".local/bin", ".config/dither", "work").forEach { File(home, it).mkdirs() }
        File(home, ".npmrc").takeIf { !it.exists() }?.writeText("prefix=\${HOME}/.local\nfund=false\nupdate-notifier=false\n")
        File(home, ".config/dither/env").apply { if (!exists()) writeText("# KEY=value lines, loaded by every shell and agent.\n"); Os.chmod(path, 0x180) }
    }

    /**
     * Android's Battery Saver inside Ubuntu: GTK apps, and pages in browsers, are asked not to animate, and
     * Firefox draws 30 times a second, as often as the display then shows it. profile.sh, gui.sh and chromium.sh look for the folder.
     */
    @Synchronized
    fun configureSaver() {
        if (!paths.root.isDirectory) return
        val dir = paths.host(SAVER)
        val policy = paths.host(FIREFOX_POLICY)
        val ours = context.assets.open("guest/etc/firefox-saver.json").use { it.readBytes() }
        val mine = policy.exists() && policy.readBytes().contentEquals(ours)
        if (saver()) {
            listOf("gtk-3.0", "gtk-4.0").forEach { asset("guest/etc/gtk-saver.ini", "$SAVER/$it/settings.ini", 0x1A4) }
            // Policies the user wrote stay theirs.
            if (!policy.exists()) asset("guest/etc/firefox-saver.json", FIREFOX_POLICY, 0x1A4)
        } else {
            deleteTree(dir)
            if (mine) policy.delete()
        }
    }

    private fun users() {
        val passwd = paths.host("/etc/passwd")
        if (!passwd.exists()) return
        fun rewrite(file: File, line: String, mode: Int = 0x1A4) {
            val name = line.substringBefore(':')
            val id = line.split(':').getOrNull(2)
            val kept = file.readLines().filter {
                val parts = it.split(':')
                parts[0] != name && !(file.name != "shadow" && id != null && parts.getOrNull(2) == id)
            }
            file.writeText((kept + line).joinToString("\n", postfix = "\n"))
            Os.chmod(file.path, mode)
        }
        rewrite(passwd, "dither:x:1000:1000:Dither:/home/dither:/bin/bash")
        // An empty password, not a locked one: sudo asks for none, and anything that does ask takes Enter.
        rewrite(paths.host("/etc/shadow"), "dither::20000:0:99999:7:::", 0x1A0)
        val group = paths.host("/etc/group")
        rewrite(group, "dither:x:1000:")
        // The app's real Android groups show up in `id`; give them names so tools don't complain.
        val known = group.readLines().mapNotNull { it.split(':').getOrNull(2) }.toSet()
        val extra = runCatching {
            File("/proc/self/status").readLines().first { it.startsWith("Groups:") }.substringAfter(':').trim().split(Regex("\\s+"))
        }.getOrDefault(emptyList()).plus(Os.getgid().toString()).filter { it.isNotEmpty() }.filter { it !in known }.distinct()
        if (extra.isNotEmpty()) group.appendText(extra.joinToString("") { "aid_$it:x:$it:\n" })
        val lines = group.readLines().map { line ->
            val parts = line.split(':')
            if (parts[0] == "sudo" && "dither" !in parts.getOrElse(3) { "" }.split(',')) {
                "${parts[0]}:${parts[1]}:${parts[2]}:" + (parts.getOrElse(3) { "" }.split(',').filter { it.isNotEmpty() } + "dither").joinToString(",")
            } else line
        }
        group.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    private fun resolvConf(): String {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val servers = cm?.activeNetwork?.let { cm.getLinkProperties(it) }?.dnsServers.orEmpty()
            .sortedBy { if (it is Inet4Address) 0 else 1 }
            .mapNotNull { it.hostAddress?.substringBefore('%') }
        return (servers.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }).take(3).joinToString("") { "nameserver $it\n" }
    }

    /** Point the guest's DNS at the network the phone is using now. */
    fun refreshNetwork() {
        if (paths.root.isDirectory) etc("resolv.conf", resolvConf())
    }

    private fun etc(name: String, text: String) {
        val file = paths.host("/etc/$name")
        if (file.exists() && file.readText() == text) return
        file.delete() // resolv.conf is a symlink to systemd's in the base image.
        file.writeText(text)
        Os.chmod(file.path, 0x1A4)
    }

    private fun asset(asset: String, guestPath: String, mode: Int) {
        val file = paths.host(guestPath)
        file.parentFile!!.mkdirs()
        val bytes = context.assets.open(asset).use { it.readBytes() }
        if (!file.exists() || !file.readBytes().contentEquals(bytes)) {
            file.delete()
            file.writeBytes(bytes)
        }
        Os.chmod(file.path, mode)
    }

    private suspend fun download(): File = withContext(Dispatchers.IO) {
        val image = RootfsImage.forDevice()
        val free = StatFs(paths.base.path).availableBytes
        if (free < 3L shl 30) throw IOException("Ubuntu needs about 3 GB free; this phone has ${free shr 20} MB.")
        val file = File(context.cacheDir, image.file)
        val digest = MessageDigest.getInstance("SHA-256")
        var lastError: IOException? = null
        for (url in image.urls) {
            try {
                digest.reset()
                val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 30_000
                }
                connection.inputStream.use { input ->
                    val total = connection.contentLengthLong
                    file.outputStream().use { out ->
                        val buffer = ByteArray(128 * 1024)
                        var done = 0L
                        var shown = 0L
                        while (true) {
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            done += n
                            if (done - shown > 256 * 1024 || done == total) {
                                shown = done
                                _state.value = LinuxState.Working(
                                    "Downloading Ubuntu",
                                    if (total > 0) done.toFloat() / total else null,
                                    "${done shr 20} of ${total shr 20} MB",
                                )
                            }
                        }
                    }
                }
                val sum = digest.digest().joinToString("") { "%02x".format(it) }
                if (sum != image.sha256) throw IOException("The Ubuntu download is damaged (checksum mismatch); try again.")
                return@withContext file
            } catch (e: IOException) {
                lastError = e
                appendLog("Download from $url failed: ${e.message}\n")
            }
        }
        throw lastError ?: IOException("Couldn't download Ubuntu")
    }

    private suspend fun unpack(archive: File) = withContext(Dispatchers.IO) {
        deleteTree(paths.root)
        val staging = File(paths.base, "ubuntu.partial")
        deleteTree(staging)
        var count = 0
        val total = 3400f // entries in the base image, for an approximate bar.
        GZIPInputStream(archive.inputStream().buffered(1 shl 16), 1 shl 16).use { input ->
            TarExtractor(staging).extract(input) { name ->
                if (++count % 64 == 0) {
                    ensureActive()
                    _state.value = LinuxState.Working("Unpacking Ubuntu", (count / total).coerceAtMost(0.99f), name)
                }
            }
        }
        if (!staging.renameTo(paths.root)) throw IOException("Couldn't move Ubuntu into place")
        mark(STAGE_UNPACKED)
    }

    private suspend fun provision(script: String, step: String) {
        _state.value = LinuxState.Working(step, null)
        var current = step
        val result = guest.run(
            listOf("/bin/bash", script),
            GuestUser.Root,
            "/root",
            mapOf("DITHER_TZ" to TimeZone.getDefault().id),
        ) { text ->
            appendLog(text)
            text.lineSequence().forEach { line ->
                if (line.startsWith("::step:: ")) current = line.removePrefix("::step:: ").trim()
            }
            val last = plainText(_log.value).lineSequence().lastOrNull { it.isNotBlank() && !it.startsWith("::") }.orEmpty()
            _state.value = LinuxState.Working(current, null, last.take(120))
        }
        if (!result.ok) {
            val tail = plainText(result.output).lines().filter { it.isNotBlank() }.takeLast(3).joinToString("\n")
            throw IOException("$current failed (exit ${result.code}).\n$tail")
        }
    }

    private fun mark(stage: String) {
        stageFile.parentFile!!.mkdirs()
        stageFile.writeText(stage)
    }

    private fun appendLog(text: String) {
        val next = _log.value + text
        _log.value = if (next.length > 64_000) next.takeLast(48_000) else next
    }

    companion object {
        private const val SAVER = "/etc/dither/saver"
        private const val FIREFOX_POLICY = "/etc/firefox/policies/policies.json"
        const val STAGE_UNPACKED = "unpacked"
        const val STAGE_BASE = "base"
        const val STAGE_DONE = "ready"

        /** Deletes without following symlinks: a guest link to / must not take Android's files with it. */
        fun deleteTree(file: File) {
            val stat = runCatching { Os.lstat(file.path) }.getOrNull() ?: return
            if (android.system.OsConstants.S_ISDIR(stat.st_mode)) {
                runCatching { Os.chmod(file.path, 0x1C0) }
                file.list()?.forEach { deleteTree(File(file, it)) }
            }
            file.delete()
        }
    }
}

/** Ubuntu 24.04 LTS base images, checked against the SHA-256 sums Canonical publishes. */
class RootfsImage(val file: String, val sha256: String) {
    val urls get() = listOf(
        "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/$file",
        "https://cdimage.ubuntu.com/ubuntu-base/releases/noble/release/$file",
    )

    companion object {
        fun forDevice(): RootfsImage = when (Build.SUPPORTED_64_BIT_ABIS.firstOrNull()) {
            "arm64-v8a" -> RootfsImage("ubuntu-base-24.04.5-base-arm64.tar.gz", "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2")
            "x86_64" -> RootfsImage("ubuntu-base-24.04.5-base-amd64.tar.gz", "e77b6f10c2590cef872b33ee9f635a0e3fd1f57fb074c0e52b5c7f56147a0c86")
            else -> throw IOException("Ubuntu needs a 64-bit ARM or x86 phone.")
        }
    }
}
