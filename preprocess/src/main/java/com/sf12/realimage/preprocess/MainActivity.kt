package com.sf12.realimage.preprocess

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PreprocessLab { uri -> withContext(Dispatchers.IO) {
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        } } }
    }
}

private data class Stats(val r: Double, val g: Double, val b: Double, val clipped: Double, val samples: Int)
private data class ResultData(
    val output: Bitmap, val sourceSpace: String, val statsIn: Stats, val statsOut: Stats,
    val maxDelta: Int, val meanDelta: Double
)

private fun toLinear(v: Double) = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
private fun toSrgb(v: Double): Double {
    val c = v.coerceIn(0.0, 1.0)
    return if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1.0 / 2.4) - 0.055
}

private fun stats(bitmap: Bitmap): Stats {
    val step = max(1, max(bitmap.width, bitmap.height) / 900)
    val row = IntArray(bitmap.width)
    var r = 0.0; var g = 0.0; var b = 0.0; var clipped = 0; var n = 0
    var y = 0
    while (y < bitmap.height) {
        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        var x = 0
        while (x < bitmap.width) {
            val p = row[x]
            val rr = Color.red(p) / 255.0
            val gg = Color.green(p) / 255.0
            val bb = Color.blue(p) / 255.0
            r += rr; g += gg; b += bb
            if (rr >= 254.5 / 255.0 || gg >= 254.5 / 255.0 || bb >= 254.5 / 255.0) clipped++
            n++; x += step
        }
        y += step
    }
    val count = n.coerceAtLeast(1).toDouble()
    return Stats(r / count, g / count, b / count, clipped * 100.0 / count, n)
}

/*
 * Baseline preprocessing experiment:
 * Android exposes getPixels() as sRGB channel values. We explicitly move those
 * values into linear-light RGB, then encode them back to sRGB without changing
 * exposure, white balance, contrast, saturation, or detail.
 * This is a reversible working-space step, not camera calibration.
 */
private fun preprocess(source: Bitmap): ResultData {
    val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    val inputRow = IntArray(source.width)
    val outputRow = IntArray(source.width)
    var maxDelta = 0
    var deltaSum = 0L
    var deltaCount = 0L
    for (y in 0 until source.height) {
        source.getPixels(inputRow, 0, source.width, 0, y, source.width, 1)
        for (x in inputRow.indices) {
            val p = inputRow[x]
            val r = Color.red(p) / 255.0
            val g = Color.green(p) / 255.0
            val b = Color.blue(p) / 255.0
            val rr = (toSrgb(toLinear(r)) * 255).roundToInt().coerceIn(0, 255)
            val gg = (toSrgb(toLinear(g)) * 255).roundToInt().coerceIn(0, 255)
            val bb = (toSrgb(toLinear(b)) * 255).roundToInt().coerceIn(0, 255)
            val dr = kotlin.math.abs(rr - Color.red(p))
            val dg = kotlin.math.abs(gg - Color.green(p))
            val db = kotlin.math.abs(bb - Color.blue(p))
            maxDelta = max(maxDelta, maxOf(dr, dg, db))
            deltaSum += dr + dg + db
            deltaCount += 3
            outputRow[x] = Color.argb(Color.alpha(p), rr, gg, bb)
        }
        output.setPixels(outputRow, 0, source.width, 0, y, source.width, 1)
    }
    return ResultData(
        output, source.colorSpace?.name ?: "Unknown",
        stats(source), stats(output), maxDelta,
        if (deltaCount == 0L) 0.0 else deltaSum.toDouble() / deltaCount
    )
}

private fun f(v: Double) = String.format("%.4f", v)
private fun percent(v: Double) = String.format("%.2f%%", v)

@Composable
private fun PreprocessLab(decode: suspend (Uri) -> Bitmap?) {
    var original by remember { mutableStateOf<Bitmap?>(null) }
    var result by remember { mutableStateOf<ResultData?>(null) }
    var filename by remember { mutableStateOf("No image selected") }
    var status by remember { mutableStateOf("Choose an image to run the preprocessing experiment.") }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            status = "Decoding image…"
            try {
                val image = decode(uri)
                if (image == null) status = "Android could not decode this image."
                else {
                    original = image
                    result = null
                    filename = uri.lastPathSegment ?: "Selected image"
                    status = "Running linear-light round-trip…"
                    result = withContext(Dispatchers.Default) { preprocess(image) }
                    status = "Complete. The source image remains unchanged."
                }
            } catch (e: Exception) {
                status = "Failed: ${e.message ?: "unknown error"}"
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("REAL IMAGE / EXPERIMENT", color = MaterialTheme.colorScheme.primary)
                Text("Preprocess Lab", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text("A real pixel-processing test: move image values into linear-light RGB, then encode them back to sRGB without applying a photographic look.")
                Button(onClick = { picker.launch(arrayOf("image/jpeg", "image/png", "image/webp")) },
                    modifier = Modifier.fillMaxWidth()) { Text("Choose original image") }
                Text(filename, style = MaterialTheme.typography.labelMedium)
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)

                original?.let {
                    Text("ORIGINAL", fontWeight = FontWeight.SemiBold)
                    Image(it.asImageBitmap(), "Original image", Modifier.fillMaxWidth().height(220.dp))
                    Text("${it.width} × ${it.height} px • ${it.config} • ${it.colorSpace?.name ?: "Unknown colour space"}")
                }
                result?.let { data ->
                    Text("PREPROCESSED", fontWeight = FontWeight.SemiBold)
                    Image(data.output.asImageBitmap(), "Preprocessed image", Modifier.fillMaxWidth().height(220.dp))
                    Text("${data.output.width} × ${data.output.height} px • ARGB_8888")
                    Card {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text("Pipeline applied", fontWeight = FontWeight.SemiBold)
                            Text("1. Read decoded sRGB pixel values.")
                            Text("2. Convert each channel from sRGB encoding to linear-light RGB.")
                            Text("3. Re-encode linear values as sRGB and write a separate bitmap.")
                            Text("No white balance, exposure, contrast, saturation, sharpening or denoising.")
                            Text("Source colour-space metadata: ${data.sourceSpace}")
                        }
                    }
                    Card {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text("Before / after measurements", fontWeight = FontWeight.SemiBold)
                            Text("Mean encoded RGB (0–1)")
                            Text("Before  R ${f(data.statsIn.r)}  G ${f(data.statsIn.g)}  B ${f(data.statsIn.b)}")
                            Text("After   R ${f(data.statsOut.r)}  G ${f(data.statsOut.g)}  B ${f(data.statsOut.b)}")
                            Text("Near-clipped sampled pixels: ${percent(data.statsIn.clipped / 100)} → ${percent(data.statsOut.clipped / 100)}")
                            Text("Maximum channel difference: ${data.maxDelta}/255")
                            Text("Mean absolute channel difference: ${f(data.meanDelta)} levels")
                            Text("Samples measured: ${data.statsIn.samples}")
                        }
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("What this test can tell us", fontWeight = FontWeight.SemiBold)
                            Text("For an sRGB JPEG, the output should be virtually identical. This checks that a linear-light working-space round-trip preserves the image rather than silently changing its appearance.")
                            Text("It does not prove real-world colour accuracy or recover lost data. The next meaningful step is a RAW/DNG path with black-level handling, demosaicing and camera/illuminant characterisation, validated against known references.")
                        }
                    }
                }
                OutlinedButton(onClick = {
                    original = null; result = null; filename = "No image selected"
                    status = "Choose an image to run the preprocessing experiment."
                }, modifier = Modifier.fillMaxWidth()) { Text("Clear experiment") }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}
