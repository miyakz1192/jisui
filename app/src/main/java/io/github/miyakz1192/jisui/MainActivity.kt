package io.github.miyakz1192.jisui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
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
    var message by remember { mutableStateOf("見開きを画面に収めて、「撮る」か音量ボタンを押してください") }

    fun shoot() {
        val file = newCaptureFile(context.getExternalFilesDir("captures") ?: context.filesDir)
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        imageCapture.takePicture(options, ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    shots += 1
                    message = "保存しました: ${file.name}"
                }

                override fun onError(e: ImageCaptureException) {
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
                val view = PreviewView(ctx)
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener({
                    val provider = providerFuture.get()
                    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
                    Log.i(TAG, "撮影の解像度: ${imageCapture.resolutionInfo?.resolution}")
                }, ContextCompat.getMainExecutor(ctx))
                view
            },
        )
        // 本を左手で押さえ、右手でスマホを持つので、表示は左上、シャッターは右端の中央に置く
        Column(Modifier.align(Alignment.TopStart).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("撮った枚数: $shots", color = MaterialTheme.colorScheme.onPrimary)
            Text(message, color = MaterialTheme.colorScheme.onPrimary)
        }
        Button(
            onClick = { shoot() },
            shape = CircleShape,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 24.dp).size(96.dp),
        ) { Text("撮る") }
    }
}

/** 撮った写真の保存先。アプリ専用の領域に、撮影時刻の名前で置く(撮った順に並ぶ)。 */
fun newCaptureFile(dir: File): File {
    dir.mkdirs()
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
    return File(dir, "JISUI_$stamp.jpg")
}
