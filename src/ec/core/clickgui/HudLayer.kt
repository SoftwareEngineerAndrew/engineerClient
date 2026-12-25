package adm.ec.clickgui

object HudLayer {
    @Volatile
    var lastSlowestWidget: String = ""

    @Volatile
    var lastSlowestWidgetNs: Long = 0L
}
