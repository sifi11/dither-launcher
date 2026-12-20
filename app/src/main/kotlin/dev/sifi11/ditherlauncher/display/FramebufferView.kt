package dev.sifi11.ditherlauncher.display

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.sifi11.rfb.RfbClient
import dev.sifi11.rfb.RfbListener
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Shows the Linux display and turns touches and keys into X input. One Linux pixel is drawn as
 * [scale] phone pixels, and the Linux screen is resized to fill the view.
 *
 * Touch mode, as on any Android app: tap clicks, dragging scrolls, long press right-clicks, and
 * long press then drag drags (to select text or move things). Two fingers scroll too.
 * Trackpad mode: the finger moves a cursor; tap clicks, two-finger tap right-clicks.
 */
@SuppressLint("ViewConstructor")
class FramebufferView(context: Context, private val display: Display) : View(context), RfbListener {
    var scale = 2f
        set(value) {
            field = value.coerceIn(1f, 4f)
            requestRemoteSize()
        }
    var trackpad = false
        set(value) {
            field = value
            invalidate()
        }
    /** Sticky modifiers from the on-screen key row, released after the next key. */
    var stickyCtrl = false
    var stickyAlt = false

    private val lock = Any()
    private var bitmap: Bitmap? = null
    private var pixels = IntArray(0)
    private var fbWidth = 0
    private var fbHeight = 0
    private val paint = Paint().apply { isFilterBitmap = false }
    private val src = Rect()
    private val dst = Rect()
    private var cursor: Bitmap? = null
    private var cursorHotX = 0
    private var cursorHotY = 0
    // The pointer belongs to the display, so a window coming forward finds it where the last one left it.
    private var pointerX: Int
        get() = display.pointerX
        set(value) { display.pointerX = value }
    private var pointerY: Int
        get() = display.pointerY
        set(value) { display.pointerY = value }
    private var buttons: Int
        get() = display.buttons
        set(value) { display.buttons = value }
    private val client: RfbClient? get() = display.client

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        claim()
    }

    /**
     * Makes this the view the display draws into and sizes the display to it. Each Linux app's
     * window has its own view, and the one on screen claims the display when it comes forward.
     */
    fun claim() {
        display.sink = this
        display.client?.let { c ->
            val fb = c.framebuffer
            onResize(fb.width, fb.height)
            onDamage(0, 0, fb.width, fb.height)
            onFrameEnd()
        }
        display.cursor?.let { onCursor(it.width, it.height, it.hotX, it.hotY, it.argb) }
        requestRemoteSize()
    }

    // Also told when the activity stops, as when the screen turns off or another app comes forward.
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        display.viewing(this, isVisible)
    }

    override fun onDetachedFromWindow() {
        display.viewing(this, false)
        if (display.sink === this) display.sink = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        requestRemoteSize()
    }

    private fun requestRemoteSize() {
        if (width == 0 || height == 0 || display.sink !== this) return
        // X likes even sizes; some apps misbehave on odd widths.
        val w = ((width / scale).roundToInt() and 1.inv()).coerceAtLeast(320)
        val h = ((height / scale).roundToInt() and 1.inv()).coerceAtLeast(240)
        display.startWidth = w
        display.startHeight = h
        display.dpi = (resources.displayMetrics.densityDpi / scale).roundToInt().coerceIn(72, 240)
        // Always: the client skips a size it already has, and knows of one still on its way.
        client?.requestResize(w, h)
    }

    // RfbListener: called on the connection's reader thread.

    override fun onConnected(width: Int, height: Int, name: String) {
        onResize(width, height)
        post { requestRemoteSize() }
    }

    override fun onResize(width: Int, height: Int) = synchronized(lock) {
        fbWidth = width
        fbHeight = height
        val old = bitmap
        // The last picture stays until the apps have drawn at the new size, rather than a blank flash.
        if (old == null || old.width != width || old.height != height) {
            bitmap = Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                .also { new -> old?.let { Canvas(new).drawBitmap(it, 0f, 0f, null) } }
        }
        if (pixels.size < width * height) pixels = IntArray(width * height)
    }

    override fun onDamage(x: Int, y: Int, w: Int, h: Int) {
        val c = client ?: return
        synchronized(lock) {
            val bmp = bitmap ?: return
            synchronized(c.lock) {
                val fb = c.framebuffer
                if (fb.width != bmp.width || fb.height != bmp.height) return
                if (x < 0 || y < 0 || w <= 0 || h <= 0 || x + w > fb.width || y + h > fb.height) return
                bmp.setPixels(fb.pixels, y * fb.width + x, fb.width, x, y, w, h)
            }
        }
    }

    override fun onFrameEnd() = postInvalidateOnAnimation()

    override fun onCursor(width: Int, height: Int, hotX: Int, hotY: Int, argb: IntArray) {
        cursor = if (width > 0 && height > 0) Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888) else null
        cursorHotX = hotX
        cursorHotY = hotY
        postInvalidateOnAnimation()
    }

    override fun onCursorPos(x: Int, y: Int) {
        if (trackpad) postInvalidateOnAnimation()
    }

    override fun onClipboard(text: String) {}
    override fun onDisconnected(cause: Throwable?) = postInvalidate()

    override fun onDraw(canvas: Canvas) {
        // Until the display has shrunk to make room for the keyboard, its picture is taller than the view.
        canvas.clipRect(0, 0, width, height)
        synchronized(lock) {
            val bmp = bitmap ?: return
            src.set(0, 0, bmp.width, bmp.height)
            dst.set(0, 0, (bmp.width * scale).roundToInt(), (bmp.height * scale).roundToInt())
            canvas.drawBitmap(bmp, src, dst, paint)
        }
        if (trackpad) {
            cursor?.let {
                val left = (pointerX - cursorHotX) * scale
                val top = (pointerY - cursorHotY) * scale
                canvas.save()
                canvas.translate(left, top)
                canvas.scale(scale, scale)
                canvas.drawBitmap(it, 0f, 0f, paint)
                canvas.restore()
            }
        }
    }

    // Touch.

    private fun remoteX(x: Float) = (x / scale).roundToInt().coerceIn(0, (fbWidth - 1).coerceAtLeast(0))
    private fun remoteY(y: Float) = (y / scale).roundToInt().coerceIn(0, (fbHeight - 1).coerceAtLeast(0))

    private fun send(mask: Int = buttons) = display.sendPointer(mask)

    private fun click(button: Int) {
        send(buttons or button)
        send(buttons)
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val scrollStep = 28 * resources.displayMetrics.density
    private var dragging = false
    /** Two fingers are down, or were in this touch. */
    private var scrolling = false
    /** One finger scrolls, in touch mode. */
    private var panning = false
    /** The finger was held still: lifting it right-clicks, moving it drags. */
    private var held = false
    private var scrollRemainderX = 0f
    private var tapX = 0f
    private var tapY = 0f
    private var scrollRemainder = 0f
    private var lastTwoY = 0f
    private var lastTwoX = 0f
    private var twoFingerMoved = false
    private var lastX = 0f
    private var lastY = 0f

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        // Clicks as the finger lifts, without waiting to see whether a second tap follows.
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            tap(e)
            return true
        }

        // The second tap of a double tap. X programs only take two clicks for a double click when
        // they're within a few pixels, closer than fingers land, so it goes where the first did.
        // Quick taps on two different things, like a calculator's keys, stay two clicks.
        override fun onDoubleTapEvent(e: MotionEvent): Boolean {
            if (e.actionMasked != MotionEvent.ACTION_UP || dragging || panning || held || scrolling) return true
            val near = DOUBLE_TAP_REACH * resources.displayMetrics.density
            if (abs(e.x - tapX) <= near && abs(e.y - tapY) <= near) click(1) else tap(e)
            return true
        }

        private fun tap(e: MotionEvent) {
            tapX = e.x
            tapY = e.y
            if (!trackpad) moveTo(e)
            click(1)
        }

        override fun onLongPress(e: MotionEvent) {
            if (dragging || scrolling || panning) return
            if (!trackpad) moveTo(e)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            if (trackpad) click(4) else held = true
        }
    }).apply { setIsLongpressEnabled(true) }

    private fun moveTo(e: MotionEvent) {
        pointerX = remoteX(e.x)
        pointerY = remoteY(e.y)
        send()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.pointerCount >= 2 || scrolling) return twoFingers(event)
        gestures.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                lastX = event.x
                lastY = event.y
                dragging = false
                panning = false
                held = false
            }
            MotionEvent.ACTION_MOVE -> {
                val moved = hypot(event.x - lastX, event.y - lastY) > touchSlop
                if (!dragging && !panning && moved) {
                    if (!trackpad) {
                        pointerX = remoteX(lastX)
                        pointerY = remoteY(lastY)
                    }
                    if (trackpad || held) {
                        dragging = true
                        if (!trackpad) {
                            buttons = 1
                            send()
                        }
                    } else {
                        // The wheel turns under the finger's first spot, so that's what scrolls.
                        panning = true
                        scrollRemainder = 0f
                        scrollRemainderX = 0f
                        send()
                    }
                }
                if (panning) {
                    scrollBy(lastX - event.x, lastY - event.y)
                    lastX = event.x
                    lastY = event.y
                } else if (dragging) {
                    if (trackpad) {
                        pointerX = (pointerX + (event.x - lastX) / scale * 1.4f).roundToInt().coerceIn(0, fbWidth - 1)
                        pointerY = (pointerY + (event.y - lastY) / scale * 1.4f).roundToInt().coerceIn(0, fbHeight - 1)
                        lastX = event.x
                        lastY = event.y
                        send()
                        invalidate()
                    } else {
                        moveTo(event)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging && !trackpad) {
                    moveTo(event)
                    buttons = 0
                    send()
                } else if (held && event.actionMasked == MotionEvent.ACTION_UP) {
                    click(4)
                }
                dragging = false
                panning = false
                held = false
            }
        }
        return true
    }

    /** Turns the wheel for a finger that moved by this much, in phone pixels. */
    private fun scrollBy(dx: Float, dy: Float) {
        scrollRemainder += dy
        scrollRemainderX += dx
        while (abs(scrollRemainder) >= scrollStep) {
            click(if (scrollRemainder > 0) 16 else 8) // Wheel down is button 5, up is 4.
            scrollRemainder -= if (scrollRemainder > 0) scrollStep else -scrollStep
        }
        while (abs(scrollRemainderX) >= scrollStep) {
            click(if (scrollRemainderX > 0) 64 else 32) // Right is button 7, left is 6.
            scrollRemainderX -= if (scrollRemainderX > 0) scrollStep else -scrollStep
        }
    }

    private fun twoFingers(event: MotionEvent): Boolean {
        val y = (event.getY(0) + event.getY(event.pointerCount.coerceAtMost(2) - 1)) / 2
        val x = (event.getX(0) + event.getX(event.pointerCount.coerceAtMost(2) - 1)) / 2
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (dragging && !trackpad && buttons != 0) {
                    buttons = 0
                    send()
                }
                // The first finger is no tap or long press any more.
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                gestures.onTouchEvent(cancel)
                cancel.recycle()
                scrolling = true
                panning = false
                held = false
                twoFingerMoved = false
                lastTwoY = y
                lastTwoX = x
                scrollRemainder = 0f
                scrollRemainderX = 0f
            }
            // With one finger left the middle would jump to it, so scrolling ends with the first to lift.
            MotionEvent.ACTION_MOVE -> if (event.pointerCount >= 2) {
                scrollBy(lastTwoX - x, lastTwoY - y)
                if (abs(lastTwoY - y) > 2 || abs(lastTwoX - x) > 2) twoFingerMoved = true
                lastTwoY = y
                lastTwoX = x
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (trackpad && !twoFingerMoved) click(4)
                scrolling = false
                dragging = false
            }
        }
        return true
    }

    // Keyboard.

    fun showKeyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0)
    }

    /** Shows the keyboard, or puts it away if it's up. */
    fun toggleKeyboard() {
        if (ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
            context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        } else {
            showKeyboard()
        }
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                text.toString().codePoints().forEach { typeCodePoint(it) }
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength.coerceAtLeast(1)) { tap(BACKSPACE) }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) onKeyDown(event.keyCode, event) else onKeyUp(event.keyCode, event)
                return true
            }
        }
    }

    fun typeCodePoint(cp: Int) {
        if (cp == '\n'.code) return tap(RETURN)
        tap(keysymFor(cp))
    }

    /** Presses and releases [keysym], with any sticky modifiers held around it. */
    fun tap(keysym: Int) {
        val c = client ?: return
        val ctrl = stickyCtrl
        val alt = stickyAlt
        if (ctrl) c.key(CONTROL_L, true)
        if (alt) c.key(ALT_L, true)
        c.key(keysym, true)
        c.key(keysym, false)
        if (alt) c.key(ALT_L, false)
        if (ctrl) c.key(CONTROL_L, false)
        stickyCtrl = false
        stickyAlt = false
        onStickyChanged?.invoke()
    }

    var onStickyChanged: (() -> Unit)? = null

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val keysym = keysym(keyCode, event) ?: return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0 && keysym in MODIFIERS) client?.key(keysym, true)
        else if (keysym in MODIFIERS) return true
        else {
            val c = client ?: return true
            c.key(keysym, true)
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val keysym = keysym(keyCode, event) ?: return super.onKeyUp(keyCode, event)
        client?.key(keysym, false)
        if (keysym !in MODIFIERS && (stickyCtrl || stickyAlt)) {
            stickyCtrl = false
            stickyAlt = false
            onStickyChanged?.invoke()
        }
        return true
    }

    private fun keysym(keyCode: Int, event: KeyEvent): Int? {
        SPECIAL[keyCode]?.let { return it }
        if (keyCode == KeyEvent.KEYCODE_BACK) return null
        val unicode = event.getUnicodeChar(event.metaState and (KeyEvent.META_SHIFT_MASK or KeyEvent.META_CAPS_LOCK_ON))
        return if (unicode > 0) keysymFor(unicode) else null
    }

    companion object {
        /** How far apart, in dp, the taps of a double tap may land. */
        private const val DOUBLE_TAP_REACH = 24

        const val BACKSPACE = 0xff08
        const val TAB = 0xff09
        const val RETURN = 0xff0d
        const val ESCAPE = 0xff1b
        const val LEFT = 0xff51
        const val UP = 0xff52
        const val RIGHT = 0xff53
        const val DOWN = 0xff54
        const val HOME = 0xff50
        const val END = 0xff57
        const val PAGE_UP = 0xff55
        const val PAGE_DOWN = 0xff56
        const val DELETE = 0xffff
        const val SHIFT_L = 0xffe1
        const val CONTROL_L = 0xffe3
        const val ALT_L = 0xffe9
        const val SUPER_L = 0xffeb
        private val MODIFIERS = setOf(SHIFT_L, 0xffe2, CONTROL_L, 0xffe4, ALT_L, 0xffea, SUPER_L, 0xffec)

        private val SPECIAL = mapOf(
            KeyEvent.KEYCODE_DEL to BACKSPACE, KeyEvent.KEYCODE_FORWARD_DEL to DELETE, KeyEvent.KEYCODE_TAB to TAB,
            KeyEvent.KEYCODE_ENTER to RETURN, KeyEvent.KEYCODE_NUMPAD_ENTER to RETURN, KeyEvent.KEYCODE_ESCAPE to ESCAPE,
            KeyEvent.KEYCODE_DPAD_LEFT to LEFT, KeyEvent.KEYCODE_DPAD_UP to UP, KeyEvent.KEYCODE_DPAD_RIGHT to RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN to DOWN, KeyEvent.KEYCODE_MOVE_HOME to HOME, KeyEvent.KEYCODE_MOVE_END to END,
            KeyEvent.KEYCODE_PAGE_UP to PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN to PAGE_DOWN, KeyEvent.KEYCODE_INSERT to 0xff63,
            KeyEvent.KEYCODE_SHIFT_LEFT to SHIFT_L, KeyEvent.KEYCODE_SHIFT_RIGHT to 0xffe2,
            KeyEvent.KEYCODE_CTRL_LEFT to CONTROL_L, KeyEvent.KEYCODE_CTRL_RIGHT to 0xffe4,
            KeyEvent.KEYCODE_ALT_LEFT to ALT_L, KeyEvent.KEYCODE_ALT_RIGHT to 0xffea,
            KeyEvent.KEYCODE_META_LEFT to SUPER_L, KeyEvent.KEYCODE_META_RIGHT to 0xffec,
        ) + (0 until 12).associate { (KeyEvent.KEYCODE_F1 + it) to (0xffbe + it) }

        /** X keysyms: Latin-1 maps directly, everything else is 0x01000000 + code point. */
        fun keysymFor(cp: Int): Int = when {
            cp == 0x08 -> BACKSPACE
            cp == 0x09 -> TAB
            cp == 0x0d || cp == 0x0a -> RETURN
            cp == 0x1b -> ESCAPE
            cp in 0x20..0x7e || cp in 0xa0..0xff -> cp
            else -> 0x01000000 or cp
        }
    }
}
