package dev.sifi11.ditherlauncher.apps

import android.app.Activity
import android.app.ActivityOptions
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.UserManager
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.graphics.createBitmap
import dev.sifi11.ditherlauncher.UiBus
import dev.sifi11.ditherlauncher.UiEvent
import dev.sifi11.ditherlauncher.data.Settings
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A widget that can be added: what it's called and the app it comes from. */
class WidgetChoice(val info: AppWidgetProviderInfo, val label: String, val app: String) {
    val key = "${info.provider.flattenToShortString()}#${info.profile.hashCode()}"
}

/**
 * Other apps' widgets on the Apps page. Android gives each one an id, which the page keeps in its
 * cells. This asks for the id, sees a new widget through permission and its own setup screen, and
 * hands the id back once nothing is left that could cancel it.
 */
class Widgets(private val context: Context, private val settings: Settings) {
    private class Pending(val id: Int, val info: AppWidgetProviderInfo, val place: (Int) -> Unit)

    private val manager = AppWidgetManager.getInstance(context)
    private val views = HashMap<Int, AppWidgetHostView>()
    private var pending: Pending? = null

    /** Counts changes to the installed widgets, so ones on the page are looked up again. */
    var version by mutableIntStateOf(0)
        private set

    private val host = object : AppWidgetHost(context, HOST) {
        override fun onProvidersChanged() {
            version++
        }

        override fun onAppWidgetRemoved(appWidgetId: Int) {
            val cells = AppPage.parse(settings.page)
            val at = cells.indexOfFirst { AppWidget.idOf(it) == appWidgetId }
            if (at >= 0) settings.page = AppPage.format(AppPage.clear(cells, at))
        }
    }

    init {
        // Ids left from a setup that was cut short.
        val kept = AppPage.widgets(AppPage.parse(settings.page))
        runCatching { host.appWidgetIds.filter { it !in kept }.forEach(host::deleteAppWidgetId) }
    }

    /** Widgets update only while the launcher is on screen. */
    fun start() {
        runCatching { host.startListening() }
    }

    fun stop() {
        runCatching { host.stopListening() }
    }

    fun info(id: Int): AppWidgetProviderInfo? = runCatching { manager.getAppWidgetInfo(id) }.getOrNull()

    /** Gives an id back to Android, once its widget has left the page. */
    fun forget(id: Int) {
        runCatching { host.deleteAppWidgetId(id) }
    }

    suspend fun choices(): List<WidgetChoice> = withContext(Dispatchers.IO) {
        val packages = context.packageManager
        context.getSystemService(UserManager::class.java).userProfiles
            .flatMap { user -> runCatching { manager.getInstalledProvidersForProfile(user) }.getOrDefault(emptyList()) }
            .filter { it.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN != 0 }
            .filter { it.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER == 0 }
            .map { info ->
                val name = info.provider.packageName
                val app = runCatching { packages.getApplicationInfo(name, 0).loadLabel(packages).toString() }.getOrDefault(name)
                WidgetChoice(info, info.loadLabel(packages).orEmpty().ifEmpty { app }, app)
            }
            .distinctBy { it.key }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { c: WidgetChoice -> c.app }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    /** The widget's own picture of itself, or its app's icon, at most [max] pixels on a side. */
    suspend fun preview(info: AppWidgetProviderInfo, max: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val drawable = info.loadPreviewImage(context, 0) ?: info.loadIcon(context, 0) ?: return@runCatching null
            val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: max
            val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: max
            val scale = minOf(1f, max / maxOf(w, h).toFloat())
            val bitmap = createBitmap((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
            drawable.setBounds(0, 0, bitmap.width, bitmap.height)
            drawable.draw(Canvas(bitmap))
            bitmap
        }.getOrNull()
    }

    /** Columns and rows a widget asks for, where a cell is [cellWidth] by [cellHeight] pixels. */
    fun span(info: AppWidgetProviderInfo, cellWidth: Float, cellHeight: Float): Pair<Int, Int> {
        val wide = cells(info.minWidth, cellWidth)
        val tall = cells(info.minHeight, cellHeight)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return wide to tall
        return maxOf(wide, info.targetCellWidth) to maxOf(tall, info.targetCellHeight)
    }

    /** The fewest columns and rows it can be resized to. */
    fun minSpan(info: AppWidgetProviderInfo, cellWidth: Float, cellHeight: Float): Pair<Int, Int> {
        fun least(resized: Int, normal: Int) = if (resized in 1 until normal) resized else normal
        return cells(least(info.minResizeWidth, info.minWidth), cellWidth) to cells(least(info.minResizeHeight, info.minHeight), cellHeight)
    }

    private fun cells(pixels: Int, cell: Float) = if (cell <= 0f) 1 else ceil(pixels / cell).toInt().coerceAtLeast(1)

    /** Starts adding a widget. [place] gets its id when Android and the widget's own setup have agreed. */
    fun add(activity: Activity, info: AppWidgetProviderInfo, place: (Int) -> Unit) {
        cancel()
        val id = runCatching { host.allocateAppWidgetId() }.getOrNull() ?: return failed()
        val adding = Pending(id, info, place)
        pending = adding
        if (runCatching { manager.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null) }.getOrDefault(false)) {
            configure(activity, adding)
            return
        }
        val ask = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
        @Suppress("DEPRECATION")
        runCatching { activity.startActivityForResult(ask, BIND) }.onFailure { failed() }
    }

    /** The answer from Android's permission dialog or a widget's setup screen. False if it's neither. */
    fun onResult(activity: Activity, request: Int, result: Int): Boolean {
        if (request != BIND && request != CONFIGURE) return false
        val adding = pending ?: return true
        when {
            result != Activity.RESULT_OK -> cancel()
            request == BIND -> configure(activity, adding)
            else -> finish(adding)
        }
        return true
    }

    private fun configure(activity: Activity, adding: Pending) {
        val features = adding.info.widgetFeatures
        val optional = AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL or AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE
        if (adding.info.configure == null || features and optional == optional) return finish(adding)
        runCatching { openSetup(activity, adding.id, CONFIGURE) }.onFailure { failed() }
    }

    private fun finish(adding: Pending) {
        pending = null
        adding.place(adding.id)
    }

    private fun cancel() {
        pending?.let { forget(it.id) }
        pending = null
    }

    private fun failed() {
        cancel()
        UiBus.send(UiEvent.Toast("Couldn't add that widget"))
    }

    fun canReconfigure(info: AppWidgetProviderInfo) =
        info.configure != null && info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE != 0

    /** Opens the setup screen of a widget that's already on the page. */
    fun reconfigure(activity: Activity, id: Int) {
        runCatching { openSetup(activity, id, RECONFIGURE) }.onFailure { UiBus.send(UiEvent.Toast("Couldn't open the widget's settings")) }
    }

    private fun openSetup(activity: Activity, id: Int, request: Int) {
        // From Android 14 an app has to say that what it's asked to start may open a screen.
        val options = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) null
        else ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
        host.startAppWidgetConfigureActivityForResult(activity, id, 0, request, options)
    }

    fun view(activity: Context, id: Int, info: AppWidgetProviderInfo): AppWidgetHostView =
        host.createView(activity, id, info).also { views[id] = it }

    fun release(id: Int, view: AppWidgetHostView) {
        if (views[id] === view) views.remove(id)
    }

    /** Tells a widget its size in dp, so it can pick a layout that fits. */
    fun resized(view: AppWidgetHostView, width: Float, height: Float) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) view.updateAppWidgetSize(Bundle(), listOf(SizeF(width, height)))
            else @Suppress("DEPRECATION") view.updateAppWidgetSize(null, width.toInt(), height.toInt(), width.toInt(), height.toInt())
        }
    }

    /** Whether a widget has a list in it, which needs upward swipes for itself. */
    fun scrolls(id: Int): Boolean = views[id]?.let(::scrolls) ?: false

    private fun scrolls(view: View): Boolean {
        if (!view.isShown) return false
        if (view is AdapterView<*> || view.canScrollVertically(1) || view.canScrollVertically(-1)) return true
        return view is ViewGroup && (0 until view.childCount).any { scrolls(view.getChildAt(it)) }
    }

    private companion object {
        const val HOST = 0x0D17
        const val BIND = 0x0D18
        const val CONFIGURE = 0x0D19
        const val RECONFIGURE = 0x0D1A
    }
}
