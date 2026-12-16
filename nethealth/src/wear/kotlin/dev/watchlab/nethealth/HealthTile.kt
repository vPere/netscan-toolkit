package dev.watchlab.nethealth

import dev.watchlab.wearkit.SimpleTileService

class HealthTile : SimpleTileService() {
    override val launch = MainActivity::class.java
    override val appName = "NetHealth"
    override val accent = 0xFFF06292.toInt()
}
