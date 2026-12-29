package dev.sifi11.ditherlauncher.apps

import androidx.compose.runtime.mutableStateMapOf
import dev.sifi11.ditherlauncher.Keepalive
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.linux.GuestFs
import dev.sifi11.ditherlauncher.linux.GuestUser
import dev.sifi11.ditherlauncher.linux.Linux
import dev.sifi11.ditherlauncher.linux.plainText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class LinuxKind { Gui, Tui, Dev }

/** A Linux program the launcher can install in one tap. [check] is a guest path that exists once it's installed. */
class LinuxPackage(val id: String, val name: String, val summary: String, val kind: LinuxKind, val check: String, val script: String)

/** What tapping Open on an installed package does. */
sealed interface LaunchTarget {
    data class App(val entry: AppEntry.Linux) : LaunchTarget
    /** A command line for a terminal tab, or with [gui] for the Linux display. */
    data class Command(val command: String, val label: String, val gui: Boolean = false) : LaunchTarget
}

sealed interface PackageStatus {
    data object Absent : PackageStatus
    data class Working(val log: String) : PackageStatus
    data object Installed : PackageStatus
    data class Failed(val log: String) : PackageStatus
}

/** Curated Linux apps, plus anything from Ubuntu's archive by name. Installs run as root. */
class LinuxStore(private val linux: Linux, private val apps: Apps, private val scope: CoroutineScope) {
    val status = mutableStateMapOf<String, PackageStatus>()
    private val fs = GuestFs(linux.paths)
    private val queue = Mutex()

    val catalog = listOf(
        apt("firefox", "Firefox", "Mozilla's browser, from Mozilla's own package archive", LinuxKind.Gui, "/usr/lib/firefox/firefox") {
            """
            install -d -m 0755 /etc/apt/keyrings
            curl -fsSL https://packages.mozilla.org/apt/repo-signing-key.gpg -o /etc/apt/keyrings/packages.mozilla.org.asc
            echo "deb [signed-by=/etc/apt/keyrings/packages.mozilla.org.asc] https://packages.mozilla.org/apt mozilla main" >/etc/apt/sources.list.d/mozilla.list
            printf 'Package: *\nPin: origin packages.mozilla.org\nPin-Priority: 1000\n' >/etc/apt/preferences.d/mozilla
            apt-get update
            apt-get install -y firefox
            """
        },
        // Ubuntu's chromium-browser is a stub for the snap, and that snap now needs Ubuntu 26.04's
        // libraries. xtradeb builds Chromium for 24.04 (arm64 and amd64); only Chromium is taken from there.
        // Its --no-sandbox comes from /etc/chromium.d/dither, which Linux.configure() keeps in place.
        apt("chromium", "Chromium", "The open-source browser Chrome is built on; runs without its sandbox here", LinuxKind.Gui, "/usr/bin/chromium") {
            """
            install -d -m 0755 /etc/apt/keyrings
            curl -fsSL 'https://keyserver.ubuntu.com/pks/lookup?op=get&search=0x5301FA4FD93244FBC6F6149982BB6851C64F6880' | gpg --dearmor --yes -o /etc/apt/keyrings/xtradeb.gpg
            echo "deb [signed-by=/etc/apt/keyrings/xtradeb.gpg] https://ppa.launchpadcontent.net/xtradeb/apps/ubuntu noble main" >/etc/apt/sources.list.d/xtradeb-apps.list
            printf 'Package: *\nPin: release o=LP-PPA-xtradeb-apps\nPin-Priority: 100\n\nPackage: chromium chromium-*\nPin: release o=LP-PPA-xtradeb-apps\nPin-Priority: 1000\n' >/etc/apt/preferences.d/xtradeb-chromium
            apt-get update
            apt-get install -y chromium
            """
        },
        apt("code", "Visual Studio Code", "Microsoft's editor; runs without its sandbox here", LinuxKind.Gui, "/usr/bin/code") {
            """
            install -d -m 0755 /etc/apt/keyrings
            curl -fsSL https://packages.microsoft.com/keys/microsoft.asc | gpg --dearmor --yes -o /etc/apt/keyrings/microsoft.gpg
            echo "deb [signed-by=/etc/apt/keyrings/microsoft.gpg] https://packages.microsoft.com/repos/code stable main" >/etc/apt/sources.list.d/vscode.list
            apt-get update
            apt-get install -y code
            # proot has no user namespaces for Chromium's sandbox.
            sed -i 's|^Exec=/usr/share/code/code|Exec=/usr/share/code/code --no-sandbox|' /usr/share/applications/code*.desktop
            """
        },
        apt("mousepad", "Mousepad", "A simple text editor", LinuxKind.Gui, "/usr/bin/mousepad"),
        apt("thunar", "Thunar", "Browse Ubuntu's files", LinuxKind.Gui, "/usr/bin/thunar"),
        apt("gimp", "GIMP", "Edit images", LinuxKind.Gui, "/usr/bin/gimp"),
        apt("inkscape", "Inkscape", "Vector drawing", LinuxKind.Gui, "/usr/bin/inkscape"),
        apt("libreoffice", "LibreOffice", "Documents, spreadsheets and slides (large)", LinuxKind.Gui, "/usr/bin/libreoffice") {
            "apt-get install -y --no-install-recommends libreoffice-writer libreoffice-calc libreoffice-impress libreoffice-gtk3"
        },
        apt("ristretto", "Ristretto", "Look at images", LinuxKind.Gui, "/usr/bin/ristretto"),
        apt("galculator", "Galculator", "A scientific calculator", LinuxKind.Gui, "/usr/bin/galculator"),
        apt("neovim", "Neovim", "The extensible Vim", LinuxKind.Tui, "/usr/bin/nvim"),
        apt("btop", "btop", "See what's using the CPU and memory", LinuxKind.Tui, "/usr/bin/btop"),
        apt("mc", "Midnight Commander", "A two-pane file manager", LinuxKind.Tui, "/usr/bin/mc"),
        apt("ncdu", "ncdu", "Find what's taking up space", LinuxKind.Tui, "/usr/bin/ncdu"),
        apt("w3m", "w3m", "Browse the web in the terminal", LinuxKind.Tui, "/usr/bin/w3m"),
        apt("neofetch", "Neofetch", "Show off the system", LinuxKind.Tui, "/usr/bin/neofetch"),
        apt("build-essential", "Build tools", "gcc, g++ and make, for compiling", LinuxKind.Dev, "/usr/bin/gcc"),
        apt("golang-go", "Go", "The Go toolchain", LinuxKind.Dev, "/usr/bin/go"),
        LinuxPackage("rustup", "Rust", "rustup with the stable toolchain, for the dither user", LinuxKind.Dev, "/home/dither/.cargo/bin/cargo",
            "sudo -u dither -H bash -lc 'curl --proto =https --tlsv1.2 -sSf https://sh.rustup.rs | sh -s -- -y --profile minimal'"),
        apt("gh", "GitHub CLI", "gh, for issues and pull requests", LinuxKind.Dev, "/usr/bin/gh"),
        apt("sqlite3", "SQLite", "The sqlite3 shell", LinuxKind.Dev, "/usr/bin/sqlite3"),
    )

    private fun apt(id: String, name: String, summary: String, kind: LinuxKind, check: String, script: (() -> String)? = null) =
        LinuxPackage(id, name, summary, kind, check, script?.invoke()?.trimIndent() ?: "apt-get install -y $id")

    fun refresh() {
        if (!linux.ready) return
        catalog.forEach { if (status[it.id] !is PackageStatus.Working) status[it.id] = if (fs.exists(it.check)) PackageStatus.Installed else PackageStatus.Absent }
    }

    fun install(pkg: LinuxPackage) = run(pkg.id, pkg.name, pkg.script)

    /**
     * The catalogue entry to use for an archive package: Ubuntu's firefox and chromium-browser
     * are stubs for snaps, which the catalogue installs from their makers' own archives instead.
     */
    private fun curated(name: String): LinuxPackage? =
        catalog.firstOrNull { it.id == (aliases[name] ?: name) }?.takeIf { it.script != "apt-get install -y ${it.id}" }

    /** Any package from Ubuntu's archive, by name. */
    fun installApt(name: String) {
        curated(name)?.let { return install(it) }
        aptName(name)?.let { run(it, it, "apt-get install -y $it") }
    }

    /**
     * A snap from the Snap Store. There's no snapd under proot: Ubuntu's `snap` here is the launcher's
     * own (assets/guest/bin/snap), which unpacks the snap and its base and runs it unconfined.
     */
    fun installSnap(name: String) = snapName(name)?.let { run(snapKey(it), it, "snap install $it", retryAfterUpdate = false) }

    fun removeSnap(name: String) = snapName(name)?.let { run(snapKey(it), it, "snap remove $it", retryAfterUpdate = false, removing = true) }

    fun remove(pkg: LinuxPackage) = run(pkg.id, pkg.name, "apt-get remove -y ${pkg.id.takeIf { it != "rustup" } ?: ""} || true")

    /**
     * Removes the package a drawer entry came from, snap or apt, and with it the entry. Says so if
     * the entry belongs to no package, as with one written by hand into ~/.local/share/applications.
     */
    fun uninstall(entry: AppEntry.Linux) {
        scope.launch {
            when (val owner = owner(entry)) {
                null -> UiBus.send(UiEvent.Toast("${entry.label} isn't from a package, so it can't be uninstalled here"))
                is Owner.Snap -> {
                    UiBus.send(UiEvent.Toast("Uninstalling ${entry.label}"))
                    run(snapKey(owner.name), entry.label, "snap remove ${owner.name}", retryAfterUpdate = false, removing = true, announce = true)
                }
                is Owner.Apt -> {
                    UiBus.send(UiEvent.Toast("Uninstalling ${entry.label}"))
                    run(owner.name, entry.label, "apt-get remove -y ${owner.name}", retryAfterUpdate = false, removing = true, announce = true)
                }
            }
        }
    }

    private sealed interface Owner {
        data class Snap(val name: String) : Owner
        data class Apt(val name: String) : Owner
    }

    /** The package that installed an entry's .desktop file: the last one by [DesktopEntries.dirs], as the drawer lists it. */
    private suspend fun owner(entry: AppEntry.Linux): Owner? {
        val path = withContext(Dispatchers.IO) {
            DesktopEntries.dirs.lastOrNull { fs.exists("$it/${entry.id}.desktop") }?.let { "$it/${entry.id}.desktop" }
        } ?: return null
        if (path.startsWith(DesktopEntries.SNAP_DIR)) return snapName(entry.id.substringBefore('_'))?.let { Owner.Snap(it) }
        // "pkg: /path", or "pkg:arm64: /path", or "a, b: /path" for a file more than one package ships.
        val result = linux.guest.run(listOf("dpkg-query", "-S", path))
        if (!result.ok) return null
        val name = result.output.lineSequence().firstOrNull { it.trimEnd().endsWith(": $path") }
            ?.substringBefore(": ")?.split(',')?.first()?.trim()?.substringBefore(':')
        return name?.let { aptName(it) }?.let { Owner.Apt(it) }
    }

    fun aptInstalled(name: String) = fs.exists("/var/lib/dpkg/info/$name.list") || arches.any { fs.exists("/var/lib/dpkg/info/$name:$it.list") }

    fun snapInstalled(name: String) = fs.exists("/snap/$name/current/meta/snap.yaml")

    /** Status of a search result, which unlike the catalogue isn't kept up to date by [refresh]. */
    fun aptStatus(name: String): PackageStatus {
        curated(name)?.let { pkg -> return status[pkg.id] ?: if (fs.exists(pkg.check)) PackageStatus.Installed else PackageStatus.Absent }
        return status[name]?.takeIf { it !is PackageStatus.Absent }
            ?: if (aptInstalled(name)) PackageStatus.Installed else PackageStatus.Absent
    }

    fun snapStatus(name: String): PackageStatus = status[snapKey(name)]?.takeIf { it !is PackageStatus.Absent }
        ?: if (snapInstalled(name)) PackageStatus.Installed else PackageStatus.Absent

    /** Runs a script that installs something for the dither user rather than for all of Ubuntu, in the same queue. */
    fun runAsUser(id: String, name: String, script: String, removing: Boolean = false) =
        run(id, name, "export PATH=\"\$HOME/.local/bin:\$PATH\"\n${script.trimIndent()}", retryAfterUpdate = false, removing = removing, user = GuestUser.Dither)

    /** With [announce], says how it went in a toast, for a job started from somewhere that shows no status. */
    private fun run(id: String, name: String, script: String, retryAfterUpdate: Boolean = true, removing: Boolean = false, announce: Boolean = false, user: GuestUser = GuestUser.Root) {
        if (status[id] is PackageStatus.Working) return
        status[id] = PackageStatus.Working("Waiting for the last install to finish")
        scope.launch(Dispatchers.IO) {
            val hold = Keepalive.hold("Installing $name")
            val log = StringBuilder()
            try {
                queue.withLock {
                    // A stale package list is the usual reason an install can't find a package.
                    val retry = if (retryAfterUpdate) " || { apt-get update && $script; }" else ""
                    val result = linux.guest.shell(
                        "set -e\nexport DEBIAN_FRONTEND=noninteractive PATH=/snap/bin:\$PATH\n$script$retry",
                        user, user.home,
                    ) { text ->
                        log.append(text)
                        status[id] = PackageStatus.Working(plainText(log.takeLast(3000).toString()))
                    }
                    status[id] = if (!result.ok) PackageStatus.Failed(plainText(log.takeLast(3000).toString()))
                        else if (removing) PackageStatus.Absent else PackageStatus.Installed
                    if (announce) UiBus.send(UiEvent.Toast(when {
                        !result.ok -> "Couldn't ${if (removing) "uninstall" else "install"} $name"
                        removing -> "Uninstalled $name"
                        else -> "Installed $name"
                    }))
                }
            } finally {
                hold.release()
                if (status[id] is PackageStatus.Working) status[id] = PackageStatus.Absent
                withContext(Dispatchers.Main) {
                    refresh()
                    apps.reloadLinux()
                }
            }
        }
    }

    /**
     * How to open what a package installed: the program's own entry in the app drawer when it has a
     * .desktop file, else its command in a terminal tab. Null if it installed nothing to run.
     */
    suspend fun launchTarget(name: String, snap: Boolean): LaunchTarget? {
        if (!snap) curated(name)?.let { return launchTarget(it) }
        return packageTarget(name, snap)
    }

    private suspend fun packageTarget(name: String, snap: Boolean): LaunchTarget? = withContext(Dispatchers.IO) {
        val files = if (snap) {
            val desktop = fs.resolve("/var/lib/snapd/desktop/applications")?.listFiles()
                ?.filter { it.name.startsWith("${name}_") && it.name.endsWith(".desktop") }?.map { "/var/lib/snapd/desktop/applications/${it.name}" }.orEmpty()
            val bins = fs.resolve("/snap/bin")?.listFiles()?.map { it.name }
                ?.filter { it == name || it.startsWith("$name.") }?.map { "/snap/bin/$it" }.orEmpty()
            desktop + bins
        } else {
            arches.plus("").firstNotNullOfOrNull { arch -> fs.readText("/var/lib/dpkg/info/$name${if (arch.isEmpty()) "" else ":$arch"}.list") }
                ?.lines().orEmpty()
        }
        target(name, files)
    }

    /** The launch target for a catalogue entry: its desktop entry, or the program [LinuxPackage.check] names. */
    suspend fun launchTarget(pkg: LinuxPackage): LaunchTarget? =
        packageTarget(pkg.id, snap = false)
            ?: withContext(Dispatchers.Main) { apps.linuxApps.firstOrNull { it.label.contains(pkg.name, true) } }?.let { LaunchTarget.App(it) }
            ?: pkg.check.takeIf { fs.exists(it) && "/bin/" in it }?.let {
                when (pkg.kind) {
                    LinuxKind.Gui -> LaunchTarget.Command(it, pkg.name, gui = true)
                    LinuxKind.Tui -> LaunchTarget.Command(it, pkg.name)
                    LinuxKind.Dev -> LaunchTarget.Command("$it --version; exec bash -l", pkg.name)
                }
            }

    private suspend fun target(name: String, files: List<String>): LaunchTarget? {
        val entries = withContext(Dispatchers.Main) { apps.linuxApps.toList() }
        val desktopIds = files.filter { it.endsWith(".desktop") && ("/applications/" in it) }.map { it.substringAfterLast('/').removeSuffix(".desktop") }
        entries.firstOrNull { it.id in desktopIds }?.let { return LaunchTarget.App(it) }
        val programs = files.filter { path -> binDirs.any { path.startsWith(it) && path.length > it.length && '/' !in path.substring(it.length) } }
            .filter { fs.resolve(it)?.let { f -> f.isFile } == true }
        val best = programs.firstOrNull { it.substringAfterLast('/') == name }
            ?: programs.firstOrNull { it.substringAfterLast('/').substringBefore('.') == name }
            ?: programs.sortedBy { it.substringAfterLast('/').length }.firstOrNull()
            ?: return null
        return LaunchTarget.Command(best, best.substringAfterLast('/'))
    }

    suspend fun searchSnaps(query: String): List<Pair<String, String>> {
        val q = query.trim().filter { it.isLetterOrDigit() || it in "-_ " }
        if (q.isEmpty()) return emptyList()
        val result = linux.guest.run(listOf("/usr/local/bin/snap", "find", "--tsv", q))
        if (!result.ok) return emptyList()
        return result.output.lines().mapNotNull { line ->
            val cols = line.split('\t')
            if (cols.size < 4 || cols[0].isBlank()) null else cols[0] to listOf(cols[3], cols[1]).filter { it.isNotBlank() }.joinToString(" · ")
        }.take(25)
    }

    private fun aptName(name: String) = name.filter { it.isLetterOrDigit() || it in "+-._:" }.takeIf { it.isNotEmpty() && it[0].isLetterOrDigit() }
    private fun snapName(name: String) = name.lowercase().takeIf { Regex("[a-z0-9][a-z0-9-]{0,39}").matches(it) }
    fun snapKey(name: String) = "snap:$name"

    private val arches = listOf("arm64", "amd64", "all")
    private val aliases = mapOf("chromium-browser" to "chromium")
    private val binDirs = listOf("/usr/bin/", "/usr/games/", "/bin/", "/usr/sbin/", "/snap/bin/")

    suspend fun search(query: String): List<Pair<String, String>> {
        val q = query.trim().filter { it.isLetterOrDigit() || it in "+-._ " }
        if (q.isEmpty()) return emptyList()
        val result = linux.guest.run(listOf("apt-cache", "search", "--names-only", q))
        return result.output.lines().mapNotNull { line ->
            val name = line.substringBefore(" - ", "").trim()
            if (name.isEmpty()) null else name to line.substringAfter(" - ").trim()
        }.sortedBy { (name, _) -> if (name == q) 0 else if (name.startsWith(q)) 1 else 2 }.take(40)
    }
}
