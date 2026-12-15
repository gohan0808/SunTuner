package io.washy.sm8750.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun NavIcon(label: String, icon: @Composable () -> Unit) {
    Box(Modifier.semantics { contentDescription = label }) { icon() }
}

@Composable
internal fun VoltageNavIcon() {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.56f, h * 0.08f)
            lineTo(w * 0.22f, h * 0.54f)
            lineTo(w * 0.48f, h * 0.54f)
            lineTo(w * 0.42f, h * 0.92f)
            lineTo(w * 0.78f, h * 0.46f)
            lineTo(w * 0.52f, h * 0.46f)
            close()
        }
        drawPath(path, color = tint, style = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun BenchmarkNavIcon() {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.09f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.22f, h * 0.22f),
            size = Size(w * 0.56f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
            style = stroke,
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.37f, h * 0.37f),
            size = Size(w * 0.26f, h * 0.26f),
            cornerRadius = CornerRadius(w * 0.04f, w * 0.04f),
            style = stroke,
        )
        val pins = listOf(0.36f, 0.50f, 0.64f)
        pins.forEach { p ->
            drawLine(tint, Offset(w * p, h * 0.08f), Offset(w * p, h * 0.22f), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
            drawLine(tint, Offset(w * p, h * 0.78f), Offset(w * p, h * 0.92f), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
            drawLine(tint, Offset(w * 0.08f, h * p), Offset(w * 0.22f, h * p), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
            drawLine(tint, Offset(w * 0.78f, h * p), Offset(w * 0.92f, h * p), strokeWidth = w * 0.08f, cap = StrokeCap.Round)
        }
    }
}

@Composable
internal fun CrashLogNavIcon() {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.22f, h * 0.12f),
            size = Size(w * 0.56f, h * 0.76f),
            cornerRadius = CornerRadius(w * 0.08f),
            style = Stroke(width = w * 0.08f),
        )
        for (row in listOf(0.36f, 0.50f, 0.64f)) {
            drawLine(tint, Offset(w * 0.37f, h * row), Offset(w * 0.63f, h * row), w * 0.07f, StrokeCap.Round)
        }
    }
}

@Composable
internal fun SettingsNavIcon() {
    val tint = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val stroke = size.width * 0.08f
        drawCircle(tint, size.width * 0.30f, style = Stroke(stroke))
        drawCircle(tint, size.width * 0.10f, style = Stroke(stroke))
        repeat(8) { tooth ->
            rotate(tooth * 45f) {
                drawLine(tint, Offset(center.x, size.height * 0.08f), Offset(center.x, size.height * 0.20f), stroke, StrokeCap.Round)
            }
        }
    }
}
