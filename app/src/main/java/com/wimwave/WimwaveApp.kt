package com.wimwave

import android.app.Application

class WimwaveApp : Application() {
    val rig by lazy { Rig(this) }
}
