package com.engineerclient.pov

// "Sharing FPS ❗" at NONE: shown as off (NumberSettingNoneMixin), nothing shared. Separate object: every slider text queries it;
// loading POV Previews from there would start it mid-startup.
object ShareFps {
    const val NONE = 15
    @JvmStatic fun showsNone(setting: String, value: Number): Boolean = setting == "Sharing FPS ❗" && value.toInt() <= NONE
}
