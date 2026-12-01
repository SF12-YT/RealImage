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
import kotlin.math.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PreprocessLab { uri ->
                withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                }
            }
        }
    }
}

private data class LabResult(
    val preview: Bitmap,
    val luminance: Bitmap,
    val chromaticity: Bitmap,
    val illumination: Bitmap,
    val detail: Bitmap,
    val width: Int,
    val height: Int,
    val channels: Int,
    val featureTensor: FloatArray,
    val minY: Float,
    val maxY: Float,
    val meanY: Float,
    val meanDetailEv: Float,
    val radius: Int
)

private fun linear(v: Float): Float =
    if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

private fun encoded(v: Float): Float {
    val c = v.coerceIn(0f, 1f)
    return if (c <= 0.0031308f) 12.92f * c else 1.055f * c.pow(1f / 2.4f) - 0.055f
}

private fun gray(v: Float) = (encoded(v).coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)

private fun boxBlur(input: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
    if (radius <= 0) return input.copyOf()
    val horizontal = FloatArray(input.size)
    val output = FloatArray(input.size)
    for (y in 0 until h) {
        var sum = 0f
        for (k in -radius..radius) sum += input[y * w + k.coerceIn(0, w - 1)]
        for (x in 0 until w) {
            horizontal[y * w + x] = sum / (radius * 2 + 1)
            val removeX = (x - radius).coerceIn(0, w - 1)
            val addX = (x + radius + 1).coerceIn(0, w - 1)
            sum += input[y * w + addX] - input[y * w + removeX]
        }
    }
    for (x in 0 until w) {
        var sum = 0f
        for (k in -radius..radius) sum += horizontal[k.coerceIn(0, h - 1) * w + x]
        for (y in 0 until h) {
            output[y * w + x] = sum / (radius * 2 + 1)
            val removeY = (y - radius).coerceIn(0, h - 1)
            val addY = (y + radius + 1).coerceIn(0, h - 1)
            sum += horizontal[addY * w + x] - horizontal[removeY * w + x]
        }
    }
    return output
}

/*
 * Analysis preprocessing, not a photographic filter:
 * - decode to a manageable working resolution
 * - convert sRGB-encoded RGB into linear-light RGB
 * - derive linear luminance and normalized chromaticity
 * - estimate broad illumination with a box-filtered luminance field
 * - derive local detail as a log2 luminance ratio (EV)
 * The original RGB values are retained in the feature tensor; diagnostic maps
 * expose the derived channels. No white balance, tone curve, saturation boost,
 * sharpening, denoising or per-image colour normalization is applied.
 */
private fun preprocess(source: Bitmap): LabResult {
    val maxSide = 1280
    val scale = min(1f, maxSide.toFloat() / max(source.width, source.height))
    val work = if (scale < 1f) Bitmap.createScaledBitmap(
        source,
        max(1, (source.width * scale).roundToInt()),
        max(1, (source.height * scale).roundToInt()),
        true
    ) else source
    val w = work.width
    val h = work.height
    val count = w * h
    val pixels = IntArray(count)
    work.getPixels(pixels, 0, w, 0, 0, w, h)

    val red = FloatArray(count)
    val green = FloatArray(count)
    val blue = FloatArray(count)
    val yPlane = FloatArray(count)
    var minY = 1f
    var maxY = 0f
    var sumY = 0.0

    for (i in 0 until count) {
        val p = pixels[i]
        val r = linear(Color.red(p) / 255f)
        val g = linear(Color.green(p) / 255f)
        val b = linear(Color.blue(p) / 255f)
        red[i] = r
        green[i] = g
        blue[i] = b
        val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
        yPlane[i] = y
        minY = min(minY, y)
        maxY = max(maxY, y)
        sumY += y
    }

    val radius = max(2, min(w, h) / 45)
    val illumination = boxBlur(yPlane, w, h, radius)
    val previewPixels = IntArray(count)
    val luminancePixels = IntArray(count)
    val chromaPixels = IntArray(count)
    val illuminationPixels = IntArray(count)
    val detailPixels = IntArray(count)
    // Interleaved Float32 tensor: R,G,B,Y,Cr,Cg,Cb,illumination,detailEV.
    val featureTensor = FloatArray(count * 9)
    var detailSum = 0.0

    for (i in 0 until count) {
        val r = red[i]
        val g = green[i]
        val b = blue[i]
        val total = max(1e-6f, r + g + b)
        val cr = r / total
        val cg = g / total
        val cb = b / total
        val ev = (ln((yPlane[i] + 1e-5f) / (illumination[i] + 1e-5f)) / ln(2f)).coerceIn(-2f, 2f)
        detailSum += ev
        val base = i * 9
        featureTensor[base] = r
        featureTensor[base + 1] = g
        featureTensor[base + 2] = b
        featureTensor[base + 3] = yPlane[i]
        featureTensor[base + 4] = cr
        featureTensor[base + 5] = cg
        featureTensor[base + 6] = cb
        featureTensor[base + 7] = illumination[i]
        featureTensor[base + 8] = ev

        previewPixels[i] = Color.rgb(
            (encoded(r) * 255).roundToInt().coerceIn(0, 255),
            (encoded(g) * 255).roundToInt().coerceIn(0, 255),
            (encoded(b) * 255).roundToInt().coerceIn(0, 255)
        )
        val ly = gray(yPlane[i])
        luminancePixels[i] = Color.rgb(ly, ly, ly)
        chromaPixels[i] = Color.rgb(
            (cr * 255).roundToInt().coerceIn(0, 255),
            (cg * 255).roundToInt().coerceIn(0, 255),
            (cb * 255).roundToInt().coerceIn(0, 255)
        )
        val il = gray(illumination[i])
        illuminationPixels[i] = Color.rgb(il, il, il)
        val dv = (((ev + 2f) / 4f) * 255f).roundToInt().coerceIn(0, 255)
        detailPixels[i] = Color.rgb(dv, dv, dv)
    }

    fun bitmap(data: IntArray) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        setPixels(data, 0, w, 0, 0, w, h)
    }

    return LabResult(
        bitmap(previewPixels), bitmap(luminancePixels), bitmap(chromaPixels),
        bitmap(illuminationPixels), bitmap(detailPixels), w, h, 9, featureTensor,
        minY, maxY, (sumY / count).toFloat(), (detailSum / count).toFloat(), radius
    )
}

private fun number(v: Float) = String.format("%.4f", v)

@Composable
private fun PreprocessLab(decode: suspend (Uri) -> Bitmap?) {
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var result by remember { mutableStateOf<LabResult?>(null) }
    var filename by remember { mutableStateOf("No image selected") }
    var status by remember { mutableStateOf("Choose a JPEG, PNG or WebP image.") }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            status = "Decoding image…"
            result = null
            try {
                val decoded = decode(uri)
                if (decoded == null) {
                    status = "Could not decode this image."
                } else {
                    source = decoded
                    filename = uri.lastPathSegment ?: "Selected image"
                    status = "Building linear-light feature maps…"
                    result = withContext(Dispatchers.Default) { preprocess(decoded) }
                    status = "Preprocessing complete."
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
                Text("This version builds actual analysis data from the image. It does not apply a cosmetic filter or pretend to recover information the file does not contain.")
                Button(
                    onClick = { picker.launch(arrayOf("image/jpeg", "image/png", "image/webp")) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Choose image") }
                Text(filename, style = MaterialTheme.typography.labelMedium)
                Text(status, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)

                source?.let { image ->
                    Text("SOURCE", fontWeight = FontWeight.SemiBold)
                    Image(image.asImageBitmap(), "Source image", Modifier.fillMaxWidth().height(220.dp))
                    Text("${image.width} × ${image.height} px • ${image.config} • ${image.colorSpace?.name ?: "Unknown colour space"}")
                }

                result?.let { data ->
                    Divider()
                    Text("PREPROCESSING OUTPUTS", fontWeight = FontWeight.Bold)
                    Text("The RGB preview is deliberately appearance-preserving. The other panels show derived data channels that can be supplied to a learning algorithm.")
                    MapPreview("Linear RGB reconstruction", data.preview, "Decoded sRGB values converted to linear light and re-encoded for display.")
                    MapPreview("Linear luminance (Y)", data.luminance, "Brightness derived from linear RGB using Rec. 709 luminance coefficients.")
                    MapPreview("Chromaticity", data.chromaticity, "RGB proportions after removing overall intensity. This is a diagnostic representation, not calibrated colour.")
                    MapPreview("Broad illumination estimate", data.illumination, "A local box-filtered luminance field; useful as an illumination-context feature, not ground truth.")
                    MapPreview("Local detail / residual", data.detail, "Log2 ratio of pixel luminance to estimated illumination, displayed from −2 EV (black) through 0 EV (middle grey) to +2 EV (white).")

                    Card {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text("Feature tensor", fontWeight = FontWeight.SemiBold)
                            Text("Shape: ${data.height} × ${data.width} × ${data.channels}")
                            Text("Channels: linear R, G, B • luminance Y • chromaticity R, G, B • illumination estimate • local detail EV")
                            Text("Float32 storage estimate: ${"%.2f".format(data.width.toLong() * data.height * data.channels * 4 / 1048576.0)} MiB")
                            Text("Analysis resolution: ${data.width} × ${data.height} (longest side capped at 1280 px)")
                            Text("Illumination blur radius: ${data.radius} px")
                        }
                    }
                    Card {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Measured working data", fontWeight = FontWeight.SemiBold)
                            Text("Linear luminance min / mean / max: ${number(data.minY)} / ${number(data.meanY)} / ${number(data.maxY)}")
                            Text("Mean local detail residual: ${number(data.meanDetailEv)} EV")
                        }
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("What this experiment actually does", fontWeight = FontWeight.SemiBold)
                            Text("It creates a multi-channel analysis representation instead of merely converting RGB to linear and back. It preserves the decoded linear RGB channels and adds luminance, chromaticity, broad illumination and local-detail features.")
                            Text("Important limitations: input is still a rendered JPEG/PNG/WebP, not sensor RAW. Android's decoder handles the source image before this stage. This does not perform RAW black-level correction, demosaicing, lens-shading correction, camera profiling or illuminant calibration. It cannot establish real-world colour accuracy on its own.")
                            Text("No feature is used to modify the RGB preview. The diagnostic maps are separate from the preserved colour data so the model can inspect context without treating those maps as corrected colour.")
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        source = null
                        result = null
                        filename = "No image selected"
                        status = "Choose a JPEG, PNG or WebP image."
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Clear experiment") }
            }
        }
    }
}

@Composable
private fun MapPreview(title: String, bitmap: Bitmap, explanation: String) {
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Image(bitmap.asImageBitmap(), title, Modifier.fillMaxWidth().height(190.dp))
            Text(explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
