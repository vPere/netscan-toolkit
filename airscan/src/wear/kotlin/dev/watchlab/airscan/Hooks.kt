package dev.watchlab.airscan

import android.content.Context
import dev.watchlab.wearkit.SimpleTileService

/** Watch flavor: refresh the tile / complication after new results. */
object Hooks {
    fun refresh(ctx: Context) {
        SimpleTileService.refresh(ctx, AirTile::class.java)
    }
}
