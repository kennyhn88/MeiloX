package com.ljyh.mei.ui.navigation

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.icons.GlasmioIconResolver
import io.github.neoruaa.glasmio.icons.LocalGlasmioIconResolver
import io.github.neoruaa.glasmio.icons.LocalGlasmioSymbolTypeface
import org.xmlpull.v1.XmlPullParser
import com.ljyh.mei.R

private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

private class AppleMusicTabIconResolver(context: Context) : GlasmioIconResolver {
    private val resources = context.resources
    private val icons = mutableMapOf<String, ImageVector>()
    private val resourceBySymbol = mapOf(
        "house.fill" to R.drawable.apple_music_tab_home,
        "safari.fill" to R.drawable.apple_music_tab_browse,
        "music.note.square.stack.fill" to R.drawable.apple_music_tab_library,
        "dot.radiowaves.left.and.right" to R.drawable.apple_music_tab_radio,
        "radio.fill" to R.drawable.apple_music_tab_radio,
        "magnifyingglass" to R.drawable.apple_music_tab_search,
    )

    override fun resolve(systemName: String): ImageVector? {
        val resourceId = resourceBySymbol[systemName] ?: return null
        return icons.getOrPut(systemName) { readVector(resourceId, systemName) }
    }

    private fun readVector(@DrawableRes resourceId: Int, name: String): ImageVector {
        val parser = resources.getXml(resourceId)
        var viewportWidth = 56f
        var viewportHeight = 56f
        val paths = mutableListOf<VectorPath>()

        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "vector" -> {
                            viewportWidth = parser.getAttributeFloatValue(
                                ANDROID_NAMESPACE,
                                "viewportWidth",
                                viewportWidth,
                            )
                            viewportHeight = parser.getAttributeFloatValue(
                                ANDROID_NAMESPACE,
                                "viewportHeight",
                                viewportHeight,
                            )
                        }

                        "path" -> {
                            val pathData = parser.getAttributeValue(ANDROID_NAMESPACE, "pathData")
                                ?: error("Vector drawable $name has a path without pathData")
                            val fillType = if (parser.getAttributeIntValue(
                                    ANDROID_NAMESPACE,
                                    "fillType",
                                    0,
                                ) == 1
                            ) {
                                PathFillType.EvenOdd
                            } else {
                                PathFillType.NonZero
                            }
                            val fillAlpha = parser.getAttributeFloatValue(
                                ANDROID_NAMESPACE,
                                "fillAlpha",
                                1f,
                            )
                            paths += VectorPath(pathData, fillType, fillAlpha)
                        }
                    }
                }
                event = parser.next()
            }
        } finally {
            parser.close()
        }

        return ImageVector.Builder(
            name = name,
            defaultWidth = 56.dp,
            defaultHeight = 56.dp,
            viewportWidth = viewportWidth,
            viewportHeight = viewportHeight,
        ).apply {
            paths.forEach { vectorPath ->
                addPath(
                    pathData = PathParser().parsePathString(vectorPath.pathData).toNodes(),
                    pathFillType = vectorPath.fillType,
                    fill = SolidColor(Color.Black),
                    fillAlpha = vectorPath.fillAlpha,
                )
            }
        }.build()
    }

    private data class VectorPath(
        val pathData: String,
        val fillType: PathFillType,
        val fillAlpha: Float,
    )
}

@Composable
internal fun AppleMusicTabIconProvider(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val resolver = remember(context) { AppleMusicTabIconResolver(context) }

    CompositionLocalProvider(
        LocalGlasmioIconResolver provides resolver,
        // Force SfIcon to use the resolver for this subtree instead of the app-wide SF font.
        LocalGlasmioSymbolTypeface provides null,
        content = content,
    )
}
