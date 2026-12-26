package com.wimwave

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.wimwave.ui.Wimwave
import com.wimwave.ui.WimwaveTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val rig = (application as WimwaveApp).rig
        rig.open = { startActivity(Intent(this, OnAirActivity::class.java)) }
        setContent { WimwaveTheme { Wimwave(rig) } }
    }
}
