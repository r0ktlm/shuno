package app.shuno.voice.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Custom 24x24 thin-stroke (1.75dp, round cap/join) icon set matching design/DESIGN.html.
 */
object ShunoIcons {
    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .apply(block)
            .build()

    private val strokeColor = SolidColor(Color.Black)

    val Mic by lazy {
        icon("mic") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3f); horizontalLineTo(12f)
                // Rounded rect x=9 y=3 w=6 h=11 rx=3
                moveTo(9f, 6f); arcTo(3f, 3f, 0f, false, true, 15f, 6f); verticalLineTo(11f)
                arcTo(3f, 3f, 0f, false, true, 9f, 11f); close()
                moveTo(5.5f, 11.5f); arcTo(6.5f, 6.5f, 0f, false, false, 18.5f, 11.5f)
                moveTo(12f, 18f); verticalLineTo(21f)
            }
        }
    }

    val Search by lazy {
        icon("search") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(17.5f, 11f); arcTo(6.5f, 6.5f, 0f, true, true, 4.5f, 11f); arcTo(6.5f, 6.5f, 0f, true, true, 17.5f, 11f)
                moveTo(16f, 16f); lineTo(20.5f, 20.5f)
            }
        }
    }

    val Settings by lazy {
        icon("settings") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 7f); horizontalLineTo(13f); moveTo(17f, 7f); horizontalLineTo(20f)
                moveTo(4f, 17f); horizontalLineTo(7f); moveTo(11f, 17f); horizontalLineTo(20f)
                moveTo(17f, 7f); arcTo(2f, 2f, 0f, true, true, 13f, 7f); arcTo(2f, 2f, 0f, true, true, 17f, 7f)
                moveTo(11f, 17f); arcTo(2f, 2f, 0f, true, true, 7f, 17f); arcTo(2f, 2f, 0f, true, true, 11f, 17f)
            }
        }
    }

    val FileImport by lazy {
        icon("file") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 15f); verticalLineTo(4f)
                moveTo(8f, 8f); lineTo(12f, 4f); lineTo(16f, 8f)
                moveTo(5f, 14f); verticalLineTo(18f); arcTo(2f, 2f, 0f, false, false, 7f, 20f)
                horizontalLineTo(17f); arcTo(2f, 2f, 0f, false, false, 19f, 18f); verticalLineTo(14f)
            }
        }
    }

    val Download by lazy {
        icon("download") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 4f); verticalLineTo(15f)
                moveTo(8f, 11f); lineTo(12f, 15f); lineTo(16f, 11f)
                moveTo(5f, 19.5f); horizontalLineTo(19f)
            }
        }
    }

    val Back by lazy {
        icon("back") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(19.5f, 12f); horizontalLineTo(4.5f)
                moveTo(11f, 5.5f); lineTo(4.5f, 12f); lineTo(11f, 18.5f)
            }
        }
    }

    val Next by lazy {
        icon("next") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9.5f, 5.5f); lineTo(16f, 12f); lineTo(9.5f, 18.5f)
            }
        }
    }

    val Down by lazy {
        icon("down") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 5f); verticalLineTo(19f)
                moveTo(6f, 13f); lineTo(12f, 19f); lineTo(18f, 13f)
            }
        }
    }

    val More by lazy {
        icon("more") {
            path(fill = strokeColor) {
                moveTo(13.3f, 5.5f); arcTo(1.3f, 1.3f, 0f, true, true, 10.7f, 5.5f); arcTo(1.3f, 1.3f, 0f, true, true, 13.3f, 5.5f)
                moveTo(13.3f, 12f); arcTo(1.3f, 1.3f, 0f, true, true, 10.7f, 12f); arcTo(1.3f, 1.3f, 0f, true, true, 13.3f, 12f)
                moveTo(13.3f, 18.5f); arcTo(1.3f, 1.3f, 0f, true, true, 10.7f, 18.5f); arcTo(1.3f, 1.3f, 0f, true, true, 13.3f, 18.5f)
            }
        }
    }

    val Share by lazy {
        icon("share") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(20.5f, 5.5f); arcTo(2.5f, 2.5f, 0f, true, true, 15.5f, 5.5f); arcTo(2.5f, 2.5f, 0f, true, true, 20.5f, 5.5f)
                moveTo(8.5f, 12f); arcTo(2.5f, 2.5f, 0f, true, true, 3.5f, 12f); arcTo(2.5f, 2.5f, 0f, true, true, 8.5f, 12f)
                moveTo(20.5f, 18.5f); arcTo(2.5f, 2.5f, 0f, true, true, 15.5f, 18.5f); arcTo(2.5f, 2.5f, 0f, true, true, 20.5f, 18.5f)
                moveTo(8.2f, 10.8f); lineTo(15.8f, 6.7f)
                moveTo(8.2f, 13.2f); lineTo(15.8f, 17.3f)
            }
        }
    }

    val Play by lazy {
        icon("play") {
            path(fill = strokeColor) {
                moveTo(8f, 5.2f); verticalLineTo(18.8f); lineTo(19f, 12f); close()
            }
        }
    }

    val Pause by lazy {
        icon("pause") {
            path(stroke = strokeColor, strokeLineWidth = 3.2f, strokeLineCap = StrokeCap.Round) {
                moveTo(8.5f, 5.5f); verticalLineTo(18.5f)
                moveTo(15.5f, 5.5f); verticalLineTo(18.5f)
            }
        }
    }

    val Stop by lazy {
        icon("stop") {
            path(fill = strokeColor) {
                moveTo(8.5f, 6.5f); horizontalLineTo(15.5f); arcTo(2f, 2f, 0f, false, true, 17.5f, 8.5f)
                verticalLineTo(15.5f); arcTo(2f, 2f, 0f, false, true, 15.5f, 17.5f)
                horizontalLineTo(8.5f); arcTo(2f, 2f, 0f, false, true, 6.5f, 15.5f)
                verticalLineTo(8.5f); arcTo(2f, 2f, 0f, false, true, 8.5f, 6.5f); close()
            }
        }
    }

    val Bookmark by lazy {
        icon("bookmark") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(7f, 4f); horizontalLineTo(17f); verticalLineTo(20f); lineTo(12f, 16f); lineTo(7f, 20f); close()
            }
        }
    }

    val Check by lazy {
        icon("check") {
            path(stroke = strokeColor, strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 12.5f); lineTo(9.5f, 17f); lineTo(19f, 7.5f)
            }
        }
    }

    val Close by lazy {
        icon("close") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round) {
                moveTo(6f, 6f); lineTo(18f, 18f); moveTo(18f, 6f); lineTo(6f, 18f)
            }
        }
    }

    val Plus by lazy {
        icon("plus") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 5f); verticalLineTo(19f); moveTo(5f, 12f); horizontalLineTo(19f)
            }
        }
    }

    val Back5 by lazy {
        icon("back5") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4.5f, 12f); arcTo(7.5f, 7.5f, 0f, true, false, 6.9f, 6.5f)
                moveTo(7f, 3f); verticalLineTo(7f); horizontalLineTo(11f)
            }
        }
    }

    val Forward5 by lazy {
        icon("forward5") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(19.5f, 12f); arcTo(7.5f, 7.5f, 0f, true, true, 17.1f, 6.5f)
                moveTo(17f, 3f); verticalLineTo(7f); horizontalLineTo(13f)
            }
        }
    }

    val Bell by lazy {
        icon("bell") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6f, 16.5f); verticalLineTo(11f); arcTo(6f, 6f, 0f, false, true, 18f, 11f)
                verticalLineTo(16.5f); lineTo(19.5f, 18f); horizontalLineTo(4.5f); close()
                moveTo(10f, 20.5f); horizontalLineTo(14f)
            }
        }
    }

    val ButtonIcon by lazy {
        icon("button") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(7.5f, 3f); horizontalLineTo(16.5f); arcTo(2.5f, 2.5f, 0f, false, true, 19f, 5.5f)
                verticalLineTo(18.5f); arcTo(2.5f, 2.5f, 0f, false, true, 16.5f, 21f)
                horizontalLineTo(7.5f); arcTo(2.5f, 2.5f, 0f, false, true, 5f, 18.5f)
                verticalLineTo(5.5f); arcTo(2.5f, 2.5f, 0f, false, true, 7.5f, 3f); close()
            }
            path(fill = strokeColor) {
                moveTo(16.5f, 12f); arcTo(2f, 2f, 0f, true, true, 12.5f, 12f); arcTo(2f, 2f, 0f, true, true, 16.5f, 12f)
            }
        }
    }

    val Language by lazy {
        icon("language") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(20.5f, 12f); arcTo(8.5f, 8.5f, 0f, true, true, 3.5f, 12f); arcTo(8.5f, 8.5f, 0f, true, true, 20.5f, 12f)
                moveTo(3.5f, 12f); horizontalLineTo(20.5f)
                moveTo(12f, 3.5f); curveTo(17f, 8.5f, 17f, 15.5f, 12f, 20.5f)
                moveTo(12f, 3.5f); curveTo(7f, 8.5f, 7f, 15.5f, 12f, 20.5f)
            }
        }
    }

    val Trash by lazy {
        icon("trash") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4.5f, 7f); horizontalLineTo(19.5f)
                moveTo(9.5f, 7f); verticalLineTo(4.5f); horizontalLineTo(14.5f); verticalLineTo(7f)
                moveTo(6.5f, 7f); lineTo(7.5f, 20f); horizontalLineTo(16.5f); lineTo(17.5f, 7f)
            }
        }
    }

    val Edit by lazy {
        icon("edit") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 19f); lineTo(5.8f, 15.2f); lineTo(16f, 5f); lineTo(19f, 8f); lineTo(8.8f, 18.2f); close()
                moveTo(13.5f, 7.5f); lineTo(16.5f, 10.5f)
            }
        }
    }

    val Copy by lazy {
        icon("copy") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(10.5f, 8.5f); horizontalLineTo(17.5f); arcTo(2f, 2f, 0f, false, true, 19.5f, 10.5f)
                verticalLineTo(17.5f); arcTo(2f, 2f, 0f, false, true, 17.5f, 19.5f)
                horizontalLineTo(10.5f); arcTo(2f, 2f, 0f, false, true, 8.5f, 17.5f)
                verticalLineTo(10.5f); arcTo(2f, 2f, 0f, false, true, 10.5f, 8.5f); close()
                moveTo(15.5f, 5.5f); verticalLineTo(4.5f); horizontalLineTo(4.5f); verticalLineTo(15.5f); horizontalLineTo(5.5f)
            }
        }
    }

    val TextLines by lazy {
        icon("text") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round) {
                moveTo(5f, 6f); horizontalLineTo(19f)
                moveTo(5f, 11f); horizontalLineTo(19f)
                moveTo(5f, 16f); horizontalLineTo(13f)
            }
        }
    }

    val Captions by lazy {
        icon("captions") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5.5f, 5.5f); horizontalLineTo(18.5f); arcTo(2f, 2f, 0f, false, true, 20.5f, 7.5f)
                verticalLineTo(16.5f); arcTo(2f, 2f, 0f, false, true, 18.5f, 18.5f)
                horizontalLineTo(5.5f); arcTo(2f, 2f, 0f, false, true, 3.5f, 16.5f)
                verticalLineTo(7.5f); arcTo(2f, 2f, 0f, false, true, 5.5f, 5.5f); close()
                moveTo(7f, 14.5f); horizontalLineTo(13f); moveTo(15.5f, 14.5f); horizontalLineTo(17f)
                moveTo(7f, 11f); horizontalLineTo(9f); moveTo(11.5f, 11f); horizontalLineTo(17f)
            }
        }
    }

    val AudioEq by lazy {
        icon("audio") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round) {
                moveTo(4f, 11.5f); verticalLineTo(12.5f)
                moveTo(8f, 8f); verticalLineTo(16f)
                moveTo(12f, 5f); verticalLineTo(19f)
                moveTo(16f, 8f); verticalLineTo(16f)
                moveTo(20f, 11.5f); verticalLineTo(12.5f)
            }
        }
    }

    val Undo by lazy {
        icon("undo") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(8.5f, 5f); lineTo(4.5f, 9f); lineTo(8.5f, 13f)
                moveTo(5f, 9f); horizontalLineTo(14f); arcTo(5f, 5f, 0f, false, true, 14f, 19f); horizontalLineTo(11f)
            }
        }
    }

    val Plane by lazy {
        icon("plane") {
            path(stroke = strokeColor, strokeLineWidth = 1.5f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3f); curveTo(11f, 3f, 10.5f, 4.2f, 10.5f, 5.5f); verticalLineTo(9.5f)
                lineTo(3.5f, 14f); verticalLineTo(16f); lineTo(10.5f, 14f); verticalLineTo(18f)
                lineTo(8.5f, 19.5f); verticalLineTo(21f); lineTo(12f, 20f); lineTo(15.5f, 21f)
                verticalLineTo(19.5f); lineTo(13.5f, 18f); verticalLineTo(14f); lineTo(20.5f, 16f)
                verticalLineTo(14f); lineTo(13.5f, 9.5f); verticalLineTo(5.5f)
                curveTo(13.5f, 4.2f, 13f, 3f, 12f, 3f); close()
            }
        }
    }

    val Words by lazy {
        icon("words") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 18f); lineTo(8.5f, 6f); horizontalLineTo(9.5f); lineTo(14f, 18f)
                moveTo(5.5f, 14f); horizontalLineTo(12.5f)
                moveTo(17f, 9f); verticalLineTo(18f)
                moveTo(17f, 13f); arcTo(2.5f, 2.5f, 0f, true, false, 17f, 15f)
            }
        }
    }

    val Info by lazy {
        icon("info") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(20.5f, 12f); arcTo(8.5f, 8.5f, 0f, true, true, 3.5f, 12f); arcTo(8.5f, 8.5f, 0f, true, true, 20.5f, 12f)
                moveTo(12f, 11f); verticalLineTo(16f)
                moveTo(12f, 8f); horizontalLineTo(12.01f)
            }
        }
    }

    val Storage by lazy {
        icon("storage") {
            path(stroke = strokeColor, strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 6.5f); curveTo(5f, 3.2f, 19f, 3.2f, 19f, 6.5f); verticalLineTo(17.5f)
                curveTo(19f, 20.8f, 5f, 20.8f, 5f, 17.5f); close()
                moveTo(5f, 6.5f); curveTo(5f, 9.8f, 19f, 9.8f, 19f, 6.5f)
                moveTo(5f, 12f); curveTo(5f, 15.3f, 19f, 15.3f, 19f, 12f)
            }
        }
    }
}
