package dev.watchlab.airscan

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import dev.watchlab.netcore.Band
import dev.watchlab.netcore.Screen
import dev.watchlab.netcore.Ui
import dev.watchlab.netcore.WifiMath

class ChannelsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val aps = AirState.aps
        val scr = Screen(this, ACCENT, "Channels")
        scr.header()
        val best24 = WifiMath.bestChannel24(aps)
        scr.text("2.4 GHz crowding", 12f, Ui.DIM)
        scr.add(ChannelChart(this, WifiMath.crowding24(aps), best24, scr.dp(9f).toFloat()), 110f)
        scr.text("Best: channel $best24", 14f, ACCENT, bold = true)
        scr.text("Only 1, 6 and 11 don't overlap.", 10.5f, Ui.DIM)
        scr.space(10f)

        val five = aps.filter { it.band == Band.G5 }
        scr.text("5 GHz (${five.size} networks)", 12f, Ui.DIM)
        val byCh = five.groupBy { it.channel }.toSortedMap()
        for ((ch, list) in byCh) {
            scr.row(null, "ch $ch · ${list.size} network${if (list.size > 1) "s" else ""}", list.joinToString { it.label }.take(80))
        }
        scr.text("Best: channel ${WifiMath.bestChannel5(aps)}", 14f, ACCENT, bold = true)
        scr.text("Picked from 36–48, the channels without radar checks (DFS).", 10.5f, Ui.DIM)

        val six = aps.count { it.band == Band.G6 }
        if (six > 0) {
            scr.space(10f)
            scr.text("6 GHz: $six network${if (six > 1) "s" else ""}", 12f, Ui.DIM)
        }
    }
}

/** Bar chart of crowding scores for 2.4 GHz channels 1..13; the best channel is highlighted. */
class ChannelChart(ctx: Context, private val scores: DoubleArray, private val best: Int, private val labelSize: Float) : View(ctx) {
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.DIM
        textSize = labelSize
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        val n = 13
        val w = width.toFloat() / n
        val chartH = height - labelSize * 1.6f
        val max = (1..13).maxOf { scores[it] }.coerceAtLeast(0.5)
        for (ch in 1..n) {
            val x = (ch - 1) * w
            val h = (scores[ch] / max * chartH).toFloat().coerceAtLeast(2f)
            bar.color = when {
                ch == best -> ACCENT
                ch == 1 || ch == 6 || ch == 11 -> 0xFF607D8B.toInt()
                else -> 0xFF37474F.toInt()
            }
            canvas.drawRect(x + w * 0.15f, chartH - h, x + w * 0.85f, chartH, bar)
            canvas.drawText("$ch", x + w / 2, height.toFloat() - labelSize * 0.3f, label)
        }
    }
}
