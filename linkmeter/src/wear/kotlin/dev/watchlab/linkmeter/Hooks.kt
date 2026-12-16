package dev.watchlab.linkmeter

import android.content.Context

/** Watch flavor: refresh the tile / complication after new results. */
object Hooks {
    fun refresh(ctx: Context) {
        SignalComplication.refresh(ctx)
    }
}
