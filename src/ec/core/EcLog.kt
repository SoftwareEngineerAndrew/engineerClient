@file:Suppress("unused", "UNUSED_PARAMETER")

package com.engineerclient.debug

import adm.ec.AdmMod

object EcLog {
    @JvmStatic fun log(tag: String, msg: String) = AdmMod.logger.info("[{}] {}", tag, msg)
    @JvmStatic fun info(msg: String) = AdmMod.logger.info(msg)
    @JvmStatic fun warn(msg: String) = AdmMod.logger.warn(msg)
    @JvmStatic fun debug(msg: String) = AdmMod.logger.debug(msg)
    @JvmStatic fun error(msg: String, t: Throwable? = null) {
        if (t != null) AdmMod.logger.error(msg, t) else AdmMod.logger.error(msg)
    }
}
