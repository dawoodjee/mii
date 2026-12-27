package com.adawoodjee.mii

import android.app.Application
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
        setContent { MiiApp((application as MiiApplication).app) }
    }
}
