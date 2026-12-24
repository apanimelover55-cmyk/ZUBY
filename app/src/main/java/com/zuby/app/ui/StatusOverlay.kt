package com.zuby.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.zuby.app.R
import com.zuby.app.agent.AgentStatus
import com.zuby.app.agent.Approval
import com.zuby.app.agent.Phase
import kotlin.math.hypot

/**
 * The floating banner overlay while a session runs. It can be dragged anywhere within the screen
 * bounds without blocking touches outside it or stealing focus, and has three looks:
 * - a pill that says what ZUBY is doing;
 * - an amber card that asks before a step that sends, calls, posts or deletes, with No and Send/Call/Yes;
 * - the older amber countdown pill, for people who chose the 3-second countdown instead.
 */
class StatusOverlay(
    private val context: Context,
    private val onStop: () -> Unit,
    private val onCancel: () -> Unit,
    private val onApprove: () -> Unit = {},
) {
    private enum class Look { PILL, COUNTDOWN, ASK }

    private val wm = context.getSystemService(WindowManager::class.java)
    private var root: DraggableLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private lateinit var row: LinearLayout
    private lateinit var icon: ImageView
    private lateinit var label: TextView
    private lateinit var detail: TextView
    private lateinit var heard: TextView
    private lateinit var button: TextView
    private lateinit var card: LinearLayout
    private lateinit var cardTitle: TextView
    private lateinit var cardWhere: TextView
    private lateinit var cardBody: TextView
    private lateinit var no: TextView
    private lateinit var yes: TextView
    private lateinit var hint: TextView
    private var look = Look.PILL

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()
    private fun color(hex: String) = Color.parseColor(hex)

    private fun shape(fill: String, stroke: String?, radius: Int, oval: Boolean = false) = GradientDrawable().apply {
        shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        if (!oval) cornerRadius = dp(radius).toFloat()
        setColor(color(fill))
        if (stroke != null) setStroke(dp(1), color(stroke))
    }

    private data class SafeBounds(val minX: Int, val minY: Int, val maxX: Int, val maxY: Int, val width: Int)

    private fun safeBounds(overlayWidth: Int, overlayHeight: Int): SafeBounds {
        val metrics = wm.currentWindowMetrics
        val bounds = metrics.bounds
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        val minX = insets.left
        val minY = insets.top
        val availWidth = (bounds.width() - insets.left - insets.right).coerceAtLeast(1)
        val maxX = (bounds.width() - insets.right - overlayWidth).coerceAtLeast(minX)
        val maxY = (bounds.height() - insets.bottom - overlayHeight).coerceAtLeast(minY)
        return SafeBounds(minX, minY, maxX, maxY, availWidth)
    }

    private fun moveTo(rawX: Int, rawY: Int) {
        val box = root ?: return
        val params = layoutParams ?: return
        if (!box.isAttachedToWindow) return
        val w = if (box.width > 0) box.width else params.width
        val h = if (box.height > 0) box.height else box.measuredHeight
        val safe = safeBounds(w, h)
        val newX = rawX.coerceIn(safe.minX, safe.maxX)
        val newY = rawY.coerceIn(safe.minY, safe.maxY)
        if (newX == params.x && newY == params.y) return
        params.x = newX
        params.y = newY
        try {
            wm.updateViewLayout(box, params)
        } catch (_: IllegalArgumentException) {
            // View was detached concurrently.
        }
    }

    private fun clampToScreen() {
        val box = root ?: return
        val params = layoutParams ?: return
        if (!box.isAttachedToWindow) return
        moveTo(params.x, params.y)
    }

    fun show() {
        if (root != null) return
        val accent = AccentTheme.current(context)
        icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_voice)
            background = AccentTheme.oval(accent.color)
            setPadding(dp(7), dp(7), dp(7), dp(7))
        }
        label = text(15f, "#F2F3FA", bold = true)
        detail = text(12f, "#8A8DAA", bold = false)
        heard = text(12f, "#A3A7C2", bold = false)
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(detail)
            addView(heard)
        }
        button = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { if (look == Look.COUNTDOWN) onCancel() else onStop() }
        }
        row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(icon, LinearLayout.LayoutParams(dp(32), dp(32)))
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
                marginEnd = dp(10)
            })
            addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        card = buildCard()

        val screenBounds = wm.currentWindowMetrics.bounds
        val safe = safeBounds(0, 0)
        val overlayWidth = minOf((screenBounds.width() * 0.92).toInt(), safe.width)
        val params = WindowManager.LayoutParams(
            overlayWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val initialSafe = safeBounds(overlayWidth, 0)
            x = (safe.minX + (safe.width - overlayWidth) / 2).coerceIn(initialSafe.minX, initialSafe.maxX)
            y = maxOf(initialSafe.minY, dp(34)).coerceIn(initialSafe.minY, initialSafe.maxY)
        }

        val box = DraggableLayout(context, params, ::moveTo).apply {
            orientation = LinearLayout.VERTICAL
            addView(row)
            addView(card)
        }
        try {
            wm.addView(box, params)
        } catch (_: RuntimeException) {
            return
        }
        root = box
        layoutParams = params
        update(AgentStatus.listening)
        updateHeard("")
    }

    private fun buildCard(): LinearLayout {
        cardTitle = text(17f, "#FFD54F", bold = true)
        cardWhere = text(13f, "#E9E2C2", bold = true)
        cardBody = text(15f, "#F2F3FA", bold = false).apply { maxLines = 4 }
        no = cardButton()
        yes = cardButton()
        no.setOnClickListener { if (look == Look.ASK) onCancel() else onStop() }
        yes.setOnClickListener { if (look == Look.ASK) onApprove() else onStop() }
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(no, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
            addView(yes, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginStart = dp(6) })
        }
        hint = text(11f, "#B3A97F", bold = false).apply { gravity = Gravity.CENTER }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(20), dp(14), dp(20), dp(14))
            addView(cardTitle)
            addView(cardWhere, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6) })
            addView(cardBody, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) })
            addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(16) })
            addView(hint, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) })
        }
    }

    fun keepScreenOn(enabled: Boolean) {
        root?.keepScreenOn = enabled
    }

    fun hide() {
        keepScreenOn(false)
        root?.let {
            try {
                wm.removeView(it)
            } catch (_: IllegalArgumentException) {
                // Already detached.
            }
        }
        root = null
        layoutParams = null
    }

    fun update(status: AgentStatus) {
        val box = root ?: return
        val approval = status.approval
        look = when {
            approval != null -> Look.ASK
            status.phase == Phase.CONFIRMING -> Look.COUNTDOWN
            else -> Look.PILL
        }
        when (look) {
            Look.ASK -> if (approval != null) showAsk(box, approval)
            Look.COUNTDOWN -> showCountdown(box, status)
            Look.PILL -> showPill(box, status)
        }
        heard.visibility = if (look != Look.PILL || heard.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        box.post { clampToScreen() }
    }

    private fun showPill(box: LinearLayout, status: AgentStatus) {
        val accent = AccentTheme.current(context)
        box.background = shape("#F214162B", "#25284A", 30)
        row.visibility = View.VISIBLE
        card.visibility = View.GONE
        icon.visibility = View.VISIBLE
        icon.background = AccentTheme.oval(accent.color)
        label.text = status.label
        label.setTextColor(
            when (status.phase) {
                Phase.ERROR -> color("#FF8A8A")
                Phase.DONE -> accent.color
                else -> color("#F2F3FA")
            }
        )
        detail.setTextColor(color("#8A8DAA"))
        detail.text = status.detail
        detail.visibility = if (status.detail.isEmpty()) View.GONE else View.VISIBLE
        button.text = "Stop"
        button.setTextColor(color("#FF8A8A"))
        button.background = shape("#2A1620", null, 18)
    }

    private fun showCountdown(box: LinearLayout, status: AgentStatus) {
        box.background = shape("#F21E1A10", "#4A3D12", 22)
        row.visibility = View.VISIBLE
        card.visibility = View.GONE
        icon.visibility = View.GONE
        label.text = (if (status.detail.startsWith("Send")) "Sending in " else "Going ahead in ") + "${status.countdown ?: 3}…"
        label.setTextColor(color("#FFD54F"))
        detail.setTextColor(color("#D9CFA6"))
        detail.text = status.detail
        detail.visibility = if (status.detail.isEmpty()) View.GONE else View.VISIBLE
        button.text = "Cancel"
        button.setTextColor(color("#1E1A10"))
        button.background = shape("#FFD54F", null, 18)
    }

    private fun showAsk(box: LinearLayout, a: Approval) {
        box.background = shape("#F21E1A10", "#4A3D12", 24)
        row.visibility = View.GONE
        card.visibility = View.VISIBLE
        cardTitle.text = a.title
        cardWhere.text = a.where?.let { "TO  $it" }.orEmpty()
        cardWhere.visibility = if (a.where == null) View.GONE else View.VISIBLE
        val body = a.body?.let { "\u201C$it\u201D" } ?: a.warning
        cardBody.text = body.orEmpty()
        cardBody.setTextColor(color("#F2F3FA"))
        cardBody.background = shape("#2A2414", null, 14)
        cardBody.setPadding(dp(14), dp(12), dp(14), dp(12))
        cardBody.visibility = if (body == null) View.GONE else View.VISIBLE
        styleButton(no, "No", fill = "#2E2715", ink = "#E9E2C2", stroke = "#4A3D12")
        styleButton(yes, a.yesLabel, fill = "#FFD54F", ink = "#1E1A10", stroke = null)
        hint.text = "Say \u201Cyes\u201D or \u201Cno\u201D"
    }

    fun updateHeard(text: String) {
        val box = root ?: return
        heard.text = if (text.isEmpty()) "" else "\u201C$text\u201D"
        heard.visibility = if (text.isEmpty() || look != Look.PILL) View.GONE else View.VISIBLE
        box.post { clampToScreen() }
    }

    private fun styleButton(view: TextView, text: String, fill: String, ink: String, stroke: String?) {
        view.text = text
        view.setTextColor(color(ink))
        view.background = shape(fill, stroke, 21)
    }

    private fun cardButton() = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun text(size: Float, hex: String, bold: Boolean) = TextView(context).apply {
        textSize = size
        setTextColor(color(hex))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /**
     * Root layout that lets the user drag the overlay across the screen while preserving normal
     * taps on child buttons using [ViewConfiguration.getScaledTouchSlop].
     */
    private class DraggableLayout(
        context: Context,
        private val params: WindowManager.LayoutParams,
        private val onDrag: (x: Int, y: Int) -> Unit,
    ) : LinearLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && hypot(ev.rawX - downRawX, ev.rawY - downRawY) > touchSlop) {
                        dragging = true
                        return true
                    }
                    return dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return false
                }
            }
            return false
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!dragging && hypot(dx, dy) > touchSlop) {
                        dragging = true
                    }
                    if (dragging) {
                        onDrag(startX + dx.toInt(), startY + dy.toInt())
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val wasDragging = dragging
                    dragging = false
                    if (!wasDragging) performClick()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        override fun performClick(): Boolean = super.performClick()
    }
}
