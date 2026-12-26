package mii

import android.content.Context

class Android(context: Context) : JavaPlatform() {
    override val name = "Android"
    override val database: String = context.getDatabasePath("mii.db").apply { parentFile?.mkdirs() }.path
}
