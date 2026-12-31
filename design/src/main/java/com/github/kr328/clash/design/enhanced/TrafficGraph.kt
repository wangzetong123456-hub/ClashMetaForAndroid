package com.github.kr328.clash.design.enhanced

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.github.kr328.clash.design.R
import androidx.core.content.ContextCompat

class TrafficGraph(context: Context, attrs: AttributeSet) : View(context, attrs) {
    private data class Sample(val time: Long, val upload: Float, val download: Float)
    private val points = ArrayDeque<Sample>()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 2
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    fun reset() {
        points.clear()
        invalidate()
    }

    fun record(upload: Long, download: Long) {
        val time = SystemClock.elapsedRealtime()
        while (points.isNotEmpty() && points.first().time < time - 60000) points.removeFirst()
        points.addLast(Sample(time, upload.toFloat(), download.toFloat()))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        line.color = 0x25808080
        for (i in 1..4) canvas.drawLine(0f, height * i / 4f, width.toFloat(), height * i / 4f, line)
        val now = points.lastOrNull()?.time ?: return
        val peak = points.maxOf { maxOf(it.upload, it.download, 1f) }
        for (upload in listOf(false, true)) {
            line.color = ContextCompat.getColor(context, if (upload) R.color.en_up else R.color.en_down)
            path.rewind()
            var last = 0L
            for (sample in points) {
                val x = width * (1f - (now - sample.time) / 60000f)
                val rate = if (upload) sample.upload else sample.download
                val y = line.strokeWidth + (height - line.strokeWidth * 2) * (1 - rate / peak)
                if (last == 0L || sample.time - last > 2500) path.moveTo(x, y) else path.lineTo(x, y)
                last = sample.time
            }
            canvas.drawPath(path, line)
        }
    }
}
