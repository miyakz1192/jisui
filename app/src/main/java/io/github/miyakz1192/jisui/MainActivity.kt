package io.github.miyakz1192.jisui

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import android.graphics.Bitmap
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

private const val TAG = "jisui"

class MainActivity : ComponentActivity() {
    /** 音量ボタンが押された回数。画面側はこれが増えたらシャッターを切る */
    private val volumeShutter = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) { CameraScreen(volumeShutter) }
            }
        }
    }

    // 片手(右手)でスマホを横に持ったまま撮れるよう、音量ボタンもシャッターにする
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event?.repeatCount == 0) volumeShutter.intValue += 1
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
fun CameraScreen(volumeShutter: MutableIntState) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }

    if (granted) {
        CameraWithShutter(volumeShutter)
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("カメラの使用を許可してください")
        }
    }
}

@Composable
fun CameraWithShutter(volumeShutter: MutableIntState) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // 撮影用は画質を優先する(文字起こしに渡すため)。使える中で一番高い解像度の 4:3 を選ぶ
    val imageCapture = remember {
        val selector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
            // 既定ではフレームレートを優先して、撮影に時間のかかる最大の解像度を除いてしまう
            .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
            .build()
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(selector)
            .build()
    }
    var shots by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("見開きを画面に収めて、静止させてください") }
    var autoOn by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("") }
    val auto = remember { AutoShutter() }
    var capturing by remember { mutableStateOf(false) }
    val tone = remember { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }
    val vibrator = remember { context.getSystemService(Vibrator::class.java) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    var lastFile by remember { mutableStateOf<File?>(null) }
    var lastThumb by remember { mutableStateOf<Bitmap?>(null) }
    var viewing by remember { mutableStateOf<File?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }

    fun shoot(byAuto: Boolean = false) {
        if (capturing) return
        capturing = true
        if (!byAuto) synchronized(auto) { auto.markShot(null) }  // 手動で撮ったときも、次はめくりを待つ
        val file = newCaptureFile(context.getExternalFilesDir("captures") ?: context.filesDir)
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        imageCapture.takePicture(options, ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    capturing = false
                    shots += 1
                    lastFile = file
                    analysisExecutor.execute {  // 縮小画像は裏で作る
                        val thumb = loadPhoto(file, 320)
                        ContextCompat.getMainExecutor(context).execute { lastThumb = thumb }
                    }
                    message = "撮りました(${if (byAuto) "自動" else "手動"})。ページをめくってください"
                    tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                    vibrator?.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
                    Log.i(TAG, "撮影: ${file.name}(${if (byAuto) "自動" else "手動"})")
                }

                override fun onError(e: ImageCaptureException) {
                    capturing = false
                    Log.e(TAG, "撮影に失敗", e)
                    message = "撮影に失敗しました: ${e.message}"
                }
            })
    }
    LaunchedEffect(volumeShutter.intValue) { if (volumeShutter.intValue > 0) shoot() }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                // 写真と同じ範囲(4:3)をそのまま映す。画面いっぱいに広げると上下が切れ、実際より近く写っているように見える
                val view = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener({
                    val provider = providerFuture.get()
                    val preview = Preview.Builder()
                        .setResolutionSelector(ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
                        .build().also { it.surfaceProvider = view.surfaceProvider }
                    // 自動シャッターの判定用。低解像度の映像を、最新のフレームだけ調べる
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    var lastLog = 0L
                    analysis.setAnalyzer(analysisExecutor) { image ->
                        val plane = image.planes[0]
                        val buf = plane.buffer
                        val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                        val frame = AutoShutter.downsample(bytes, image.width, image.height,
                            plane.rowStride, plane.pixelStride, 64, 48)
                        image.close()
                        val now = System.currentTimeMillis()
                        val d = synchronized(auto) { auto.onFrame(frame, now) }
                        if (now - lastLog > 500 || d.shoot) {  // 数値の合わせ込みのため、記録に残す
                            lastLog = now
                            Log.i(TAG, "判定 %s 動き=%.1f 鮮鋭度=%.0f %s".format(d.state, d.motion, d.sharpness, d.reason))
                        }
                        ContextCompat.getMainExecutor(ctx).execute {
                            status = "動き %.1f / 鮮鋭度 %.0f / %s".format(d.motion, d.sharpness, d.reason)
                            if (d.shoot && autoOn && viewing == null) shoot(byAuto = true)
                        }
                    }
                    provider.unbindAll()
                    camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, analysis)
                    camera?.cameraControl?.enableTorch(torchOn)
                    Log.i(TAG, "撮影の解像度: ${imageCapture.resolutionInfo?.resolution}")
                }, ContextCompat.getMainExecutor(ctx))
                view
            },
        )
        GuideFrame(Modifier.fillMaxSize())
        // 本を左手で押さえ、右手でスマホを持つので、表示は左上、シャッターは右端の中央に置く
        Column(Modifier.align(Alignment.TopStart).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("撮った枚数: $shots", color = MaterialTheme.colorScheme.onPrimary)
            Text(message, color = MaterialTheme.colorScheme.onPrimary)
            if (autoOn) Text(status, color = MaterialTheme.colorScheme.onPrimary)
        }
        Column(
            Modifier.align(Alignment.CenterEnd).padding(end = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Button(onClick = {
                autoOn = !autoOn
                synchronized(auto) { auto.reset() }
            }) { Text(if (autoOn) "自動: 入" else "自動: 切") }
            // 暗いときに、ライトをつけたままにする(撮る瞬間だけ光るフラッシュでは、判定の映像と写真の明るさが変わる)
            if (camera?.cameraInfo?.hasFlashUnit() == true) {
                Button(onClick = {
                    torchOn = !torchOn
                    camera?.cameraControl?.enableTorch(torchOn)
                }) { Text(if (torchOn) "ライト: 入" else "ライト: 切") }
            }
            Button(onClick = { shoot() }, shape = CircleShape, modifier = Modifier.size(96.dp)) { Text("撮る") }
        }
        lastThumb?.let { thumb ->
            Thumbnail(thumb, Modifier.align(Alignment.BottomStart).padding(16.dp).width(160.dp)) { viewing = lastFile }
        }
        viewing?.let { file -> FullScreenPhoto(file) { viewing = null } }
    }
}

/** 撮った写真の保存先。アプリ専用の領域に、撮影時刻の名前で置く(撮った順に並ぶ)。 */
fun newCaptureFile(dir: File): File {
    dir.mkdirs()
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
    return File(dir, "JISUI_$stamp.jpg")
}
