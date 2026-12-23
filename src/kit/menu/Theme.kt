package adm.kit.menu

data class MenuTheme(
    val shade: Int = 0x70000000,
    val bg: Int = 0xEE181A20.toInt(),
    val header: Int = 0xF512141A.toInt(),
    val surface: Int = 0xFF222631.toInt(),
    val surfaceOn: Int = 0xFF28344D.toInt(),
    val accent: Int = 0xFF5E9BFF.toInt(),
    val hover: Int = 0x18FFFFFF,
    val border: Int = 0xFF2D3342.toInt(),
    val text: Int = 0xFFFFFFFF.toInt(),
    val muted: Int = 0xFFA5ABB8.toInt(),
    val dim: Int = 0xFF596070.toInt(),
)
