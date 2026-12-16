package dev.margbug.mydouyin.space

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.platform.containers.LocalWindowContainerParamsUpdater
import com.pico.spatial.ui.platform.resize.ContainerResizeRestriction
import dev.margbug.mydouyin.space.content.HomePage

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        DefaultWindowContainer {
            PicoTheme {
                val window = LocalWindowContainerParamsUpdater.current
                LaunchedEffect(window) {
                    window.setResizeRestriction(ContainerResizeRestriction.NonUniformResizable)
                }
                Box(Modifier.windowConstraints(
                    minWidth = 800.dp, minHeight = 720.dp,
                    maxWidth = 1920.dp, maxHeight = 1800.dp,
                )) {
                    HomePage()
                }
            }
        }
    }
