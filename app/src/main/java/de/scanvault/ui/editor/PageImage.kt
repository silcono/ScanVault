package de.scanvault.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import de.scanvault.data.db.PageEntity
import de.scanvault.scan.ImageProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Rendert eine Seite mit allen (nicht-destruktiven) Bearbeitungen im Hintergrund. */
@Composable
fun PageImage(page: PageEntity, maxEdge: Int, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Fit) {
    val key = listOf(page.originalPath, page.crop, page.rotation, page.filter, page.brightness, page.contrast, page.shadowReduction, maxEdge)
    val bmp by produceState<Bitmap?>(null, key) {
        value = withContext(Dispatchers.Default) { runCatching { ImageProcessor.render(page, maxEdge) }.getOrNull() }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) CircularProgressIndicator()
        else Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = contentScale)
    }
}
