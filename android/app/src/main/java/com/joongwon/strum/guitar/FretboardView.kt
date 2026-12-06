package com.joongwon.strum.guitar

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.SparseIntArray
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.abs
import kotlin.random.Random

internal class FretboardView(
    context: Context,
    initialVolume: Float,
    initialWidth: Float,
    initialHeight: Float,
    private val onVolume: (Float) -> Unit,
    private val onSize: (Float, Float) -> Unit,
    private val onCalibrate: () -> Unit,
    private val onFingering: (IntArray) -> Unit,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain = List(210) {
        val rand = Random(31 + it)
        FloatArray(4) { rand.nextFloat() }
    }
    private val contacts = SparseIntArray()
    private val muted = BooleanArray(6)
    private val positions = IntArray(6)
    private val struck = IntArray(6)
    private var volumePointer = -1
    private var resizePointer = -1
    private var resizeStartX = 0f
    private var resizeStartY = 0f
    private var resizeStartWidth = 1f
    private var resizeStartHeight = 1f
    private var resetPointer = -1
    private var boardWidth = initialWidth.coerceIn(MIN_WIDTH, 1f)
    private var boardHeight = initialHeight.coerceIn(MIN_HEIGHT, 1f)
    private var cutoutLeft = 0
    private var cutoutRight = 0
    private val reset = RectF()
    private var volume = initialVolume.coerceIn(0f, 1f)
    private var playedAt = Long.MIN_VALUE
    private var ready = false
    private val density = resources.displayMetrics.density
    private val panel = RectF()
    private var rail = 0f
    private var nut = 0f
    private var cell = 0f
    private var row = 0f

    fun sensingReady(value: Boolean) {
        if (ready == value) return
        ready = value
        invalidate()
    }

    fun flashStrum() {
        positions.copyInto(struck)
        playedAt = SystemClock.uptimeMillis()
        invalidate()
    }

    fun publish() = onFingering(positions)

    fun setCutoutInsets(left: Int, right: Int) {
        if (cutoutLeft == left && cutoutRight == right) return
        cutoutLeft = left
        cutoutRight = right
        layoutBoard()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutBoard()

    private fun layoutBoard() {
        if (width <= 0 || height <= 0) return
        panel.set(0f, 0f, width * boardWidth, height * boardHeight)
        rail = cutoutLeft + maxOf(dp(54f), panel.width() * 0.070f)
        nut = rail + maxOf(dp(46f), panel.width() * 0.085f)
        cell = (panel.right - nut) / 4
        row = panel.height() / 6
        reset.set(cutoutLeft + dp(4f), panel.bottom - dp(39f), rail - dp(4f), panel.bottom - dp(4f))
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xff17100d.toInt())
        if (cell <= 0 || row <= 0) return
        canvas.save()
        canvas.clipRect(panel)
        val top = panel.top
        val bottom = panel.bottom
        paint.style = Paint.Style.FILL
        gradient(nut, top, nut, bottom, intArrayOf(0xff4b2415.toInt(), 0xff864a2b.toInt(), 0xff512617.toInt()))
        canvas.drawRect(nut, top, panel.right, bottom, paint)
        paint.shader = null
        drawGrain(canvas)
        gradient(panel.left, top, rail, top, intArrayOf(0xff1b1410.toInt(), 0xff35221a.toInt()))
        canvas.drawRect(panel.left, top, rail, bottom, paint)
        gradient(rail, top, nut, top, intArrayOf(0xff332418.toInt(), 0xff46301d.toInt(), 0xff231810.toInt()))
        canvas.drawRect(rail, top, nut, bottom, paint)
        paint.shader = null

        for (i in 0..4) {
            val x = nut + i * cell
            val half = dp(if (i == 0) 3.5f else 2f)
            gradient(x - half, top, x + half, top, intArrayOf(0xff744a22.toInt(), GOLD, 0xff9f6b37.toInt()))
            canvas.drawRect(x - half, top, x + half, bottom, paint)
            paint.shader = null
        }
        paint.color = 0xffceac76.toInt()
        canvas.drawCircle(nut + cell * 2.5f, top + 3 * row, dp(4.5f), paint)

        val elapsed = SystemClock.uptimeMillis() - playedAt
        val flashing = playedAt != Long.MIN_VALUE && elapsed < 200
        for (i in 0..5) {
            val y = top + (i + 0.5f) * row
            val target = if (positions[i] <= 0) rail + (nut - rail) * 0.5f else nut + (positions[i] - 0.5f) * cell
            val radius = minOf(row * 0.30f, dp(22f))
            if (positions[i] > 0) {
                paint.color = 0xff2b140e.toInt()
                canvas.drawCircle(target, y + dp(2f), radius + dp(1f), paint)
                gradient(target, y - radius, target, y + radius, intArrayOf(0xffffedbd.toInt(), 0xffd2924a.toInt()))
                canvas.drawCircle(target, y, radius, paint)
                paint.shader = null
            }
            paint.strokeWidth = dp(2.5f - i * 0.29f)
            paint.color = 0x6f180a03
            canvas.drawLine(rail + dp(3f), y + dp(1.7f), panel.right, y + dp(1.7f), paint)
            paint.color = if (positions[i] < 0) 0xff876748.toInt()
            else if (flashing && struck[i] >= 0) 0xffffefba.toInt() else 0xffe2c595.toInt()
            canvas.drawLine(rail + dp(3f), y, panel.right, y, paint)
            val x = rail + (nut - rail) * 0.5f
            paint.color = if (muted[i]) 0xff763927.toInt() else 0xff241912.toInt()
            canvas.drawCircle(x, y, radius * 0.88f, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1f)
            paint.color = if (muted[i]) 0xfff0a67a.toInt() else 0xffa98358.toInt()
            canvas.drawCircle(x, y, radius * 0.88f, paint)
            paint.style = Paint.Style.FILL
            label(canvas, if (muted[i]) "×" else if (positions[i] == 0) "○" else "·", x, y, dp(17f), GOLD)
        }
        for (i in 1..4) label(canvas, "$i", nut + (i - 0.5f) * cell,
            top + row * 0.13f, minOf(dp(12f), row * 0.17f), 0xfff1d3a8.toInt())
        drawVolume(canvas)
        canvas.restore()
        drawCornerHandle(canvas)
        if (flashing) postInvalidateOnAnimation()
    }

    private fun drawGrain(canvas: Canvas) {
        val width = panel.right - nut
        for (line in grain) {
            val y = panel.top + line[0] * panel.height()
            val curve = dp((line[1] - 0.5f) * 10f)
            paint.strokeWidth = dp(0.45f + line[2] * 1.25f)
            val shade = if (line[3] > 0.5f) 0x00f7bd76 else 0x002a1108
            paint.color = ((8 + line[2] * 36).toInt() shl 24) or shade
            var previous = y
            for (j in 1..8) {
                val next = y + sin(j / 8f * PI + line[3] * 5).toFloat() * curve
                canvas.drawLine(nut + (j - 1) * width / 8, previous, nut + j * width / 8, next, paint)
                previous = next
            }
        }
    }

    private fun drawVolume(canvas: Canvas) {
        val x = (cutoutLeft + rail) * 0.5f
        val top = volumeTop
        val bottom = volumeBottom
        val y = bottom - volume * (bottom - top)
        paint.strokeWidth = dp(5f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = 0xff100b08.toInt()
        canvas.drawLine(x, top, x, bottom, paint)
        paint.color = 0xffa77643.toInt()
        canvas.drawLine(x, y, x, bottom, paint)
        val r = minOf((rail - panel.left) * 0.33f, dp(14f))
        gradient(x - r, y - r, x + r, y + r, intArrayOf(0xffffe7ae.toInt(), 0xffb07740.toInt(), 0xff734c30.toInt()))
        canvas.drawCircle(x, y, r, paint)
        paint.shader = null
        paint.strokeCap = Paint.Cap.BUTT
        label(canvas, "VOL", x, panel.top + row * 0.4f, dp(10f), GOLD)
        drawResetButton(canvas)
    }

    private fun drawResetButton(canvas: Canvas) {
        val x = reset.centerX()
        val y = reset.centerY()
        val buttonRadius = minOf(reset.width(), reset.height()) * 0.46f
        val arrowRadius = buttonRadius * 0.47f
        val arrowhead = arrowRadius * 0.55f

        paint.color = if (ready) 0xff48573a.toInt() else 0xff614026.toInt()
        canvas.drawCircle(x, y, buttonRadius, paint)
        paint.color = GOLD
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.8f)
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawArc(
            x - arrowRadius, y - arrowRadius, x + arrowRadius, y + arrowRadius,
            55f, 305f, false, paint,
        )
        canvas.drawLine(x + arrowRadius - arrowhead, y - arrowhead, x + arrowRadius, y, paint)
        canvas.drawLine(x + arrowRadius + arrowhead, y - arrowhead, x + arrowRadius, y, paint)
        paint.style = Paint.Style.FILL
        paint.strokeCap = Paint.Cap.BUTT
    }

    private val volumeTop get() = panel.top + row * 0.9f
    private val volumeBottom get() = reset.top - dp(19f)
    private val cornerHandleX get() = panel.right - cutoutRight - dp(24f)

    private fun drawCornerHandle(canvas: Canvas) {
        val x = cornerHandleX
        val y = panel.bottom - dp(15f)
        paint.color = 0xff2f1b12.toInt()
        canvas.drawRoundRect(x - dp(12f), y - dp(12f), x + dp(12f), y + dp(12f),
            dp(5f), dp(5f), paint)
        paint.color = if (resizePointer >= 0) 0xffffedbd.toInt() else GOLD
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = dp(2f)
        canvas.drawLine(x - dp(5f), y + dp(6f), x + dp(6f), y - dp(5f), paint)
        canvas.drawLine(x + dp(1f), y + dp(6f), x + dp(6f), y + dp(1f), paint)
        paint.strokeCap = Paint.Cap.BUTT
    }

    private fun hitsResizeEdge(y: Float): Boolean =
        y >= panel.bottom - dp(29f) && y <= panel.bottom + dp(20f)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val index = event.actionIndex
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val id = event.getPointerId(index)
                val x = event.getX(index)
                val y = event.getY(index)
                val string = stringAt(y)
                val corner = hitsResizeEdge(y) && abs(x - cornerHandleX) <= dp(27f)
                if (corner && resizePointer < 0) {
                    resizePointer = id
                    resizeStartX = x
                    resizeStartY = y
                    resizeStartWidth = boardWidth
                    resizeStartHeight = boardHeight
                } else if (reset.contains(x, y) && resetPointer < 0) {
                    resetPointer = id
                } else if (x in cutoutLeft.toFloat()..<rail && y < reset.top && volumePointer < 0) {
                    volumePointer = id
                    moveVolume(y)
                } else if (x in rail..<nut && string >= 0) {
                    muted[string] = !muted[string]
                } else if (cellAt(x, y) >= 0) {
                    contacts.put(id, cellAt(x, y))
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (id == volumePointer) moveVolume(event.getY(i))
                    else if (id == resizePointer) resizeBoard(event.getX(i), event.getY(i))
                    else if (contacts.indexOfKey(id) >= 0) contacts.put(id, cellAt(event.getX(i), event.getY(i)))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(index)
                contacts.delete(id)
                if (id == volumePointer) volumePointer = -1
                if (id == resizePointer) {
                    resizeBoard(event.getX(index), event.getY(index))
                    resizePointer = -1
                }
                if (id == resetPointer) {
                    resetPointer = -1
                    if (reset.contains(event.getX(index), event.getY(index))) onCalibrate()
                }
                if (action == MotionEvent.ACTION_UP) performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                contacts.clear()
                volumePointer = -1
                resizePointer = -1
                resetPointer = -1
            }
        }
        for (i in positions.indices) positions[i] = if (muted[i]) -1 else 0
        for (i in 0 until contacts.size()) {
            val hit = contacts.valueAt(i)
            if (hit < 0) continue
            val string = hit / 4
            if (!muted[string]) positions[string] = maxOf(positions[string], 1 + hit % 4)
        }
        publish()
        invalidate()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun stringAt(y: Float): Int =
        if (row > 0 && y in panel.top..<panel.bottom) ((y - panel.top) / row).toInt().coerceIn(0, 5) else -1

    private fun cellAt(x: Float, y: Float): Int {
        val string = stringAt(y)
        return if (string >= 0 && cell > 0 && x in nut..<panel.right) {
            string * 4 + ((x - nut) / cell).toInt().coerceIn(0, 3)
        } else -1
    }

    private fun moveVolume(y: Float) {
        volume = ((volumeBottom - y) / (volumeBottom - volumeTop)).coerceIn(0f, 1f)
        onVolume(volume)
    }

    private fun resizeBoard(x: Float, y: Float) {
        val nextWidth = (resizeStartWidth + (x - resizeStartX) / width).coerceIn(MIN_WIDTH, 1f)
        val nextHeight = (resizeStartHeight + (y - resizeStartY) / height).coerceIn(MIN_HEIGHT, 1f)
        if (nextWidth == boardWidth && nextHeight == boardHeight) return
        boardWidth = nextWidth
        boardHeight = nextHeight
        contacts.clear()
        layoutBoard()
        onSize(boardWidth, boardHeight)
    }

    private fun label(canvas: Canvas, text: String, x: Float, y: Float, size: Float, color: Int) {
        paint.color = color
        paint.textSize = size
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint)
    }

    private fun gradient(x0: Float, y0: Float, x1: Float, y1: Float, colors: IntArray) {
        paint.shader = LinearGradient(x0, y0, x1, y1, colors, null, Shader.TileMode.CLAMP)
    }

    private fun dp(value: Float) = value * density

    private companion object {
        const val MIN_WIDTH = 0.60f
        const val MIN_HEIGHT = 0.60f
        val GOLD = 0xfff3d29a.toInt()
    }
}
