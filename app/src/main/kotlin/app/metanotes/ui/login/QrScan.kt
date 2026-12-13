package app.metanotes.ui.login

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.metanotes.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reads QR codes with zxing core (our own glue: camera frames and pictures in, text out). */
object QrDecoder {
    private val formats = listOf(BarcodeFormat.QR_CODE)

    /** A camera frame's brightness plane (YUV's Y). Fast: one try, as frames keep coming. */
    fun fromLuminance(data: ByteArray, rowStride: Int, width: Int, height: Int): String? =
        decode(PlanarYUVLuminanceSource(data, rowStride, height, 0, 0, width, height, false), thorough = false)

    /** A picture's pixels (ARGB). Thorough: also light-on-dark codes, as there is only one try. */
    fun fromPixels(pixels: IntArray, width: Int, height: Int): String? = decode(RGBLuminanceSource(width, height, pixels), thorough = true)

    private fun decode(source: LuminanceSource, thorough: Boolean): String? {
        val hints = buildMap<DecodeHintType, Any> {
            put(DecodeHintType.POSSIBLE_FORMATS, formats)
            if (thorough) {
                put(DecodeHintType.TRY_HARDER, true)
                put(DecodeHintType.ALSO_INVERTED, true)
            }
        }
        val reader = MultiFormatReader().apply { setHints(hints) }
        return try {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
        } catch (e: ReaderException) {
            null
        }
    }

    /** Reads a picture the user picked (a screenshot of the code, say), scaled down to at most 2000 px. */
    fun fromPicture(context: Context, uri: Uri): String? {
        val bitmap = try {
            if (Build.VERSION.SDK_INT >= 28) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > 2000) decoder.setTargetSampleSize((longest + 1999) / 2000)
                }
            } else {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
        } catch (e: Exception) {
            Log.w("metanotes", "Could not open the picture: ${e.javaClass.simpleName}")
            null
        } ?: return null
        val b = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
        val pixels = IntArray(b.width * b.height)
        b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
        return fromPixels(pixels, b.width, b.height)
    }
}

/**
 * "Scan QR code" (mockup): the camera in a framed square, always dark. A code read is handed to [onCode]
 * (the same code only once every 2 s, so a wrong code doesn't flood the page). "Read it from a picture" takes
 * a screenshot of the code instead (Android's photo picker: no permission needed), for when Nextcloud is open on
 * this same phone.
 */
@Composable
fun QrScanPage(cameraAllowed: Boolean, problem: String?, onCode: (String) -> Unit, onNoCodeInPicture: () -> Unit, onTypeIn: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val code by rememberUpdatedState(onCode)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.Default) { QrDecoder.fromPicture(context, uri) }
            if (text != null) onCode(text) else onNoCodeInPicture()
        }
    }
    val dark = Color(0xFF121214)
    val muted = Color(0xFFB8B6C0)
    LightSystemBarIcons()
    Surface(Modifier.fillMaxSize(), color = dark, contentColor = Color.White) {
        Column(Modifier.safeDrawingPadding().padding(start = 12.dp, end = 24.dp, top = 8.dp, bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onTypeIn) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back), tint = Color.White) }
                Text(stringResource(R.string.scan_qr), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.padding(start = 12.dp).weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(260.dp)) {
                        val box = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(Color(0xFF1E1E22))
                        if (cameraAllowed) CameraPreview(box) { code(it) } else Box(box)
                        Corners(Modifier.fillMaxSize())
                    }
                }
                Text(stringResource(R.string.scan_point), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                Text(
                    stringResource(R.string.scan_text),
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    color = muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
                )
                if (problem != null) Text(problem, color = Color(0xFFFB923C), fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 12.dp))
                OutlinedButton(
                    onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF3A3A40)),
                ) { Text(stringResource(R.string.scan_picture), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
                TextButton(onClick = onTypeIn, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text(stringResource(R.string.scan_type_in), color = muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** The page is always dark: light status and navigation bar icons while it shows, as before afterwards. */
@Composable
private fun LightSystemBarIcons() {
    val view = LocalView.current
    DisposableEffect(view) {
        var c = view.context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val window = (c as? android.app.Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        val status = bars?.isAppearanceLightStatusBars
        val nav = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            if (status != null) bars.isAppearanceLightStatusBars = status
            if (nav != null) bars.isAppearanceLightNavigationBars = nav
        }
    }
}

/** The four white corner marks around the camera square (mockup: 44 dp long, 4 dp wide, rounded). */
@Composable
private fun Corners(modifier: Modifier) {
    Canvas(modifier) {
        val w = 4.dp.toPx()
        val len = 44.dp.toPx()
        val r = 14.dp.toPx()
        val o = -2.dp.toPx() + w / 2
        val l = o
        val t = o
        val rt = size.width - o
        val b = size.height - o
        val path = Path().apply {
            moveTo(l, t + len); lineTo(l, t + r); arcTo(Rect(l, t, l + 2 * r, t + 2 * r), 180f, 90f, false); lineTo(l + len, t)
            moveTo(rt - len, t); lineTo(rt - r, t); arcTo(Rect(rt - 2 * r, t, rt, t + 2 * r), 270f, 90f, false); lineTo(rt, t + len)
            moveTo(rt, b - len); lineTo(rt, b - r); arcTo(Rect(rt - 2 * r, b - 2 * r, rt, b), 0f, 90f, false); lineTo(rt - len, b)
            moveTo(l + len, b); lineTo(l + r, b); arcTo(Rect(l, b - 2 * r, l + 2 * r, b), 90f, 90f, false); lineTo(l, b - len)
        }
        drawPath(path, Color.White, style = Stroke(w))
    }
}

/** The camera (CameraX), feeding frames to [QrDecoder]; codes found go to [onCode] on the main thread. */
@Composable
private fun CameraPreview(modifier: Modifier, onCode: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val found by rememberUpdatedState(onCode)
    DisposableEffect(owner) {
        val executor = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        var last: String? = null
        var lastAt = 0L
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(executor) { image ->
                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
                    val text = QrDecoder.fromLuminance(bytes, plane.rowStride, image.width, image.height)
                    val now = System.currentTimeMillis()
                    if (text != null && (text != last || now - lastAt > 2000)) {
                        last = text
                        lastAt = now
                        main.execute { found(text) }
                    }
                } catch (e: Exception) {
                    Log.w("metanotes", "QR frame skipped: ${e.javaClass.simpleName}")
                } finally {
                    image.close()
                }
            }
            val camera = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            try {
                provider.unbindAll()
                provider.bindToLifecycle(owner, camera, preview, analysis)
            } catch (e: Exception) {
                Log.w("metanotes", "Camera not available: ${e.javaClass.simpleName}")
            }
        }, main)
        onDispose {
            if (future.isDone) runCatching { future.get().unbindAll() }
            executor.shutdown()
        }
    }
    AndroidView({ view }, modifier)
}
