package dev.watchlab.lanfinder

import dev.watchlab.wearkit.SimpleTileService

class LanTile : SimpleTileService() {
    override val launch = MainActivity::class.java
    override val appName = "LanFinder"
    override val accent = 0xFFFFB74D.toInt()
}
