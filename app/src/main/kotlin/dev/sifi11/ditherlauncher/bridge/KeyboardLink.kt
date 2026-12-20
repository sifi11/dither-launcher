package dev.sifi11.ditherlauncher.bridge

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.util.Log
import design.dither.theme.DitherPalette
import design.dither.theme.ThemeMode
import dev.sifi11.ditherlauncher.DitherApp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch

/**
 * The launcher's end of the link with Dither Keyboard, at `<package>.link`. Changes are announced on
 * its URI. Its calls:
 *
 * - `state`: the `palette`, `mode` and `dither` in use. Any app may read these.
 * - `theme`, with the same three: changes the look, and answers like `state`.
 * - `ask`, with text: starts a task with the current agent, and answers with its `run` id.
 * - `run`, with that id: its `state` (`working`, `done` or `failed`) and, when done, its `answer`.
 *
 * Only Dither Keyboard may change the look. Tasks can run commands, so those calls also need it to be
 * the keyboard the user has chosen: that choice, unlike a package name, can't be made by another app.
 */
class KeyboardLink : ContentProvider() {
    private val main = Handler(Looper.getMainLooper())
    // SharedPreferences only holds its listeners weakly.
    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key in THEME) announce() }

    override fun onCreate(): Boolean {
        context?.getSharedPreferences("settings", 0)?.registerOnSharedPreferenceChangeListener(themeChanged)
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val caller = callingPackage
        // The main thread isn't free until the app has started, so this also waits for that.
        return when (method) {
            "state" -> onMain { state() }
            "theme" -> if (caller in KEYBOARDS && extras != null) onMain { theme(extras) } else null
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
        val s = DitherApp.instance.settings
        new.getString("palette")?.let { p -> if (DitherPalette.entries.any { it.name == p } && p != s.palette) s.palette = p }
        new.getString("mode")?.let { m -> if (ThemeMode.entries.any { it.name == m } && m != s.mode) s.mode = m }
        val dither = new.getFloat("dither", s.dither)
        if (dither.isFinite() && dither != s.dither) s.dither = dither.coerceIn(0f, 1f)
        return state()
    }

    private fun ask(text: String): Bundle? {
        val app = DitherApp.instance
        val agent = app.currentAgent ?: return null
        val run = app.runs.start(agent.id, text)
        app.scope.launch {
            app.runs.await(run)
            announce()
        }
        return Bundle().apply { putString("run", run.id) }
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
            result = runCatching(block).onFailure { Log.w("DitherLink", "Couldn't answer the keyboard", it) }.getOrNull()
            latch.countDown()
        }
        return if (latch.await(10, TimeUnit.SECONDS)) result else null
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    private companion object {
        val KEYBOARDS = setOf("dev.sifi11.ditherkeyboard", "dev.sifi11.ditherkeyboard.debug")
        val THEME = setOf("palette", "mode", "dither")
        const val MAX_ANSWER = 100_000
    }
}
