package com.sf12.realimage.preprocess

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PreprocessLab(
                decode = { uri -> decodeImage(uri) }
            )
        }
    }

    private suspend fun decodeImage(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
    }
}

private data class ImageReport(
    val width: Int,
    val height: Int,
    val meanRed: Double,
    val meanGreen: Double,
    val meanBlue: Double,
    val clippedPixels: Int,
    val totalPixels: Int,
    val linearMeanRed: Double,
    val linearMeanGreen: Double,
    val linearMeanBlue: Double
) {
    val clippedPercent: Double
        get() = if (totalPixels == 0) 0.0 else clippedPixels * 100.0 / totalPixels
}

private fun analyse(bitmap: Bitmap): ImageReport {
    val width = bitmap.width
    val height = bitmap.height
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

    var red = 0.0
    var green = 0.0
    var blue = 0.0
    var linearRed = 0.0
    var linearGreen = 0.0
    var linearBlue = 0.0
    var clipped = 0

    fun toLinear(encoded: Double): Double =
        if (encoded <= 0.04045) encoded / 12.92
        else Math.pow((encoded + 0.055) / 1.055, 2.4)

    for (pixel in pixels) {
        val r = ((pixel shr 16) and 0xFF) / 255.0
        val g = ((pixel shr 8) and 0xFF) / 255.0
        val b = (pixel and 0xFF) / 255.0
        red += r
        green += g
        blue += b
        linearRed += toLinear(r)
        linearGreen += toLinear(g)
        linearBlue += toLinear(b)
        if (r >= 254.5 / 255.0 || g >= 254.5 / 255.0 || b >= 254.5 / 255.0) clipped++
    }

    val count = pixels.size.coerceAtLeast(1).toDouble()
    return ImageReport(
        width, height,
        red / count, green / count, blue / count,
        clipped, pixels.size,
        linearRed / count, linearGreen / count, linearBlue / count
    )
}

private fun percent(value: Double): String = "${(value * 100.0).roundToInt()}%"

@Composable
private fun PreprocessLab(decode: suspend (Uri) -> Bitmap?) {
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var report by remember { mutableStateOf<ImageReport?>(null) }
    var fileLabel by remember { mutableStateOf("No image selected") }
    var status by remember { mutableStateOf("Choose a JPEG, PNG or WebP image to inspect.") }
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                status = "Decoding image…"
                try {
                    val decoded = decode(uri)
                    if (decoded == null) {
                        status = "This file could not be decoded by Android's standard image decoder."
                    } else {
                        bitmap = decoded
                        report = withContext(Dispatchers.Default) { analyse(decoded) }
                        fileLabel = uri.lastPathSegment ?: "Selected image"
                        status = "Analysis complete. Source pixels were not modified."
                    }
                } catch (error: Exception) {
                    status = "Could not read image: ${error.message ?: "unknown error"}"
                }
            }
        }
    }

    MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme()) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("REAL IMAGE", color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge)
                Text("Preprocess Lab", style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold)
                Text(
                    "A separate test bench for inspecting image data before the main learning pipeline.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Button(
                    onClick = { picker.launch(arrayOf("image/jpeg", "image/png", "image/webp")) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Choose test image") }
                Text(fileLabel, style = MaterialTheme.typography.labelMedium)
                Text(status, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary)

                bitmap?.let { selected ->
                    Image(
                        bitmap = selected.asImageBitmap(),
                        contentDescription = "Selected source image",
                        modifier = Modifier.fillMaxWidth().height(240.dp)
                    )
                }

                report?.let { data ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Source inspection", style = MaterialTheme.typography.titleLarge)
                            Text("Dimensions: ${data.width} × ${data.height}")
                            Text("Mean encoded sRGB")
                            Text("R ${percent(data.meanRed)}   G ${percent(data.meanGreen)}   B ${percent(data.meanBlue)}")
                            Text("Mean linear-light RGB")
                            Text("R ${percent(data.linearMeanRed)}   G ${percent(data.linearMeanGreen)}   B ${percent(data.linearMeanBlue)}")
                            Text("Pixels with at least one near-clipped channel: ${data.clippedPixels} / ${data.totalPixels} (${String.format("%.2f", data.clippedPercent)}%)")
                        }
                    }
                }

                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("What this test does", fontWeight = FontWeight.SemiBold)
                        Text("• Reads the selected rendered image without applying a look.")
                        Text("• Calculates encoded sRGB and linear-light channel averages.")
                        Text("• Counts pixels with any channel near the upper clipping limit.")
                        Text("• Keeps the original bitmap unchanged.")
                        Spacer(Modifier.height(2.dp))
                        Text("Important limitation", fontWeight = FontWeight.SemiBold)
                        Text("This first test uses Android's standard bitmap decoder. It is not a RAW/DNG development pipeline and cannot recover information already clipped or discarded by a JPEG.")
                    }
                }
                OutlinedButton(
                    onClick = {
                        bitmap = null
                        report = null
                        fileLabel = "No image selected"
                        status = "Choose another image to inspect."
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Clear test") }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}
