package com.bledf.app.util

fun shouldStopServiceOnDestroy(isFinishing: Boolean, isChangingConfigurations: Boolean): Boolean {
    return isFinishing && !isChangingConfigurations
}