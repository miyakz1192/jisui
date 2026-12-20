package io.github.miyakz1192.jisui

import androidx.compose.foundation.Canvas
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke

/** 写真(4:3)が画面に収まって映る範囲。画面の中央に、上下か左右を合わせて置かれる */
fun photoArea(screen: Size, aspect: Float = 4f / 3f): Rect {
    return if (screen.width / screen.height > aspect) {
        val w = screen.height * aspect
        Rect(Offset((screen.width - w) / 2, 0f), Size(w, screen.height))
    } else {
        val h = screen.width / aspect
        Rect(Offset(0f, (screen.height - h) / 2), Size(screen.width, h))
    }
}

/**
 * 目安の枠。写真の範囲の内側に、余白 margin を残した枠を描く。
 * 見開きをこの枠いっぱいに収めると、1ページあたりの画素が最も多くなる。
 */
@androidx.compose.runtime.Composable
fun GuideFrame(modifier: Modifier = Modifier, margin: Float = 0.04f) {
    Canvas(modifier) {
        val area = photoArea(size)
        val mx = area.width * margin
        val my = area.height * margin
        val frame = Rect(area.left + mx, area.top + my, area.right - mx, area.bottom - my)
        drawRect(
            color = Color(0xCCFFEB3B),
            topLeft = frame.topLeft,
            size = frame.size,
            style = Stroke(width = 4f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(24f, 16f))),
        )
        // 綴じ目を合わせる目安(中央の縦線)
        drawLine(
            color = Color(0x88FFEB3B),
            start = Offset(frame.center.x, frame.top),
            end = Offset(frame.center.x, frame.bottom),
            strokeWidth = 2f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 12f)),
        )
    }
}
