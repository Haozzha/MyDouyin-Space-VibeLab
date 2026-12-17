package dev.margbug.mydouyin.space

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.platform.containers.LocalWindowContainerParamsUpdater
import com.pico.spatial.ui.platform.resize.ContainerResizeRestriction
import dev.margbug.mydouyin.space.content.HomePage
import dev.margbug.mydouyin.space.content.WindowLayout

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        DefaultWindowContainer {
            PicoTheme {
                val window = LocalWindowContainerParamsUpdater.current
                LaunchedEffect(window) {
                    window.setResizeRestriction(ContainerResizeRestriction.NonUniformResizable)
                }
                Box(Modifier.windowConstraints(
                    minWidth = WindowLayout.minimum.width, minHeight = WindowLayout.minimum.height,
                    maxWidth = WindowLayout.maximum.width, maxHeight = WindowLayout.maximum.height,
                )) {
                    HomePage()
                }
            }
        }
    }
