package dev.watchlab.linkmeter

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest

/** Wi-Fi signal strength complication (short text or a ranged gauge from -100 to -30 dBm). */
class SignalComplication : ComplicationDataSourceService() {

    override fun onComplicationRequest(request: ComplicationRequest, listener: ComplicationRequestListener) {
        listener.onComplicationData(build(request.complicationType, currentRssi()))
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? = build(type, -55)

    @Suppress("DEPRECATION")
    private fun currentRssi(): Int? {
        val wm = applicationContext.getSystemService(WifiManager::class.java) ?: return null
        val info = wm.connectionInfo ?: return null
        return info.rssi.takeIf { it in -110..-1 } // -127 means not connected
    }

    private fun build(type: ComplicationType, rssi: Int?): ComplicationData {
        val tap = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val desc = PlainComplicationText.Builder(if (rssi == null) "Wi-Fi not connected" else "Wi-Fi signal $rssi dBm").build()
        val value = PlainComplicationText.Builder(rssi?.toString() ?: "--").build()
        val title = PlainComplicationText.Builder("Wi-Fi").build()
        return when (type) {
            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(
                (rssi ?: -100).toFloat().coerceIn(-100f, -30f), -100f, -30f, desc
            ).setText(value).setTitle(title).setTapAction(tap).build()
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(value, desc).setTitle(title).setTapAction(tap).build()
            else -> NoDataComplicationData()
        }
    }

    companion object {
        fun refresh(ctx: Context) {
            runCatching {
                ComplicationDataSourceUpdateRequester.create(ctx, ComponentName(ctx, SignalComplication::class.java)).requestUpdateAll()
            }
        }
    }
}
