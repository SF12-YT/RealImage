package com.sf12.realimage.preprocess

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PreprocessLab(contentResolver) }
    }
}

private data class LabResult(
    val preview: Bitmap,
    val luminance: Bitmap,
    val chromaticity: Bitmap,
    val illumination: Bitmap,
    val detail: Bitmap,
    val histogram: Bitmap,
    val width: Int,
    val height: Int,
    val channels: Int,
    val featureTensor: FloatArray,
    val minY: Float,
    val maxY: Float,
    val meanY: Float,
    val p01Y: Float,
    val p50Y: Float,
    val p99Y: Float,
    val meanDetailEv: Float,
    val clippedChannelPercent: Float,
    val transparentPixelPercent: Float,
    val radius: Int
)

private fun linear(v: Float): Float =
    if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

private fun encoded(v: Float): Float {
    val c = v.coerceIn(0f, 1f)
    return if (c <= 0.0031308f) 12.92f * c else 1.055f * c.pow(1f / 2.4f) - 0.055f
}

private fun gray(v: Float) = (encoded(v).coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)

private fun decodeManaged(resolver: ContentResolver, uri: Uri): Bitmap {
    val exif = resolver.openInputStream(uri)?.use { ExifInterface(it) }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Unsupported or unreadable image." }

    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > 2560) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        inScaled = false
        inMutable = false
    }
    var bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: error("Could not decode image.")

    val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        ?: ExifInterface.ORIENTATION_NORMAL
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(270f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
    }
    if (!matrix.isIdentity) {
        val oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (oriented !== bitmap) bitmap.recycle()
        bitmap = oriented
    }
    return bitmap
}

/* Bilinear downsampling in linear light with premultiplied-alpha interpolation.
   This avoids averaging gamma-encoded values and avoids coloured fringes around transparency. */
private fun resizeLinear(source: Bitmap, targetW: Int, targetH: Int): Bitmap {
    if (source.width == targetW && source.height == targetH) return source
    val sw = source.width
    val sh = source.height
    val src = IntArray(sw * sh)
    source.getPixels(src, 0, sw, 0, 0, sw, sh)
    val out = IntArray(targetW * targetH)
    for (y in 0 until targetH) {
        val sy = ((y + 0.5f) * sh / targetH - 0.5f).coerceIn(0f, (sh - 1).toFloat())
        val y0 = floor(sy).toInt()
        val y1 = min(sh - 1, y0 + 1)
        val fy = sy - y0
        for (x in 0 until targetW) {
            val sx = ((x + 0.5f) * sw / targetW - 0.5f).coerceIn(0f, (sw - 1).toFloat())
            val x0 = floor(sx).toInt()
            val x1 = min(sw - 1, x0 + 1)
            val fx = sx - x0
            val weights = floatArrayOf((1f-fx)*(1f-fy), fx*(1f-fy), (1f-fx)*fy, fx*fy)
            val samples = intArrayOf(src[y0*sw+x0], src[y0*sw+x1], src[y1*sw+x0], src[y1*sw+x1])
            var a = 0f; var r = 0f; var g = 0f; var b = 0f
            for (k in 0..3) {
                val p = samples[k]
                val alpha = Color.alpha(p) / 255f
                val weight = weights[k]
                a += alpha * weight
                r += linear(Color.red(p) / 255f) * alpha * weight
                g += linear(Color.green(p) / 255f) * alpha * weight
                b += linear(Color.blue(p) / 255f) * alpha * weight
            }
            if (a > 1e-8f) { r /= a; g /= a; b /= a } else { r = 0f; g = 0f; b = 0f }
            out[y*targetW+x] = Color.argb(
                (a*255f).roundToInt().coerceIn(0,255),
                (encoded(r)*255f).roundToInt().coerceIn(0,255),
                (encoded(g)*255f).roundToInt().coerceIn(0,255),
                (encoded(b)*255f).roundToInt().coerceIn(0,255)
            )
        }
    }
    return Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).apply {
        setPixels(out, 0, targetW, 0, 0, targetW, targetH)
    }
}

private fun boxBlur(input: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
    val horizontal = FloatArray(input.size)
    val output = FloatArray(input.size)
    for (y in 0 until h) {
        var sum = 0f
        for (k in -radius..radius) sum += input[y * w + k.coerceIn(0, w - 1)]
        for (x in 0 until w) {
            horizontal[y * w + x] = sum / (radius * 2 + 1)
            sum += input[y*w+(x+radius+1).coerceIn(0,w-1)] - input[y*w+(x-radius).coerceIn(0,w-1)]
        }
    }
    for (x in 0 until w) {
        var sum = 0f
        for (k in -radius..radius) sum += horizontal[k.coerceIn(0,h-1)*w+x]
        for (y in 0 until h) {
            output[y*w+x] = sum / (radius * 2 + 1)
            sum += horizontal[(y+radius+1).coerceIn(0,h-1)*w+x] - horizontal[(y-radius).coerceIn(0,h-1)*w+x]
        }
    }
    return output
}

private fun percentile(hist: IntArray, total: Int, fraction: Float): Float {
    if (total == 0) return 0f
    val target = (total * fraction).roundToInt().coerceAtLeast(1)
    var cumulative = 0
    for (i in hist.indices) {
        cumulative += hist[i]
        if (cumulative >= target) return i / (hist.size - 1f)
    }
    return 1f
}

private fun makeHistogram(hist: IntArray): Bitmap {
    val w = 512; val h = 170
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(24, 28, 35))
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(110, 190, 235); strokeWidth = 2f }
    val maxValue = max(1, hist.maxOrNull() ?: 1).toFloat()
    for (i in hist.indices) {
        val x = i * (w - 1f) / (hist.size - 1)
        val y = h - 8f - (hist[i] / maxValue) * (h - 20f)
        canvas.drawLine(x, h - 8f, x, y, paint)
    }
    return bitmap
}

private fun preprocess(source: Bitmap): LabResult {
    val maxSide = 1280
    val scale = min(1f, maxSide.toFloat() / max(source.width, source.height))
    val work = resizeLinear(source, max(1,(source.width*scale).roundToInt()), max(1,(source.height*scale).roundToInt()))
    val w = work.width; val h = work.height; val count = w*h
    val pixels = IntArray(count)
    work.getPixels(pixels,0,w,0,0,w,h)
    val red = FloatArray(count); val green = FloatArray(count); val blue = FloatArray(count)
    val alpha = FloatArray(count); val yPlane = FloatArray(count)
    val hist = IntArray(4096)
    var minY = 1f; var maxY = 0f; var sumY = 0.0
    var visibleCount = 0; var clippedChannels = 0L; var transparentCount = 0
    for (i in 0 until count) {
        val p = pixels[i]
        val a = Color.alpha(p)/255f
        val r = linear(Color.red(p)/255f); val g = linear(Color.green(p)/255f); val b = linear(Color.blue(p)/255f)
        red[i]=r; green[i]=g; blue[i]=b; alpha[i]=a
        val y = 0.2126f*r + 0.7152f*g + 0.0722f*b
        yPlane[i]=y
        if (a < 0.01f) transparentCount++
        if (a >= 0.5f) {
            visibleCount++
            minY=min(minY,y); maxY=max(maxY,y); sumY+=y
            hist[(y.coerceIn(0f,1f)*4095).roundToInt()]++
            if (Color.red(p) <= 1 || Color.red(p) >= 254) clippedChannels++
            if (Color.green(p) <= 1 || Color.green(p) >= 254) clippedChannels++
            if (Color.blue(p) <= 1 || Color.blue(p) >= 254) clippedChannels++
        }
    }
    val radius = max(2,min(w,h)/45)
    val illumination = boxBlur(yPlane,w,h,radius)
    val previewPixels=IntArray(count); val lumPixels=IntArray(count); val chromaPixels=IntArray(count)
    val illumPixels=IntArray(count); val detailPixels=IntArray(count)
    val tensor=FloatArray(count*10)
    var detailSum=0.0
    for (i in 0 until count) {
        val r=red[i]; val g=green[i]; val b=blue[i]; val a=alpha[i]
        val total=max(1e-6f,r+g+b)
        val cr=r/total; val cg=g/total; val cb=b/total
        val ev=(ln((yPlane[i]+1e-5f)/(illumination[i]+1e-5f))/ln(2f)).coerceIn(-2f,2f)
        if (a>=0.5f) detailSum+=ev
        val base=i*10
        tensor[base]=r; tensor[base+1]=g; tensor[base+2]=b; tensor[base+3]=yPlane[i]
        tensor[base+4]=cr; tensor[base+5]=cg; tensor[base+6]=cb; tensor[base+7]=a
        tensor[base+8]=illumination[i]; tensor[base+9]=ev
        previewPixels[i]=Color.argb((a*255).roundToInt(),(encoded(r)*255).roundToInt().coerceIn(0,255),(encoded(g)*255).roundToInt().coerceIn(0,255),(encoded(b)*255).roundToInt().coerceIn(0,255))
        val ly=gray(yPlane[i]); lumPixels[i]=Color.rgb(ly,ly,ly)
        chromaPixels[i]=Color.rgb((cr*255).roundToInt().coerceIn(0,255),(cg*255).roundToInt().coerceIn(0,255),(cb*255).roundToInt().coerceIn(0,255))
        val il=gray(illumination[i]); illumPixels[i]=Color.rgb(il,il,il)
        val dv=(((ev+2f)/4f)*255f).roundToInt().coerceIn(0,255); detailPixels[i]=Color.rgb(dv,dv,dv)
    }
    fun bitmap(data:IntArray)=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply{setPixels(data,0,w,0,0,w,h)}
    val channelPercent=if(visibleCount==0) 0f else clippedChannels.toFloat()/(visibleCount*3)*100f
    return LabResult(bitmap(previewPixels),bitmap(lumPixels),bitmap(chromaPixels),bitmap(illumPixels),bitmap(detailPixels),
        makeHistogram(hist),w,h,10,tensor,minY,maxY,if(visibleCount==0)0f else(sumY/visibleCount).toFloat(),
        percentile(hist,visibleCount,0.01f),percentile(hist,visibleCount,0.50f),percentile(hist,visibleCount,0.99f),
        if(visibleCount==0)0f else(detailSum/visibleCount).toFloat(),channelPercent,
        transparentCount.toFloat()/count*100f,radius)
}

private fun exportZip(resolver: ContentResolver, uri: Uri, data: LabResult) {
    resolver.openOutputStream(uri)?.use { raw ->
        ZipOutputStream(BufferedOutputStream(raw)).use { zip ->
            fun addBitmap(name:String, bitmap:Bitmap) {
                zip.putNextEntry(ZipEntry("$name.png"))
                bitmap.compress(Bitmap.CompressFormat.PNG,100,zip)
                zip.closeEntry()
            }
            addBitmap("rgb_preview",data.preview); addBitmap("luminance",data.luminance)
            addBitmap("chromaticity",data.chromaticity); addBitmap("illumination_estimate",data.illumination)
            addBitmap("local_detail_ev",data.detail); addBitmap("luminance_histogram",data.histogram)
            zip.putNextEntry(ZipEntry("features_f32le.bin"))
            val buffer=ByteBuffer.allocate(64*1024).order(ByteOrder.LITTLE_ENDIAN)
            for (v in data.featureTensor) {
                if (buffer.remaining()<4) { zip.write(buffer.array(),0,buffer.position()); buffer.clear() }
                buffer.putFloat(v)
            }
            if (buffer.position()>0) zip.write(buffer.array(),0,buffer.position())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("README.txt"))
            val report="""Real Image Preprocess Lab export
Tensor: height x width x 10, interleaved Float32 little-endian
Channel order: linear_sRGB_R, linear_sRGB_G, linear_sRGB_B, Rec709_Y, chromaticity_R, chromaticity_G, chromaticity_B, alpha, broad_illumination_Y, local_detail_EV
Dimensions: ${data.width} x ${data.height}
Luminance min/mean/max: ${data.minY}, ${data.meanY}, ${data.maxY}
Luminance p01/p50/p99: ${data.p01Y}, ${data.p50Y}, ${data.p99Y}
Near-clipped channel percentage: ${data.clippedChannelPercent}
Transparent pixel percentage: ${data.transparentPixelPercent}
Mean local detail EV: ${data.meanDetailEv}
Blur radius: ${data.radius}
Input decoding targets sRGB. This is a rendered-image analysis pipeline, not RAW sensor calibration.
"""
            zip.write(report.toByteArray(Charsets.UTF_8)); zip.closeEntry()
        }
    } ?: error("Could not create export file.")
}

private fun number(v:Float)=String.format("%.4f",v)

@Composable
private fun PreprocessLab(resolver:ContentResolver) {
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var result by remember { mutableStateOf<LabResult?>(null) }
    var filename by remember { mutableStateOf("No image selected") }
    var status by remember { mutableStateOf("Choose a JPEG, PNG or WebP image.") }
    val context=LocalContext.current
    val scope= rememberCoroutineScope()
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ uri ->
        if(uri!=null) scope.launch {
            status="Reading metadata and decoding into sRGB…"; result=null
            try {
                val decoded=withContext(Dispatchers.IO){decodeManaged(resolver,uri)}
                source=decoded; filename=uri.lastPathSegment ?: "Selected image"
                status="Resampling in linear light and building analysis channels…"
                result=withContext(Dispatchers.Default){preprocess(decoded)}
                status="Preprocessing complete."
            } catch(e:Exception){status="Failed: ${e.message ?: "unknown error"}"}
        }
    }
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){ uri ->
        val data=result
        if(uri!=null && data!=null) scope.launch {
            status="Exporting feature tensor and diagnostic maps…"
            try { withContext(Dispatchers.IO){exportZip(resolver,uri,data)}; status="Export complete." }
            catch(e:Exception){status="Export failed: ${e.message ?: "unknown error"}"}
        }
    }

    MaterialTheme(colorScheme=darkColorScheme()) {
        Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("REAL IMAGE / EXPERIMENT",color=MaterialTheme.colorScheme.primary)
                Text("Preprocess Lab",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                Text("Colour-managed rendered-image analysis with linear-light resampling, EXIF orientation, alpha preservation and exportable features.")
                Button(onClick={picker.launch(arrayOf("image/jpeg","image/png","image/webp"))},modifier=Modifier.fillMaxWidth()){Text("Choose image")}
                Text(filename,style=MaterialTheme.typography.labelMedium)
                Text(status,color=MaterialTheme.colorScheme.secondary,style=MaterialTheme.typography.bodySmall)
                source?.let { image ->
                    Text("ORIENTED SOURCE",fontWeight=FontWeight.SemiBold)
                    Image(image.asImageBitmap(),"Source image",Modifier.fillMaxWidth().height(220.dp))
                    Text("${image.width} × ${image.height} px • ${image.config} • decoded to sRGB • alpha ${if(image.hasAlpha()) "preserved" else "opaque"}")
                }
                result?.let { d ->
                    Divider()
                    Text("ANALYSIS OUTPUTS",fontWeight=FontWeight.Bold)
                    MapPreview("Linear RGB reconstruction",d.preview,"Appearance-preserving sRGB preview reconstructed from linear-light channels; alpha retained.")
                    MapPreview("Linear luminance (Y)",d.luminance,"Rec.709 luminance calculated from linear sRGB.")
                    MapPreview("Chromaticity",d.chromaticity,"RGB proportions separated from intensity; diagnostic only, not calibrated colour.")
                    MapPreview("Broad illumination estimate",d.illumination,"Spatial box-filtered luminance context; not ground truth illumination.")
                    MapPreview("Local detail / residual",d.detail,"Log2 pixel-to-local-illumination ratio, displayed over −2 to +2 EV.")
                    MapPreview("Linear luminance histogram",d.histogram,"Histogram of visible pixels. X-axis spans linear luminance 0–1; vertical axis is pixel count.")
                    Card { Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Text("Feature tensor",fontWeight=FontWeight.SemiBold)
                        Text("Shape: ${d.height} × ${d.width} × ${d.channels}")
                        Text("Channels: linear R/G/B, luminance, chromaticity R/G/B, alpha, illumination, local detail EV.")
                        Text("Float32 size: ${"%.2f".format(d.featureTensor.size*4/1048576.0)} MiB • interleaved • little-endian on export")
                        Text("Analysis resolution: ${d.width} × ${d.height}; longest side capped at 1280 px.")
                        Text("Illumination blur radius: ${d.radius} px")
                    }}
                    Card { Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Text("Image diagnostics",fontWeight=FontWeight.SemiBold)
                        Text("Linear luminance min / mean / max: ${number(d.minY)} / ${number(d.meanY)} / ${number(d.maxY)}")
                        Text("Luminance percentiles p01 / p50 / p99: ${number(d.p01Y)} / ${number(d.p50Y)} / ${number(d.p99Y)}")
                        Text("Near-clipped RGB channels: ${number(d.clippedChannelPercent)}%")
                        Text("Transparent pixels: ${number(d.transparentPixelPercent)}%")
                        Text("Mean local detail residual: ${number(d.meanDetailEv)} EV")
                    }}
                    Button(onClick={ { exporter.launch("real-image-preprocess-export.zip") } },modifier=Modifier.fillMaxWidth()){Text("Export maps + Float32 feature tensor")}
                    Card(colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceVariant)){
                        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                            Text("Accuracy boundaries",fontWeight=FontWeight.SemiBold)
                            Text("The decoder requests sRGB output, so embedded source profiles are converted into a common working space where supported by Android's decoder. EXIF orientation is applied before analysis. Downsampling is performed in linear light with premultiplied alpha.")
                            Text("This still starts from rendered JPEG/PNG/WebP data. It cannot undo the camera's demosaicing, tone mapping, sharpening, noise reduction or compression. It does not perform RAW black-level correction, sensor-level demosaicing, lens-shading correction, camera profiling or illuminant calibration.")
                            Text("The broad illumination and detail channels are estimates. They must not be treated as corrected colour or physical scene measurements. The RGB channels remain available unchanged apart from colour-managed decoding and linear-light resampling.")
                        }
                    }
                }
                OutlinedButton(onClick={source=null;result=null;filename="No image selected";status="Choose a JPEG, PNG or WebP image."},modifier=Modifier.fillMaxWidth()){Text("Clear experiment")}
            }
        }
    }
}

@Composable
private fun MapPreview(title:String,bitmap:Bitmap,explanation:String){
    Card { Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text(title,fontWeight=FontWeight.SemiBold)
        Image(bitmap.asImageBitmap(),title,Modifier.fillMaxWidth().height(190.dp))
        Text(explanation,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }}
}
