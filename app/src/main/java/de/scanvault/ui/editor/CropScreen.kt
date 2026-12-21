package de.scanvault.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import de.scanvault.AppContainer
import de.scanvault.data.db.PageEntity
import de.scanvault.scan.ImageProcessor
import de.scanvault.ui.components.SubTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot

/**
 * Manueller Zuschnitt mit Perspektivkorrektur: vier Eckpunkte frei verschieben.
 * Gespeichert werden nur normierte Koordinaten; das Original bleibt unverändert.
 */
@Composable
fun CropScreen(c: AppContainer, pageId: Long, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val page by produceState<PageEntity?>(null, pageId) { value = c.db.pages().get(pageId) }
    val bmp by produceState<Bitmap?>(null, page?.originalPath) {
        val p = page ?: return@produceState
        value = withContext(Dispatchers.Default) { ImageProcessor.loadOriented(File(p.originalPath), 1600) }
    }
    var pts by remember(page?.id) {
        mutableStateOf(ImageProcessor.parseCrop(page?.crop)?.toList() ?: FULL)
    }

    Scaffold(topBar = { SubTopBar("Zuschneiden", onDone) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val b = bmp
            if (b == null || page == null) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Box(Modifier.aspectRatio(b.width.toFloat() / b.height)) {
                        Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                        val primary = MaterialTheme.colorScheme.primary
                        Canvas(
                            Modifier.fillMaxSize().pointerInput(Unit) {
                                var active = -1
                                detectDragGestures(
                                    onDragStart = { start ->
                                        val w = size.width.toFloat(); val h = size.height.toFloat()
                                        active = (0 until 4).minBy { i -> hypot(pts[2 * i] * w - start.x, pts[2 * i + 1] * h - start.y) }
                                    },
                                    onDrag = { change, drag ->
                                        change.consume()
                                        if (active < 0) return@detectDragGestures
                                        val w = size.width.toFloat(); val h = size.height.toFloat()
                                        val list = pts.toMutableList()
                                        list[2 * active] = (list[2 * active] + drag.x / w).coerceIn(0f, 1f)
                                        list[2 * active + 1] = (list[2 * active + 1] + drag.y / h).coerceIn(0f, 1f)
                                        pts = list
                                    },
                                    onDragEnd = { active = -1 },
                                )
                            }
                        ) {
                            val o = (0 until 4).map { Offset(pts[2 * it] * size.width, pts[2 * it + 1] * size.height) }
                            val path = Path().apply { moveTo(o[0].x, o[0].y); o.drop(1).forEach { lineTo(it.x, it.y) }; close() }
                            drawPath(path, primary.copy(alpha = 0.15f))
                            drawPath(path, primary, style = Stroke(width = 3.dp.toPx()))
                            o.forEach {
                                drawCircle(Color.White, radius = 14.dp.toPx(), center = it)
                                drawCircle(primary, radius = 10.dp.toPx(), center = it)
                            }
                        }
                    }
                }
            }
            Text("Ecken auf die Dokumentkanten ziehen. Die Perspektive wird automatisch entzerrt.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pts = FULL }) { Text("Ganze Seite") }
                OutlinedButton(onClick = { pts = ImageProcessor.parseCrop(page?.crop)?.toList() ?: FULL }) { Text("Zurücksetzen") }
                Button(onClick = {
                    val p = page ?: return@Button
                    scope.launch {
                        val crop = if (pts == FULL) null else ImageProcessor.formatCrop(pts.toFloatArray())
                        c.documents.updatePage(p.copy(crop = crop), invalidateOcr = true)
                        c.requestProcessing()
                        onDone()
                    }
                }) { Text("Übernehmen") }
            }
        }
    }
}

private val FULL = listOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
