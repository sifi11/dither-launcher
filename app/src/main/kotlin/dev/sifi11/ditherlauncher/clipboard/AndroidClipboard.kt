package dev.sifi11.ditherlauncher.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log

class AndroidClipboard(context: Context) : PhoneClipboard {
    private val manager = context.getSystemService(ClipboardManager::class.java)

    fun onChange(changed: () -> Unit) = manager.addPrimaryClipChangedListener { changed() }

    override fun current(): PhoneClipboard.Clip? = manager.primaryClipDescription?.let {
        // ClipDescription.EXTRA_IS_SENSITIVE, which has a name only from Android 13 but is set by apps before it too.
        PhoneClipboard.Clip(it.timestamp, it.hasMimeType("text/*"), it.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
    }

    override fun read(): String? = runCatching { manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() }.getOrNull()

    override fun write(text: String): Boolean = runCatching {
        if (text.isEmpty()) manager.clearPrimaryClip() else manager.setPrimaryClip(ClipData.newPlainText("Linux", text))
    }.onFailure { Log.w("DitherClipboard", "Android didn't take the text", it) }.isSuccess // It throws at about a megabyte.
}
