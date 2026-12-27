package dev.sifi11.ditherlauncher.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import dev.sifi11.ditherlauncher.Notifier
import kotlin.reflect.KMutableProperty0
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Where the in-app updater is, for the Settings screen to show. */
sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val version: String, val notes: String, val apkUrl: String, val size: Long) : UpdateState
    data class Downloading(val version: String, val fraction: Float) : UpdateState
    data class ReadyToInstall(val version: String) : UpdateState
    /** Android asked the user to allow installs from Dither; the install carries on when they come back. */
    data object NeedsPermission : UpdateState
    data object Installing : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** True when release tag [tag] (like "v0.10.0") is a higher X.Y.Z than [current]. Unparseable tags are never newer. */
fun isNewer(tag: String, current: String): Boolean {
    fun parse(v: String): List<Int>? {
        val parts = v.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+').split('.')
        if (parts.isEmpty() || parts.size > 4) return null
        return parts.map { it.toIntOrNull()?.takeIf { n -> n >= 0 } ?: return null }
    }
    val a = parse(tag) ?: return false
    val b = parse(current) ?: return false
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }
        val y = b.getOrElse(i) { 0 }
        if (x != y) return x > y
    }
    return false
}

/** An app the launcher keeps up to date: itself, Dither Keyboard, which has no internet access of its own, or Dither Island. */
class UpdateTarget(
    val name: String,
    /** The GitHub repository whose releases it comes from; also what its files are called. */
    val repo: String,
    /** The installed package, or null when it isn't installed. */
    val packageName: () -> String?,
    /** When it was last checked, in epoch milliseconds. */
    val lastCheck: KMutableProperty0<Long>,
    /** The newest version the user has been told of. */
    val notified: KMutableProperty0<String>,
)

/** Checks GitHub Releases for a newer APK of [target], downloads it, verifies its signature and installs it with PackageInstaller. */
class Updater(private val context: Context, val target: UpdateTarget, private val scope: CoroutineScope, private val foreground: () -> Boolean) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private val dir = File(context.cacheDir, "updates/${target.repo}")
    private var available: UpdateState.Available? = null
    private var apk: File? = null
    /** The user asked for the update to be installed as soon as it is downloaded. */
    private var installNext = false

    init {
        dir.deleteRecursively()
    }

    /** The version of the app installed now. */
    val installed: String? get() = target.packageName()?.let { runCatching { context.packageManager.getPackageInfo(it, 0).versionName }.getOrNull() }

    /** Looks for a newer release. Unless [force], runs at most every 12 hours and stays quiet on network errors. */
    fun check(force: Boolean) {
        if (_state.value is UpdateState.Checking || _state.value is UpdateState.Downloading || _state.value is UpdateState.Installing) return
        val current = installed ?: return
        if (!force && System.currentTimeMillis() - target.lastCheck.get() < CHECK_INTERVAL) return
        val before = _state.value
        _state.value = UpdateState.Checking
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) { fetch(current) }
                target.lastCheck.set(System.currentTimeMillis())
                if (found == null) {
                    _state.value = UpdateState.UpToDate
                } else {
                    available = found
                    _state.value = found
                    if (target.notified.get() != found.version) {
                        target.notified.set(found.version)
                        Notifier.updateAvailable(context, target.name, found.version)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.value = if (force) UpdateState.Failed("Couldn't check for updates: ${e.message ?: e.javaClass.simpleName}") else before
            }
        }
    }

    private fun fetch(current: String): UpdateState.Available? {
        val connection = (URL("https://api.github.com/repos/sifi11/${target.repo}/releases/latest").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            if (connection.responseCode != 200) throw IOException("GitHub answered ${connection.responseCode}")
            val release = JSONObject(connection.inputStream.use { it.readBytes().decodeToString() })
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) return null
            val tag = release.optString("tag_name")
            if (!isNewer(tag, current)) return null
            val assets = release.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.optString("name").endsWith(".apk")) {
                    return UpdateState.Available(tag.removePrefix("v"), release.optString("body"), asset.getString("browser_download_url"), asset.optLong("size"))
                }
            }
            return null
        } finally {
            connection.disconnect()
        }
    }

    /** Downloads the update and installs it, in one go. */
    fun downloadAndInstall() {
        installNext = true
        download()
    }

    /**
     * Carries on with an install that was waiting for the launcher to be on screen: one whose download
     * finished in the background, or one Android has since been told to allow.
     */
    fun resume() {
        when (_state.value) {
            is UpdateState.ReadyToInstall -> if (installNext) install()
            UpdateState.NeedsPermission -> if (context.packageManager.canRequestPackageInstalls()) install()
            else -> {}
        }
    }

    /** Downloads the release APK to the cache, then checks it is a genuine update of this app. */
    fun download() {
        val update = available ?: return
        if (_state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Downloading(update.version, 0f)
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    dir.mkdirs()
                    val file = File(dir, "${target.repo}-${update.version}.apk")
                    val connection = (URL(update.apkUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 20_000
                        readTimeout = 30_000
                    }
                    try {
                        connection.inputStream.use { input ->
                            val total = connection.contentLengthLong.takeIf { it > 0 } ?: update.size
                            file.outputStream().use { out ->
                                val buffer = ByteArray(64 * 1024)
                                var done = 0L
                                var shown = 0f
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    out.write(buffer, 0, n)
                                    done += n
                                    val fraction = if (total > 0) (done.toFloat() / total).coerceAtMost(1f) else 0f
                                    if (fraction - shown >= 0.01f) {
                                        shown = fraction
                                        _state.value = UpdateState.Downloading(update.version, fraction)
                                    }
                                }
                            }
                        }
                    } finally {
                        connection.disconnect()
                    }
                    verify(file)?.let { file.delete(); throw IOException(it) }
                    file
                }
                apk = file
                _state.value = UpdateState.ReadyToInstall(update.version)
                // Android's questions need a screen to appear over. Without one, [resume] installs it later.
                if (installNext && foreground()) install()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                installNext = false
                _state.value = UpdateState.Failed(e.message ?: "The download failed.")
            }
        }
    }

    /** Returns why [file] must not be installed over the installed app, or null when it is fine. */
    @Suppress("DEPRECATION")
    private fun verify(file: File): String? {
        val pm = context.packageManager
        val name = target.packageName() ?: return "${target.name} isn't installed any more."
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(file.path, flags) ?: return "The downloaded file isn't a valid app."
        if (archive.packageName != name) return "The downloaded update is for a different app (${archive.packageName})."
        val installed = pm.getPackageInfo(name, flags)
        if (archive.longVersionCode <= installed.longVersionCode) return "The downloaded update isn't newer than the installed app."
        val theirs = certs(archive)
        val ours = certs(installed)
        if (theirs.isEmpty() || ours.isEmpty() || theirs.intersect(ours).isEmpty()) {
            return "This update is signed differently from the installed app, so Android would refuse it. Debug builds can't update from releases; install the release build instead."
        }
        return null
    }

    private fun certs(info: android.content.pm.PackageInfo): Set<Signature> {
        val signing = info.signingInfo ?: return emptySet()
        return (if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory).orEmpty().toSet()
    }

    /** Installs the downloaded APK, first sending the user to allow installs from Dither if needed. */
    fun install() {
        if (_state.value is UpdateState.Installing) return
        val file = apk?.takeIf { it.exists() } ?: return
        val name = target.packageName() ?: return
        installNext = false
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            _state.value = UpdateState.NeedsPermission
            return
        }
        _state.value = UpdateState.Installing
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val installer = context.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                        setAppPackageName(name)
                        if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    }
                    val id = installer.createSession(params)
                    installer.openSession(id).use { session ->
                        file.inputStream().use { input -> session.openWrite("update.apk", 0, file.length()).use { out -> input.copyTo(out); session.fsync(out) } }
                        // The result goes to UpdateReceiver. The intent must be mutable so the system can add the status extras.
                        val intent = Intent(context, UpdateReceiver::class.java).setPackage(context.packageName).putExtra(UpdateReceiver.EXTRA_REPO, target.repo)
                        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                        session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _state.value = UpdateState.Failed("Couldn't start the install: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** Called by [UpdateReceiver] when the system reports the install failed. */
    fun installFailed(message: String) {
        _state.value = UpdateState.Failed(message)
    }

    /** Called by [UpdateReceiver] when an update is in. An update of the launcher itself ends this process instead. */
    fun installDone() {
        dir.deleteRecursively()
        apk = null
        available = null
        _state.value = UpdateState.UpToDate
    }

    private companion object {
        const val CHECK_INTERVAL = 12L * 60 * 60 * 1000
    }
}
