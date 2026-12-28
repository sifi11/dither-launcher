package dev.sifi11.ditherlauncher.update

import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How far a language pack is. */
sealed interface PackState {
    data class Downloading(val fraction: Float) : PackState
    data class Ready(val file: File) : PackState
    data class Failed(val message: String) : PackState
}

/**
 * Downloads Dither Keyboard's language packs for it, as it has no internet access. They wait in [dir]
 * until the keyboard has taken them, and it checks them itself. Used from the main thread.
 */
class LanguagePacks(private val dir: File, private val scope: CoroutineScope) {
    private val _states = MutableStateFlow<Map<String, PackState>>(emptyMap())
    /** By language code. One that isn't here was never asked for, or has been taken. */
    val states: StateFlow<Map<String, PackState>> = _states

    /** Fetches the pack for the language [code] from [release], unless it is on its way or here already. */
    fun download(code: String, release: String) {
        if (states.value[code].let { it is PackState.Downloading || it is PackState.Ready }) return
        val from = url(code, release) ?: return
        set(code, PackState.Downloading(0f))
        scope.launch {
            val file = file(code)
            set(code, try {
                withContext(Dispatchers.IO) { fetch(from, file) { fraction -> scope.launch { if (states.value[code] is PackState.Downloading) set(code, PackState.Downloading(fraction)) } } }
                PackState.Ready(file)
            } catch (e: Exception) {
                file.delete()
                if (e is CancellationException) throw e
                Log.w("LanguagePacks", "Couldn't download $code", e)
                PackState.Failed(e.message ?: "The download failed.")
            })
        }
    }

    /** The keyboard has [code]'s pack now, or doesn't want it. */
    fun done(code: String) {
        if (states.value[code] !is PackState.Ready) return
        file(code).delete()
        set(code, null)
    }

    /** The finished download for [code]. */
    fun ready(code: String): File? = (states.value[code] as? PackState.Ready)?.file

    private fun file(code: String) = File(dir, "$code.ditherpack")

    private fun set(code: String, state: PackState?) {
        _states.value = if (state == null) _states.value - code else _states.value + (code to state)
    }

    private suspend fun fetch(from: String, to: File, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val connection = (URL(from).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
        }
        try {
            if (connection.responseCode != 200) throw IOException("GitHub answered ${connection.responseCode}")
            val total = connection.contentLengthLong
            connection.inputStream.use { input ->
                to.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = 0f
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > MOST) throw IOException("The download is too big.")
                        out.write(buffer, 0, n)
                        val fraction = if (total > 0) (done.toFloat() / total).coerceAtMost(1f) else 0f
                        if (fraction - shown >= 0.05f) {
                            shown = fraction
                            progress(fraction)
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /** Far more than any pack, so a mistake can't fill the phone. */
        private const val MOST = 64L * 1024 * 1024
        private val CODE = Regex("[a-z]{2,3}")
        private val RELEASE = Regex("languages-[0-9]{1,6}")

        /** Where [release] of Dither Keyboard has the pack for [code]. Null if either couldn't be one, so nothing else can be asked for. */
        fun url(code: String, release: String): String? =
            if (CODE.matches(code) && RELEASE.matches(release)) "https://github.com/sifi11/dither-keyboard/releases/download/$release/$code.ditherpack" else null
    }
}
