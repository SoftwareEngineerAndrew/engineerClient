package com.engineerclient.dungeon

// Terminal stands turn "Inactive Terminal" 61t after Storm's loud death hurt (582/660 lossless P3s; 62t 64, lag rest)
object TermStart {
    const val OPEN_AFTER_HURT = 61

    fun openAt(hurtTick: Int) = hurtTick + OPEN_AFTER_HURT

    // 1 ping early -> the click lands on the open tick; null once it's time to click
    fun left(openAt: Int?, now: Int, pingTicks: Int): Int? {
        if (openAt == null) return null
        return (openAt - pingTicks - now).takeIf { it in 1..OPEN_AFTER_HURT }
    }
}
