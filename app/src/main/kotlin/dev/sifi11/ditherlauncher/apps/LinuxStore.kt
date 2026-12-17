package dev.sifi11.ditherlauncher.apps

import androidx.compose.runtime.mutableStateMapOf
import dev.sifi11.ditherlauncher.Keepalive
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

    /** Any package from Ubuntu's archive, by name. */
    fun installApt(name: String) = run(name, name, "apt-get install -y ${name.filter { it.isLetterOrDigit() || it in "+-._:" }}")

    fun remove(pkg: LinuxPackage) = run(pkg.id, pkg.name, "apt-get remove -y ${pkg.id.takeIf { it != "rustup" } ?: ""} || true")

    private fun run(id: String, name: String, script: String) {
        if (status[id] is PackageStatus.Working) return
        status[id] = PackageStatus.Working("Waiting for the last install to finish")
        scope.launch(Dispatchers.IO) {
            Keepalive.hold("Installing $name#pkg-$id")
            val log = StringBuilder()
            try {
                queue.withLock {
                    val result = linux.guest.shell(
                        "set -e\nexport DEBIAN_FRONTEND=noninteractive\n$script || { apt-get update && $script; }",
                        GuestUser.Root, "/root",
                    ) { text ->
                        log.append(text)
                        status[id] = PackageStatus.Working(plainText(log.takeLast(3000).toString()))
                    }
                    status[id] = if (result.ok) PackageStatus.Installed else PackageStatus.Failed(plainText(log.takeLast(3000).toString()))
                }
            } finally {
                Keepalive.release("Installing $name#pkg-$id")
                if (status[id] is PackageStatus.Working) status[id] = PackageStatus.Absent
                withContext(Dispatchers.Main) {
                    refresh()
                    apps.reloadLinux()
                }
            }
        }
    }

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
