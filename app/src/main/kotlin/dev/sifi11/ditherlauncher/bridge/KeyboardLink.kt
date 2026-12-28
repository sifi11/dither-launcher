package dev.sifi11.ditherlauncher.bridge

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.Settings as AndroidSettings
import android.util.Log
import dev.sifi11.ditherlauncher.DitherApp
import dev.sifi11.ditherlauncher.data.Look
import dev.sifi11.ditherlauncher.data.setLook
import dev.sifi11.ditherlauncher.update.PackState
import dev.sifi11.ditherlauncher.update.UpdateState
import dev.sifi11.ditherlauncher.update.Updater
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch

/**
 * The launcher's end of the link with Dither Keyboard and Dither Island, at `<package>.link`.
 * Changes are announced on its URI. Its calls:
 *
 * - `state`: the `palette`, `mode` and `dither` in use. Any app may read these.
 * - `theme`, with the same three: changes the look, and answers like `state`.
 * - `ask`, with text: starts a task with the current agent, and answers with its `run` id.
 * - `run`, with that id: its `state` (`working`, `done` or `failed`) and, when done, its `answer`.
 * - `update`, with `check`, `download` or nothing: does that for the calling app's own update, and answers
 *   with its `state` (`idle`, `checking`, `current`, `available`, `downloading`, `ready`, `installing`
 *   or `failed`), and `version`, `fraction`, `size` and `message` where they apply. Installing happens
 *   on the launcher's own screen, opened with the route `keyboard-update` or `island-update`.
 * - `language`, with a language's code: how far Dither Keyboard's pack for it is, as `state` (`idle`,
 *   `downloading`, `ready` or `failed`), `fraction` and `message`. With `action` set to `download` it is
 *   fetched from the keyboard's GitHub release named by `release`; once `ready` the keyboard reads it from
 *   `language/<code>` under the link's URI, and `done` deletes it. Without a code it answers with nothing,
 *   which says that this launcher can do it.
 *
 * Only Dither Keyboard and Dither Island may change the look and ask for their own updates.
 * Tasks can run commands, so `ask` and `run` also need the caller to be the keyboard the user has chosen:
 * that choice, unlike a package name, can't be made by another app.
 */
class KeyboardLink : ContentProvider() {
    private val main = Handler(Looper.getMainLooper())
    // SharedPreferences only holds its listeners weakly.
    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key in THEME) announce() }

    override fun onCreate(): Boolean {
        context?.getSharedPreferences("settings", 0)?.registerOnSharedPreferenceChangeListener(themeChanged)
        // Runs once the app has started; until then it has no updater.
        main.post { DitherApp.instance.run {
            scope.launch { languages.states.collect { announce() } }
            for (updater in updates.companions) scope.launch { updater.state.collect { announce() } }
        } }
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val caller = callingPackage
        // The main thread isn't free until the app has started, so this also waits for that.
        return when (method) {
            "state" -> onMain { state() }
            "theme" -> if ((caller in KEYBOARDS || caller == ISLAND) && extras != null) onMain { theme(extras) } else null
            "update" -> when (caller) {
                in KEYBOARDS -> onMain { update(DitherApp.instance.updates.keyboard, arg) }
                ISLAND -> onMain { update(DitherApp.instance.updates.island, arg) }
                else -> null
            }
            "language" -> if (caller in KEYBOARDS) onMain { language(arg, extras) } else null
            "ask" -> if (chosen(caller) && !arg.isNullOrBlank()) onMain { ask(arg) } else null
            "run" -> if (chosen(caller) && arg != null) onMain { run(arg) } else null
            else -> null
        }
    }

    private fun state() = Bundle().apply {
        val s = DitherApp.instance.settings
        putString("palette", s.paletteValue.name)
        putString("mode", s.modeValue.name)
        putFloat("dither", s.dither)
    }

    private fun theme(new: Bundle): Bundle {
        // What this launcher doesn't know, such as a palette only a newer app has, is left as it is.
        DitherApp.instance.settings.setLook(
            new.getString("palette")?.let(Look::palette),
            new.getString("mode")?.let(Look::mode),
            if (new.containsKey("dither")) Look.dither(new.getFloat("dither", Float.NaN)) else null,
        )
        return state()
    }

    private fun update(updater: Updater, action: String?): Bundle {
        when (action) {
            "check" -> updater.check(force = true)
            "download" -> updater.download()
        }
        return Bundle().apply {
            val state = when (val u = updater.state.value) {
                UpdateState.Idle -> "idle"
                UpdateState.Checking -> "checking"
                UpdateState.UpToDate -> "current"
                is UpdateState.Available -> "available".also { putString("version", u.version); putLong("size", u.size) }
                is UpdateState.Downloading -> "downloading".also { putString("version", u.version); putFloat("fraction", u.fraction) }
                is UpdateState.ReadyToInstall -> "ready".also { putString("version", u.version) }
                UpdateState.NeedsPermission -> "ready"
                UpdateState.Installing -> "installing"
                is UpdateState.Failed -> "failed".also { putString("message", u.message) }
            }
            putString("state", state)
        }
    }

    private fun ask(text: String): Bundle? {
        val app = DitherApp.instance
        val agent = app.sessions.current ?: return null
        val run = app.runs.start(agent.id, text)
        app.scope.launch {
            app.runs.await(run)
            announce()
        }
        return Bundle().apply { putString("run", run.id) }
    }

    private fun language(code: String?, extras: Bundle?): Bundle {
        val packs = DitherApp.instance.languages
        if (code == null) return Bundle()
        when (extras?.getString("action")) {
            "download" -> packs.download(code, extras.getString("release").orEmpty())
            "done" -> packs.done(code)
        }
        return Bundle().apply {
            when (val s = packs.states.value[code]) {
                null -> putString("state", "idle")
                is PackState.Downloading -> { putString("state", "downloading"); putFloat("fraction", s.fraction) }
                is PackState.Ready -> putString("state", "ready")
                is PackState.Failed -> { putString("state", "failed"); putString("message", s.message) }
            }
        }
    }

    /** Hands Dither Keyboard a language pack that has been downloaded for it. */
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val path = uri.pathSegments
        if (callingPackage !in KEYBOARDS || mode != "r" || path.size != 2 || path[0] != "language") throw FileNotFoundException("Nothing at $uri")
        val file = DitherApp.instance.languages.ready(path[1]) ?: throw FileNotFoundException("Nothing at $uri")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun run(id: String): Bundle = Bundle().apply {
        val run = DitherApp.instance.runs.all.firstOrNull { it.id == id }
        putString("state", when {
            run == null -> "gone"
            run.running -> "working"
            run.failed -> "failed"
            else -> "done"
        })
        // A reply has to fit in one binder transaction.
        if (run != null && !run.running && !run.failed) putString("answer", run.turns.lastOrNull()?.output.orEmpty().trim().take(MAX_ANSWER))
    }

    private fun announce() {
        val context = context ?: return
        context.contentResolver.notifyChange(Uri.parse("content://${context.packageName}.link"), null)
    }

    private fun chosen(caller: String?): Boolean {
        if (caller !in KEYBOARDS) return false
        val current = AndroidSettings.Secure.getString(context?.contentResolver, AndroidSettings.Secure.DEFAULT_INPUT_METHOD)
        return current?.let(ComponentName::unflattenFromString)?.packageName == caller
    }

    private fun onMain(block: () -> Bundle?): Bundle? {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: Bundle? = null
        val latch = CountDownLatch(1)
        main.post {
            result = runCatching(block).onFailure { Log.w("DitherLink", "Couldn't answer a linked app", it) }.getOrNull()
            latch.countDown()
        }
        return if (latch.await(10, TimeUnit.SECONDS)) result else null
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        /** Dither Keyboard's package, when it is installed. */
        fun installed(context: Context) = KEYBOARDS.firstOrNull { has(context, it) }

        /** Dither Island's package, when it is installed. */
        fun island(context: Context) = ISLAND.takeIf { has(context, it) }

        private fun has(context: Context, name: String) = runCatching { context.packageManager.getPackageInfo(name, 0) }.isSuccess

        private val KEYBOARDS = setOf("dev.sifi11.ditherkeyboard", "dev.sifi11.ditherkeyboard.debug")
        private const val ISLAND = "dev.sifi11.materialisland"
        private val THEME = setOf("palette", "mode", "dither")
        private const val MAX_ANSWER = 100_000
    }
}
