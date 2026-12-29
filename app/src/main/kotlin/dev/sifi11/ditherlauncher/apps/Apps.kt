package dev.sifi11.ditherlauncher.apps

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings as AndroidSettings
import android.util.LruCache
import androidx.compose.runtime.mutableStateListOf
import androidx.core.graphics.createBitmap
import dev.sifi11.ditherlauncher.linux.GuestFs
import dev.sifi11.ditherlauncher.linux.Linux
import java.io.File
import java.text.Collator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Something the launcher can open: an Android app, or a Linux program from a .desktop file. */
sealed interface AppEntry {
    val key: String
    val label: String

    data class Android(val component: ComponentName, val user: UserHandle, override val label: String, val work: Boolean) : AppEntry {
        override val key get() = "android:${component.flattenToShortString()}" + if (work) "#${user.hashCode()}" else ""
        val packageName: String get() = component.packageName
    }

    data class Linux(val id: String, override val label: String, val exec: String, val terminal: Boolean, val icon: String?, val comment: String) : AppEntry {
        override val key get() = "linux:$id"
    }
}

/** Every app the launcher can show, Android and Linux, kept current as packages change. */
class Apps(private val context: Context, private val linux: Linux, private val scope: CoroutineScope) {
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val userManager = context.getSystemService(UserManager::class.java)
    val android = mutableStateListOf<AppEntry.Android>()
    val linuxApps = mutableStateListOf<AppEntry.Linux>()
    private val icons = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) = reload()
        override fun onPackageAdded(packageName: String, user: UserHandle) = reload()
        override fun onPackageChanged(packageName: String, user: UserHandle) = reload()
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()
    }

    init {
        launcherApps.registerCallback(callback)
        reload()
    }

    fun reload() {
        scope.launch {
            val collator = Collator.getInstance()
            val loaded = withContext(Dispatchers.IO) {
                userManager.userProfiles.flatMap { user ->
                    launcherApps.getActivityList(null, user).map { info ->
                        AppEntry.Android(info.componentName, user, info.label.toString(), user != Process.myUserHandle())
                    }
                }.filter { it.packageName != context.packageName }.sortedWith { a, b -> collator.compare(a.label, b.label) }
            }
            android.clear()
            android.addAll(loaded)
            reloadLinux()
        }
    }

    /** The .desktop files as last read: this is asked for each time the launcher comes forward, and they rarely change. */
    private var linuxFiles: String? = null

    private val _linuxChanges = MutableStateFlow(0)
    /** Goes up each time [linuxApps] is read anew. */
    val linuxChanges: StateFlow<Int> = _linuxChanges.asStateFlow()

    /** Linux GUI and terminal programs that install a .desktop file. The list is up to date once the job is done; null without Ubuntu. */
    fun reloadLinux(): Job? {
        if (!linux.ready) return null
        return scope.launch {
            val fs = GuestFs(linux.paths)
            val files = withContext(Dispatchers.IO) { DesktopEntries.fingerprint(fs) }
            if (files == linuxFiles) return@launch
            val found = withContext(Dispatchers.IO) { DesktopEntries.scan(linux.paths.root, fs) }
            linuxFiles = files
            linuxApps.clear()
            linuxApps.addAll(found)
            _linuxChanges.update { it + 1 }
        }
    }

    /** Android and Linux apps in one list by name, without the hidden ones. */
    fun byName(hidden: Set<String>): List<AppEntry> {
        val collator = Collator.getInstance()
        return (android + linuxApps).filter { it.key !in hidden }.sortedWith { a, b -> collator.compare(a.label, b.label) }
    }

    fun find(key: String): AppEntry? = android.firstOrNull { it.key == key } ?: linuxApps.firstOrNull { it.key == key }

    /** Best match for a name or package, for `dither open` and the composer. */
    fun match(query: String): AppEntry? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        val all = android + linuxApps
        return all.firstOrNull { it is AppEntry.Android && it.packageName.lowercase() == q }
            ?: all.firstOrNull { it.label.lowercase() == q }
            ?: all.firstOrNull { it.label.lowercase().startsWith(q) }
            ?: all.firstOrNull { q in it.label.lowercase() }
    }

    fun search(query: String): List<AppEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return (android + linuxApps).map { it to score(it.label.lowercase(), q) }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    }

    private fun score(label: String, q: String): Int = when {
        label == q -> 100
        label.startsWith(q) -> 80
        label.split(' ', '-', '.').any { it.startsWith(q) } -> 60
        q in label -> 40
        initials(label).startsWith(q) -> 30
        else -> 0
    }

    private fun initials(label: String) = label.split(' ', '-').filter { it.isNotEmpty() }.joinToString("") { it.take(1) }

    fun launch(app: AppEntry.Android, bounds: android.graphics.Rect? = null) {
        launcherApps.startMainActivity(app.component, app.user, bounds, null)
    }

    fun appInfo(app: AppEntry.Android) = launcherApps.startAppDetailsActivity(app.component, app.user, null, null)

    fun uninstall(app: AppEntry.Android) {
        context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun icon(app: AppEntry.Android, sizePx: Int): Bitmap? {
        val key = "${app.key}@$sizePx"
        icons.get(key)?.let { return it }
        val drawable = runCatching {
            launcherApps.getActivityList(app.packageName, app.user).firstOrNull { it.componentName == app.component }?.getBadgedIcon(0)
        }.getOrNull() ?: return null
        val bitmap = createBitmap(sizePx, sizePx)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(Canvas(bitmap))
        icons.put(key, bitmap)
        return bitmap
    }

    /** The picture an app names as its icon, or null when it has none that Android can show. */
    fun linuxIconFile(app: AppEntry.Linux): File? = app.icon?.let { DesktopEntries.iconFile(it, GuestFs(linux.paths)) }

    fun linuxIcon(app: AppEntry.Linux, sizePx: Int): Bitmap? {
        val key = "${app.key}@$sizePx"
        icons.get(key)?.let { return it }
        val file = linuxIconFile(app) ?: return null
        val bitmap = runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() ?: return null
        val scaled = Bitmap.createScaledBitmap(bitmap, sizePx, sizePx, true)
        icons.put(key, scaled)
        return scaled
    }

    fun openSystemSettings() = context.startActivity(Intent(AndroidSettings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

object DesktopEntries {
    // Snaps' entries go where snapd puts them, with Exec pointing at /snap/bin.
    const val SNAP_DIR = "/var/lib/snapd/desktop/applications"

    /** Where .desktop files are looked for; a later one wins over an earlier one with the same name. */
    val dirs = listOf("/usr/share/applications", "/usr/local/share/applications", SNAP_DIR, "/home/dither/.local/share/applications")

    /** Changes whenever a .desktop file comes, goes or is written, without reading any. */
    fun fingerprint(fs: GuestFs): String = dirs.joinToString("\n") { dir ->
        fs.resolve(dir)?.listFiles { f -> f.name.endsWith(".desktop") }.orEmpty().sortedBy { it.name }
            .joinToString("|") { "${it.name}:${it.lastModified()}:${it.length()}" }
    }

    fun scan(root: File, fs: GuestFs): List<AppEntry.Linux> {
        val byId = LinkedHashMap<String, AppEntry.Linux>()
        for (dir in dirs) {
            val host = fs.resolve(dir) ?: continue
            host.listFiles { f -> f.name.endsWith(".desktop") }?.sortedBy { it.name }?.forEach { file ->
                val entry = parse(file.name.removeSuffix(".desktop"), runCatching { file.readText() }.getOrNull() ?: return@forEach)
                if (entry == null) byId.remove(file.name) else byId[file.name] = entry
            }
        }
        return byId.values.sortedBy { it.label.lowercase() }
    }

    /** The [Desktop Entry] group of a .desktop file, or null for one that shouldn't be listed. */
    fun parse(id: String, text: String): AppEntry.Linux? {
        val values = HashMap<String, String>()
        var inMain = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("[")) {
                inMain = line == "[Desktop Entry]"
                continue
            }
            if (!inMain || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq > 0) values.putIfAbsent(line.substring(0, eq).trim(), line.substring(eq + 1).trim())
        }
        if (values["Type"] != "Application") return null
        if (values["NoDisplay"] == "true" || values["Hidden"] == "true") return null
        // Settings panels of desktop environments, and entries only meant for one desktop.
        val categories = values["Categories"].orEmpty().split(';')
        if ("DesktopSettings" in categories || categories.any { it.endsWith("SettingsDialog") }) return null
        if (values.containsKey("OnlyShowIn")) return null
        val exec = values["Exec"] ?: return null
        val name = values["Name"] ?: return null
        if (id in skip) return null
        return AppEntry.Linux(id, name, exec, values["Terminal"] == "true", values["Icon"], values["Comment"].orEmpty())
    }

    /** Desktop helpers the display already provides, or that make no sense on a phone. */
    private val skip = setOf("openbox", "debian-xterm", "debian-uxterm", "display-im6.q16", "vim", "nvim")

    /** The command line from an Exec key, without field codes. */
    fun command(exec: String): String = exec.replace(Regex("%[fFuUdDnNickvm]"), "").replace("%%", "%").trim()

    fun iconFile(name: String, fs: GuestFs): File? {
        if (name.startsWith("/")) return fs.resolve(name)?.takeIf { it.extension.lowercase() in setOf("png", "jpg", "xpm").minus("xpm") }
        val sizes = listOf("256x256", "128x128", "96x96", "64x64", "48x48", "512x512", "scalable")
        for (theme in listOf("hicolor", "Adwaita")) for (size in sizes) {
            fs.resolve("/usr/share/icons/$theme/$size/apps/$name.png")?.let { return it }
        }
        return fs.resolve("/usr/share/pixmaps/$name.png")
    }
}
