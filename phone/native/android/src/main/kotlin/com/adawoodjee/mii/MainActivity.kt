package com.adawoodjee.mii

import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.MainScope
import mii.Android
import mii.App
import mii.MiiApp
import mii.Phone

/** Holds the till, so that it stays when Android closes and reopens the window. */
class MiiApplication : Application() {
    val app by lazy { MainScope().let { App(Phone(Android(this), it), it) } }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val light = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(light, light)
        // Not again when Android brings the window back by itself, or someone does from the list of open apps.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) follow(intent)
        setContent { MiiApp((application as MiiApplication).app) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    private fun follow(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let { (application as MiiApplication).app.openLink(it) }
    }
}
