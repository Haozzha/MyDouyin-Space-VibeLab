package dev.margbug.mydouyin.space.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import dev.margbug.mydouyin.space.SpaceStore
import dev.margbug.mydouyin.space.mainApp
import dev.margbug.mydouyin.tv.core.CoreRuntime

class SpatialApplication : Application() {
    lateinit var store: SpaceStore
        private set

    override fun onCreate() {
        super.onCreate()
        store = SpaceStore(this)
        launch(::mainApp)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        CoreRuntime.trimMemory(level)
    }
}
