package com.joongwon.strum

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.joongwon.strum.play.CollectionCue
import com.joongwon.strum.play.StrumDetector
import com.joongwon.strum.play.StrumPrompt
import kotlin.math.ceil
import kotlin.math.hypot

/** A preview and a start cue for the same motion, timed from the labelled audio blocks. */
internal class CollectionGuideView(context: Context) : LinearLayout(context) {
    private val card = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }
    private val progress = label(13)
    private val phase = label(30, true)
    private val diagram = MotionDiagram(context)
    private val title = label(24, true)
    private val hint = label(15)
    private val nextDiagram = MotionDiagram(context)
    private val nextTitle = label(15, true)
    private val nextRow = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        addView(nextDiagram, LayoutParams(dp(37), dp(37)))
        addView(nextTitle)
    }

    init {
        orientation = VERTICAL
        card.addView(progress)
        card.addView(phase)
        card.addView(diagram, LayoutParams(dp(128), dp(92)))
        card.addView(title)
        card.addView(hint, LayoutParams(-1, dp(28)))
        addView(card, LayoutParams(-1, -2))
        addView(nextRow, LayoutParams(-1, dp(44)))
    }

    fun showExample(savedRounds: Int) {
        render("48개 · 약 3분 40초 · 완료 ${savedRounds}회차", "동작 예시", StrumPrompt.DOWN,
            "파란 ‘지금’에 맞춰 한 번", false, null)
    }

    fun showWaiting(message: String) = render("", "대기", null, message, false, null)

    fun showCue(cue: CollectionCue, frame: Long) {
        val seconds = ceil(cue.remainingFrames(frame).toDouble() / StrumDetector.SAMPLE_RATE).toInt()
        val hint = when {
            !cue.active -> cue.prompt.prepare
            cue.prompt == StrumPrompt.SLOW -> "약 1초에 걸쳐 한 번"
            else -> " "
        }
        render("${cue.index} / ${cue.total}", if (cue.active) "지금" else "준비  $seconds",
            cue.prompt, hint, cue.active, cue.next)
    }

    private var shownActive: Boolean? = null
    private fun render(
        counter: String,
        stage: String,
        prompt: StrumPrompt?,
        detail: String,
        active: Boolean,
        next: StrumPrompt?,
    ) {
        if (shownActive != active) {
            shownActive = active
            val foreground = if (active) Color.WHITE else INK
            card.background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(if (active) Color.rgb(17, 76, 165) else Color.rgb(230, 238, 248))
            }
            listOf(progress, phase, title, hint).forEach { it.setTextColor(foreground) }
            diagram.ink = foreground
        }
        progress.update(counter)
        phase.update(stage)
        title.update(prompt?.title.orEmpty())
        hint.update(detail)
        diagram.prompt = prompt
        nextTitle.update(next?.let { "다음 · ${it.title}" }.orEmpty())
        nextDiagram.prompt = next
        nextRow.visibility = if (next != null) VISIBLE else INVISIBLE
    }

    private fun TextView.update(value: String) {
        if (text != value) text = value
    }

    private fun label(size: Int, bold: Boolean = false) = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = size.toFloat()
        setTextColor(INK)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    private class MotionDiagram(context: Context) : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val arrowHead = Path()
        var prompt: StrumPrompt? = null
            set(value) { if (field != value) { field = value; invalidate() } }
        var ink: Int = INK
            set(value) { if (field != value) { field = value; invalidate() } }

        override fun onDraw(canvas: Canvas) {
            val action = prompt ?: return
            val scale = minOf(width, height) / 100f
            canvas.save()
            canvas.translate((width - scale * 100) / 2, (height - scale * 100) / 2)
            canvas.scale(scale, scale)
            pen.color = ink
            pen.strokeWidth = 8f
            pen.style = Paint.Style.STROKE
            when (action) {
                StrumPrompt.DOWN -> arrow(canvas, 24f, 24f, 78f, 78f)
                StrumPrompt.RETURN -> arrow(canvas, 78f, 78f, 24f, 24f)
                StrumPrompt.SIDE -> arrow(canvas, 16f, 50f, 84f, 50f)
                StrumPrompt.IDLE -> {
                    canvas.drawLine(39f, 28f, 39f, 72f, pen)
                    canvas.drawLine(61f, 28f, 61f, 72f, pen)
                }
                StrumPrompt.SLOW -> {
                    arrow(canvas, 18f, 20f, 73f, 75f)
                    pen.strokeWidth = 4.5f
                    canvas.drawCircle(77f, 25f, 14f, pen)
                    canvas.drawLine(77f, 25f, 77f, 17f, pen)
                    canvas.drawLine(77f, 25f, 82f, 28f, pen)
                }
                StrumPrompt.GRIP, StrumPrompt.TOUCH -> {
                    pen.strokeWidth = 5.5f
                    canvas.drawRoundRect(31f, 13f, 69f, 87f, 7f, 7f, pen)
                    if (action == StrumPrompt.TOUCH) {
                        canvas.drawCircle(50f, 48f, 10f, pen)
                        canvas.drawLine(56f, 55f, 81f, 79f, pen)
                    } else {
                        canvas.drawArc(10f, 28f, 86f, 72f, 120f, 93f, false, pen)
                        canvas.drawArc(14f, 28f, 90f, 72f, 300f, 93f, false, pen)
                    }
                }
            }
            canvas.restore()
        }

        private fun arrow(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float) {
            val length = hypot(x1 - x0, y1 - y0)
            val ux = (x1 - x0) / length
            val uy = (y1 - y0) / length
            canvas.drawLine(x0, y0, x1, y1, pen)
            arrowHead.rewind()
            arrowHead.moveTo(x1 - 22 * ux - 19 * uy, y1 - 22 * uy + 19 * ux)
            arrowHead.lineTo(x1, y1)
            arrowHead.lineTo(x1 - 22 * ux + 19 * uy, y1 - 22 * uy - 19 * ux)
            canvas.drawPath(arrowHead, pen)
        }
    }

    private companion object {
        val INK = Color.rgb(24, 42, 64)
    }
}
