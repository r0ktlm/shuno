package app.shuno.voice.bubble

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import app.shuno.voice.R
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

sealed class BubbleUiState {
    data object Ready : BubbleUiState()
    data class Listening(val elapsedSecs: Int, val level: Float, val draft: String) : BubbleUiState()
    data class Working(val label: String) : BubbleUiState()
    data object Done : BubbleUiState()
    data class Undo(val label: String) : BubbleUiState()
    data class Message(val text: String) : BubbleUiState()
}

/**
 * Lightweight custom Canvas floating button / pill (Section 9.3).
 * Uses fixed bottle-green (#0B6B52) + white mark + 1 dp light ring + soft shadow
 * so it stays legible over both light and dark third-party apps.
 */
@SuppressLint("ViewConstructor")
class BubbleView(
    context: Context,
    private val onTapMain: () -> Unit,
    private val onTapCancel: () -> Unit,
    private val onTapConfirm: () -> Unit,
    private val onTapUndo: () -> Unit,
    private val onLongPress: () -> Unit,
    private val onDragMove: (dx: Int, dy: Int) -> Unit,
    private val onDragEnd: () -> Unit,
) : View(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    var state: BubbleUiState = BubbleUiState.Ready
        set(value) {
            val prev = field
            field = value
            val sizeChanged = prev::class != value::class ||
                (prev is BubbleUiState.Listening && value is BubbleUiState.Listening &&
                    prev.draft.isNotBlank() != value.draft.isNotBlank()) ||
                (prev is BubbleUiState.Message && value is BubbleUiState.Message &&
                    prev.text != value.text)
            if (sizeChanged) {
                requestLayout()
            }
            invalidate()
        }

    fun desiredSizePx(s: BubbleUiState = state): Pair<Int, Int> {
        val touchMin = dp(56f).toInt()
        return when (s) {
            is BubbleUiState.Ready, is BubbleUiState.Done -> {
                val sz = maxOf(touchMin, dp(circleSizeDp + 10f).toInt())
                sz to sz
            }
            is BubbleUiState.Listening -> {
                val w = dp(280f).toInt()
                val h = if (s.draft.isNotBlank()) dp(96f).toInt() else dp(58f).toInt()
                w to h
            }
            is BubbleUiState.Working -> dp(170f).toInt() to dp(58f).toInt()
            is BubbleUiState.Undo -> dp(132f).toInt() to dp(58f).toInt()
            is BubbleUiState.Message -> {
                val textW = textPaint.measureText(s.text)
                val w = (textW + dp(40f)).coerceIn(dp(140f), dp(280f)).toInt()
                w to dp(58f).toInt()
            }
        }
    }

    var circleSizeDp: Float = 46f
        set(value) {
            field = value
            requestLayout()
            invalidate()
        }

    var idleFaded: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                alpha = if (value && state is BubbleUiState.Ready) 0.70f else 1.0f
            }
        }

    private val markDrawable: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_bubble_mark)

    private val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0B6B52")
        style = Paint.Style.FILL
        setShadowLayer(dp(4f), 0f, dp(2f), Color.argb(90, 0, 0, 0))
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(196, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }

    private val whiteFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val whiteStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val greenStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0B6B52")
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(14f)
        isFakeBoldText = true
    }

    private val draftBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10231D")
        style = Paint.Style.FILL
        setShadowLayer(dp(3f), 0f, dp(2f), Color.argb(75, 0, 0, 0))
    }

    private val draftTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(13.5f)
    }

    private val wavePath = Path()
    private val pillRect = RectF()
    private val draftRect = RectF()
    private var animPhase = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private val handler = Handler(Looper.getMainLooper())

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var isDragging = false
    private var longPressFired = false

    private val longPressRunnable = Runnable {
        if (!isDragging && state is BubbleUiState.Ready) {
            longPressFired = true
            onLongPress()
        }
    }

    private val animTick = object : Runnable {
        override fun run() {
            if (state is BubbleUiState.Listening || state is BubbleUiState.Working) {
                animPhase += 0.22f
                invalidate()
                handler.postDelayed(this, 33L)
            }
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        contentDescription = "Shuno voice button"
    }

    fun startAnimationLoop() {
        handler.removeCallbacks(animTick)
        handler.post(animTick)
    }

    fun stopAnimationLoop() {
        handler.removeCallbacks(animTick)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val (w, h) = desiredSizePx(state)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = dp(5f)

        when (val s = state) {
            is BubbleUiState.Ready -> {
                val cx = width / 2f
                val cy = height / 2f
                val r = dp(circleSizeDp / 2f)
                canvas.drawCircle(cx, cy, r, greenPaint)
                canvas.drawCircle(cx, cy, r, ringPaint)
                val iconR = (r * 0.78f).toInt()
                markDrawable?.setBounds(
                    (cx - iconR).toInt(),
                    (cy - iconR).toInt(),
                    (cx + iconR).toInt(),
                    (cy + iconR).toInt(),
                )
                markDrawable?.draw(canvas)
            }

            is BubbleUiState.Done -> {
                val cx = width / 2f
                val cy = height / 2f
                val r = dp(circleSizeDp / 2f)
                canvas.drawCircle(cx, cy, r, greenPaint)
                canvas.drawCircle(cx, cy, r, ringPaint)
                // White checkmark
                canvas.drawLine(cx - dp(8f), cy + dp(1f), cx - dp(2f), cy + dp(7f), whiteStrokePaint)
                canvas.drawLine(cx - dp(2f), cy + dp(7f), cx + dp(9f), cy - dp(6f), whiteStrokePaint)
            }

            is BubbleUiState.Listening -> {
                val pillH = dp(48f)
                val pillTop = height - pillH - pad
                pillRect.set(pad, pillTop, width - pad, pillTop + pillH)
                val rad = pillH / 2f

                // Optional draft chip above pill (single line, newest words visible)
                if (s.draft.isNotBlank()) {
                    val chipH = dp(32f)
                    val maxChipW = width - pad * 2f
                    val trimmed = trimStartToFit(s.draft, draftTextPaint, maxChipW - dp(24f))
                    val chipW = min(maxChipW, draftTextPaint.measureText(trimmed) + dp(24f))
                    draftRect.set(width - pad - chipW, pad, width - pad, pad + chipH)
                    canvas.drawRoundRect(draftRect, dp(12f), dp(12f), draftBgPaint)
                    canvas.drawRoundRect(draftRect, dp(12f), dp(12f), ringPaint)
                    val ty = draftRect.centerY() - (draftTextPaint.descent() + draftTextPaint.ascent()) / 2f
                    canvas.drawText(trimmed, draftRect.left + dp(12f), ty, draftTextPaint)
                }

                // Green pill
                canvas.drawRoundRect(pillRect, rad, rad, greenPaint)
                canvas.drawRoundRect(pillRect, rad, rad, ringPaint)

                // Left X (cancel)
                val xCx = pillRect.left + dp(24f)
                val cy = pillRect.centerY()
                val xSz = dp(6.5f)
                canvas.drawLine(xCx - xSz, cy - xSz, xCx + xSz, cy + xSz, whiteStrokePaint)
                canvas.drawLine(xCx + xSz, cy - xSz, xCx - xSz, cy + xSz, whiteStrokePaint)

                // Right circular white OK button with green checkmark
                val okR = dp(19f)
                val okCx = pillRect.right - dp(24f)
                canvas.drawCircle(okCx, cy, okR, whiteFillPaint)
                canvas.drawLine(okCx - dp(6f), cy + dp(1f), okCx - dp(1.5f), cy + dp(5.5f), greenStrokePaint)
                canvas.drawLine(okCx - dp(1.5f), cy + dp(5.5f), okCx + dp(7f), cy - dp(4.5f), greenStrokePaint)

                // Timer text left of OK button
                val timeStr = String.format(java.util.Locale.US, "%d:%02d", s.elapsedSecs / 60, s.elapsedSecs % 60)
                val timeW = textPaint.measureText(timeStr)
                val timeX = okCx - okR - dp(10f) - timeW
                val timeY = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText(timeStr, timeX, timeY, textPaint)

                // Moving white matra wave between X and timer
                val waveLeft = xCx + dp(18f)
                val waveRight = timeX - dp(10f)
                if (waveRight > waveLeft + dp(16f)) {
                    val amp = dp(4f + s.level.coerceIn(0f, 1f) * 11f)
                    drawMatraWave(canvas, waveLeft, waveRight, cy, amp, progressFlat = 0f)
                }
            }

            is BubbleUiState.Working -> {
                val pillH = dp(48f)
                val pillTop = (height - pillH) / 2f
                pillRect.set(pad, pillTop, width - pad, pillTop + pillH)
                val rad = pillH / 2f
                canvas.drawRoundRect(pillRect, rad, rad, greenPaint)
                canvas.drawRoundRect(pillRect, rad, rad, ringPaint)

                val cy = pillRect.centerY()
                val p = (animPhase * 0.15f) % 1.0f
                drawMatraWave(canvas, pillRect.left + dp(16f), pillRect.left + dp(68f), cy, dp(7f), progressFlat = p)
                val ty = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText(s.label, pillRect.left + dp(78f), ty, textPaint)
            }

            is BubbleUiState.Undo -> {
                val pillH = dp(48f)
                val pillTop = (height - pillH) / 2f
                pillRect.set(pad, pillTop, width - pad, pillTop + pillH)
                val rad = pillH / 2f
                canvas.drawRoundRect(pillRect, rad, rad, greenPaint)
                canvas.drawRoundRect(pillRect, rad, rad, ringPaint)

                val cy = pillRect.centerY()
                val ty = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                val tw = textPaint.measureText(s.label)
                canvas.drawText(s.label, pillRect.centerX() - tw / 2f, ty, textPaint)
            }

            is BubbleUiState.Message -> {
                val pillH = dp(48f)
                val pillTop = (height - pillH) / 2f
                pillRect.set(pad, pillTop, width - pad, pillTop + pillH)
                val rad = pillH / 2f
                canvas.drawRoundRect(pillRect, rad, rad, greenPaint)
                canvas.drawRoundRect(pillRect, rad, rad, ringPaint)

                val cy = pillRect.centerY()
                val ty = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                val tw = textPaint.measureText(s.text)
                canvas.drawText(s.text, pillRect.centerX() - tw / 2f, ty, textPaint)
            }
        }
    }

    private fun drawMatraWave(
        canvas: Canvas,
        left: Float,
        right: Float,
        cy: Float,
        amp: Float,
        progressFlat: Float,
    ) {
        wavePath.reset()
        val w = right - left
        val steps = 36
        for (i in 0..steps) {
            val u = i.toFloat() / steps
            val x = left + u * w
            val env = if (progressFlat <= 0f) {
                sin(Math.PI * u).toFloat().pow(1.4f)
            } else if (u <= progressFlat) {
                0f
            } else {
                val v = (u - progressFlat) / (1f - progressFlat).coerceAtLeast(0.01f)
                min(1f, v * 4f) * min(1f, (1f - v) * 4f + 0.1f)
            }
            val y = cy + env * amp * (
                0.6f * sin((x * 0.085f - animPhase * 2.2f).toDouble()).toFloat() +
                    0.4f * sin((x * 0.143f + animPhase * 1.4f + 1.0).toDouble()).toFloat()
                )
            if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        canvas.drawPath(wavePath, whiteStrokePaint)
    }

    private fun trimStartToFit(text: String, paint: Paint, maxW: Float): String {
        if (paint.measureText(text) <= maxW) return text
        var start = 0
        while (start < text.length && paint.measureText("…" + text.substring(start)) > maxW) {
            start++
        }
        return if (start < text.length) "…" + text.substring(start) else text.takeLast(12)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                isDragging = false
                longPressFired = false
                idleFaded = false
                if (state is BubbleUiState.Ready) {
                    handler.postDelayed(longPressRunnable, longPressTimeout)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val totalDx = event.rawX - downRawX
                val totalDy = event.rawY - downRawY
                if (!isDragging && (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop)) {
                    if (state is BubbleUiState.Ready) {
                        isDragging = true
                        handler.removeCallbacks(longPressRunnable)
                    }
                }
                if (isDragging) {
                    val dx = (event.rawX - lastRawX).toInt()
                    val dy = (event.rawY - lastRawY).toInt()
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    onDragMove(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                if (isDragging) {
                    isDragging = false
                    onDragEnd()
                } else if (!longPressFired && event.actionMasked == MotionEvent.ACTION_UP) {
                    handleTap(event.x)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun handleTap(localX: Float) {
        when (state) {
            is BubbleUiState.Ready -> onTapMain()
            is BubbleUiState.Listening -> {
                when {
                    localX <= dp(52f) -> onTapCancel()
                    else -> onTapConfirm()
                }
            }
            is BubbleUiState.Undo -> onTapUndo()
            else -> {}
        }
    }
}
