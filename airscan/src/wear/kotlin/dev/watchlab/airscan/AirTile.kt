package dev.watchlab.airscan

import dev.watchlab.wearkit.SimpleTileService

class AirTile : SimpleTileService() {
    override val launch = MainActivity::class.java
    override val appName = "AirScan"
    override val accent = 0xFF4DD0E1.toInt()
}
