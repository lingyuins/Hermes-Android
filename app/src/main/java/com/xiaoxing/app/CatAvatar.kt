package com.xiaoxing.app

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale

/** Draw at the requested density, including the compact keyboard header. */
@Composable
internal fun CatAvatar(modifier: Modifier) {
    Canvas(modifier) {
        scale(size.width / 100f, pivot = Offset.Zero) {
            val fur = Brush.verticalGradient(listOf(Color(0xff443e43), Color(0xff19161b), Color(0xff09090d)), 32f, 86f)
            drawPath(Path().apply {
                moveTo(78f, 67f); cubicTo(75f, 38f, 61f, 18f, 79f, 15f)
                quadraticTo(89f, 13f, 89f, 23f)
            }, Color(0xff19161a), style = Stroke(12f, cap = StrokeCap.Round))
            drawPath(Path().apply {
                moveTo(10f, 77f); quadraticTo(7f, 67f, 17f, 53f)
                quadraticTo(17f, 34f, 23f, 28f); quadraticTo(30f, 27f, 39f, 39f)
                quadraticTo(49f, 36f, 57f, 39f); quadraticTo(69f, 26f, 75f, 29f)
                quadraticTo(80f, 33f, 80f, 54f); quadraticTo(94f, 68f, 87f, 79f)
                quadraticTo(47f, 88f, 10f, 77f)
            }, fur)
            for (side in listOf(1f,-1f)) scale(side, 1f, Offset(49f, 55f)) {
                drawPath(Path().apply {
                    moveTo(22f, 48f); quadraticTo(23f, 39f, 25f, 35f)
                    lineTo(34f, 42f); close()
                }, Color(0xffa85e51))
                drawCircle(Color(0xffffc946), 7f, Offset(36f, 60f))
                drawCircle(Color(0xff0c090b), 5.5f, Offset(37f, 58f))
                drawCircle(Color.White, 1.6f, Offset(35f, 56f))
                drawOval(fur, Offset(5f, 71f), Size(25f, 13f))
                for (y in listOf(67f, 71f)) drawLine(Color(0xff82767c), Offset(35f,y), Offset(13f, y + (y-68f)*1.6f), .65f)
            }
            drawOval(Color(0xffd18f88), Offset(46f, 67f), Size(6f,3.5f))
        }
    }
}
