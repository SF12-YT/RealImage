package com.sf12.realimage.superresolution

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { LabScreen() } }
    }

    private fun loadBitmap(uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > 1100) sample *= 2
        val decoded = contentResolver.openInputStream(uri)!!.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("Could not decode image")
        val orientation = contentResolver.openInputStream(uri)!!.use {
            ExifInterface(it!!).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        return if (degrees == 0f) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, Matrix().apply { postRotate(degrees) }, true)
    }

    @Composable
    private fun LabScreen() {
        val scope = rememberCoroutineScope()
        var frames by remember { mutableStateOf<List<Bitmap>>(emptyList()) }
        var output by remember { mutableStateOf<Bitmap?>(null) }
        var status by remember { mutableStateOf("Choose 2–8 photographs of the same static scene.") }
        var busy by remember { mutableStateOf(false) }
        var shifts by remember { mutableStateOf<List<Pair<Float, Float>>>(emptyList()) }
        var factor by remember { mutableIntStateOf(2) }

        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) scope.launch {
                busy = true
                output = null
                status = "Loading selected frames…"
                try {
                    val loaded = withContext(Dispatchers.IO) { uris.take(8).map { loadBitmap(it) } }
                    if (loaded.size < 2) error("Select at least two images.")
                    if (loaded.any { it.width != loaded[0].width || it.height != loaded[0].height }) error("Images must have matching dimensions and orientation.")
                    frames = loaded
                    status = loaded.size.toString() + " frames ready · " + loaded[0].width + " × " + loaded[0].height
                } catch (e: Exception) {
                    frames = emptyList()
                    status = "Import failed: " + (e.message ?: "unknown error")
                } finally { busy = false }
            }
        }
        val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
            val bitmap = output
            if (uri != null && bitmap != null) scope.launch {
                status = "Saving JPEG…"
                withContext(Dispatchers.IO) { contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it) } }
                status = "Saved reconstructed image."
            }
        }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("SUPER RESOLUTION LAB", style = MaterialTheme.typography.titleLarge)
            Text("Multi-frame reconstruction · experimental", style = MaterialTheme.typography.bodyMedium)
            Text("Import a short burst of the same scene. Tiny camera shifts can provide different sub-pixel samples. Moving objects and large viewpoint changes reduce quality.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { picker.launch(arrayOf("image/jpeg", "image/png", "image/webp")) }, enabled = !busy) { Text("Import frames") }
                OutlinedButton(onClick = { frames = emptyList(); output = null; shifts = emptyList(); status = "Choose 2–8 photographs of the same static scene." }, enabled = !busy) { Text("Clear") }
            }
            if (frames.isNotEmpty()) {
                Text(frames.size.toString() + " imported frames", style = MaterialTheme.typography.titleMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(frames) { index, bitmap ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Image(bitmap.asImageBitmap(), null, Modifier.size(104.dp, 78.dp), contentScale = ContentScale.Crop)
                            Text("Frame " + (index + 1), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Text("Output scale", style = MaterialTheme.typography.titleSmall)
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(selected = factor == 2, onClick = { factor = 2 }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("2×") }
                    SegmentedButton(selected = factor == 3, onClick = { factor = 3 }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("3×") }
                }
                Button(onClick = {
                    scope.launch {
                        busy = true
                        output = null
                        status = "Estimating sub-pixel shifts and fusing frames…"
                        try {
                            val start = System.nanoTime()
                            val result = withContext(Dispatchers.Default) { MultiFrameSr.run(frames, factor) }
                            shifts = result.second
                            output = result.first
                            status = "Complete · " + result.first.width + " × " + result.first.height + " · " + ((System.nanoTime() - start) / 1_000_000) + " ms"
                        } catch (e: Exception) {
                            status = "Processing failed: " + (e.message ?: "unknown error")
                        } finally { busy = false }
                    }
                }, enabled = !busy && frames.size >= 2, modifier = Modifier.fillMaxWidth()) {
                    Text(if (busy) "Processing…" else "Run multi-frame super-resolution")
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(status, style = MaterialTheme.typography.bodySmall)
            output?.let { bitmap ->
                Text("Reconstructed output", style = MaterialTheme.typography.titleMedium)
                Image(bitmap.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 420.dp), contentScale = ContentScale.Fit)
                Text("Input: " + frames[0].width + " × " + frames[0].height + " · Output: " + bitmap.width + " × " + bitmap.height, style = MaterialTheme.typography.bodySmall)
                Text("Estimated frame translations", style = MaterialTheme.typography.titleSmall)
                shifts.forEachIndexed { i, p -> Text("Frame " + (i + 1) + ": x " + "%.2f".format(p.first) + " px, y " + "%.2f".format(p.second) + " px", style = MaterialTheme.typography.bodySmall) }
                Button(onClick = { saver.launch("super-resolution-" + System.currentTimeMillis() + ".jpg") }, modifier = Modifier.fillMaxWidth()) { Text("Export JPEG") }
            }
            Text("Prototype limits: translation-only alignment, no rotation or deformation correction, and simple fusion. Best with a static scene and small handheld movement. Upscaling alone does not guarantee extra real detail.", style = MaterialTheme.typography.labelSmall)
        }
    }
}

private object MultiFrameSr {
    fun run(frames: List<Bitmap>, scale: Int): Pair<Bitmap, List<Pair<Float, Float>>> {
        require(frames.size in 2..8)
        val w = frames[0].width; val h = frames[0].height
        require(w * scale.toLong() * h * scale <= 6_000_000L) { "Output exceeds the safe memory limit. Use 2× or smaller input images." }
        val gray = frames.map { bitmap ->
            val p = IntArray(w * h); bitmap.getPixels(p, 0, w, 0, 0, w, h)
            FloatArray(p.size) { i -> (((p[i] shr 16) and 255) * .299f + ((p[i] shr 8) and 255) * .587f + (p[i] and 255) * .114f) }
        }
        val shifts = mutableListOf(0f to 0f)
        for (i in 1 until frames.size) {
            val coarse = align(gray[0], gray[i], w, h, 4, 8)
            shifts += align(gray[0], gray[i], w, h, 1, 3, coarse.first * 4f, coarse.second * 4f)
        }
        val ow = w * scale; val oh = h * scale; val size = ow * oh
        val sums = Array(3) { FloatArray(size) }; val weights = FloatArray(size)
        frames.forEachIndexed { fi, bitmap ->
            val src = IntArray(w * h); bitmap.getPixels(src, 0, w, 0, 0, w, h)
            val (dx, dy) = shifts[fi]
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val px = (x - dx) * scale; val py = (y - dy) * scale
                val ix = floor(px).toInt(); val iy = floor(py).toInt()
                val fx = px - ix; val fy = py - iy
                val c = src[y * w + x]
                val channels = intArrayOf((c shr 16) and 255, (c shr 8) and 255, c and 255)
                for (yy in 0..1) for (xx in 0..1) {
                    val tx = ix + xx; val ty = iy + yy
                    if (tx !in 0 until ow || ty !in 0 until oh) continue
                    val weight = (if (xx == 0) 1f - fx else fx) * (if (yy == 0) 1f - fy else fy)
                    val index = ty * ow + tx
                    for (ch in 0..2) sums[ch][index] += channels[ch] * weight
                    weights[index] += weight
                }
            }
        }
        val base = IntArray(w * h); frames[0].getPixels(base, 0, w, 0, 0, w, h)
        val pixels = IntArray(size)
        for (i in 0 until size) {
            val n = weights[i]
            val c = if (n > .0001f) {
                val r = (sums[0][i] / n).roundToInt().coerceIn(0,255)
                val g = (sums[1][i] / n).roundToInt().coerceIn(0,255)
                val b = (sums[2][i] / n).roundToInt().coerceIn(0,255)
                (0xff shl 24) or (r shl 16) or (g shl 8) or b
            } else base[((i / ow) / scale).coerceIn(0,h-1) * w + ((i % ow) / scale).coerceIn(0,w-1)]
            pixels[i] = c
        }
        return Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888).also { it.setPixels(pixels,0,ow,0,0,ow,oh) } to shifts
    }

    private fun align(a: FloatArray, b: FloatArray, w: Int, h: Int, step: Int, radius: Int, startX: Float = 0f, startY: Float = 0f): Pair<Float,Float> {
        val cx = startX.roundToInt(); val cy = startY.roundToInt()
        fun score(dx: Int, dy: Int): Double {
            var sa=0.0; var sb=0.0; var saa=0.0; var sbb=0.0; var sab=0.0; var n=0
            val margin = max(abs(dx),abs(dy)) + 8
            for (y in margin until h-margin step step) for (x in margin until w-margin step step) {
                val av=a[y*w+x].toDouble(); val bv=b[(y+dy)*w+x+dx].toDouble()
                sa+=av; sb+=bv; saa+=av*av; sbb+=bv*bv; sab+=av*bv; n++
            }
            if(n<30) return -1e20
            val cov=sab-sa*sb/n; val va=saa-sa*sa/n; val vb=sbb-sb*sb/n
            return cov/sqrt(max(1e-9,va*vb))
        }
        var bx=cx; var by=cy; var best=-1e20
        for(dy in cy-radius..cy+radius) for(dx in cx-radius..cx+radius) {
            val s=score(dx,dy); if(s>best){best=s;bx=dx;by=dy}
        }
        fun sub(l:Double,c:Double,r:Double):Float { val d=l-2*c+r; return if(abs(d)<1e-9) 0f else (.5*(l-r)/d).toFloat().coerceIn(-.5f,.5f) }
        return (bx+sub(score(bx-1,by),best,score(bx+1,by))) to (by+sub(score(bx,by-1),best,score(bx,by+1)))
    }
}
