package dev.watchlab.speedcheck

import dev.watchlab.wearkit.SimpleTileService

class SpeedTile : SimpleTileService() {
    override val launch = MainActivity::class.java
    override val appName = "SpeedCheck"
    override val accent = ACCENT
}
