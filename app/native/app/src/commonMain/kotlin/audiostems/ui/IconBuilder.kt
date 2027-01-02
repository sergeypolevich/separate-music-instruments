package audiostems.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The page's icon grid: 24 units, lines 1.75 wide with round ends; colours come from Icon's tint. */
class IconScope(private val builder: ImageVector.Builder) {
    fun shape(d: String, fill: Boolean, stroke: Boolean, evenOdd: Boolean, alpha: Float) {
        builder.addPath(
            PathParser().parsePathString(d).toNodes(),
            pathFillType = if (evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
            fill = if (fill) SolidColor(Color.Black) else null, fillAlpha = alpha,
            stroke = if (stroke) SolidColor(Color.Black) else null, strokeAlpha = alpha, strokeLineWidth = 1.75f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        )
    }

    fun group(scale: Float, x: Float, y: Float, content: IconScope.() -> Unit) {
        builder.addGroup(scaleX = scale, scaleY = scale, translationX = x, translationY = y)
        content()
        builder.clearGroup()
    }
}

fun icon(name: String, content: IconScope.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).also { IconScope(it).content() }.build()
