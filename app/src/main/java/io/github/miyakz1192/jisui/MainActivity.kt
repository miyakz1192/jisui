package io.github.miyakz1192.jisui

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.display.DisplayManager
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.Bundle
import android.util.Log
import android.view.Display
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import android.graphics.Bitmap
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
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
    val shutterLog = remember { ShutterLog(File(context.getExternalFilesDir("logs") ?: context.filesDir, "shutter.log")) }

    // スマホの傾き(水平からの角度)を、自動シャッターに渡し続ける
    DisposableEffect(Unit) {
        val sm = context.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { auto.tilt = AutoShutter.tiltDegrees(e.values[0], e.values[1], e.values[2]) }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm?.unregisterListener(listener) }
    }
    // 写真の上下を、いまの画面の向きに合わせ続ける。横向き(sensorLandscape)どうしの180度の回転では、
    // 画面は作り直されないので、撮影の向きが起動したときのまま残り、写真が上下逆さまになっていた
    DisposableEffect(Unit) {
        val dm = context.getSystemService(DisplayManager::class.java)
        fun sync() {
            val r = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: return
            if (imageCapture.targetRotation != r) {
                imageCapture.targetRotation = r
                shutterLog.write("画面の向き rotation=%d".format(r))
            }
        }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(id: Int) { if (id == Display.DEFAULT_DISPLAY) sync() }
            override fun onDisplayAdded(id: Int) {}
            override fun onDisplayRemoved(id: Int) {}
        }
        sync()
        dm?.registerDisplayListener(listener, null)
        onDispose { dm?.unregisterDisplayListener(listener) }
    }
    var capturing by remember { mutableStateOf(false) }
    val tone = remember { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }
    val vibrator = remember { context.getSystemService(Vibrator::class.java) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    var lastFile by remember { mutableStateOf<File?>(null) }
    var lastThumb by remember { mutableStateOf<Bitmap?>(null) }
    var viewing by remember { mutableStateOf<File?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    val root = remember { context.getExternalFilesDir("captures") ?: File(context.filesDir, "captures") }
    var settings by remember { mutableStateOf(Settings.load(context)) }
    var editing by remember { mutableStateOf(!settings.ready) }
    var confirmDone by remember { mutableStateOf(false) }
    var finishedDir by remember { mutableStateOf<File?>(null) }  // 撮り終わりを押した章(届く前から自動では撮らない)
    var retakeSeq by remember { mutableStateOf<Int?>(null) }  // 撮り直す写真の番号。次の1枚をこの番号で撮る
    var progress by remember { mutableStateOf(Progress()) }
    val chapterDir = Shelf.chapterDir(root, settings.book, settings.chapter)

    // 撮った枚数・届いた枚数・サーバでの処理の状態を、数秒おきに見直す
    LaunchedEffect(settings) {
        if (settings.ready) enqueueUnsent(context, chapterDir, settings.book, settings.chapter)
        var lastAsk = 0L
        while (true) {
            val now = System.currentTimeMillis()
            val askServer = settings.ready && Shelf.doneMark(chapterDir).exists() && now - lastAsk > 15_000
            if (askServer) lastAsk = now
            progress = withContext(Dispatchers.IO) { Progress.read(chapterDir, if (askServer) settings else null, progress) }
            delay(2_000)
        }
    }

    fun shoot(byAuto: Boolean = false) {
        if (capturing || editing || confirmDone) return
        if (!settings.ready) {
            message = "先に「本と章・送り先」を入れてください"
            return
        }
        capturing = true
        if (!byAuto) synchronized(auto) { auto.markShot(null) }  // 手動で撮ったときも、次はめくりを待つ
        // 撮影の処理はカメラの準備のときに1度だけ作られるので、いまの設定から置き場を求める(作ったときの値を使わない)
        val dir = Shelf.chapterDir(root, settings.book, settings.chapter)
        // 撮り終わりにした章では、自動では撮らない(撮り終えてスマホを置くときなどに、関係ない写真が撮れるため)。手動なら撮れる
        if (byAuto && (dir == finishedDir || Shelf.doneMark(dir).exists())) {
            capturing = false
            message = "撮り終わりにした章なので、自動では撮りません(撮り足すときは手動で)"
            return
        }
        val retake = retakeSeq
        val file = if (retake != null) Shelf.photoFile(dir, retake) else Shelf.nextPhoto(dir)
        if (retake != null) Shelf.sentMark(file).delete()  // 撮り直した写真を、もう一度送る
        val shotSettings = settings
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        val decided = System.currentTimeMillis()
        var moved = AutoShutter.Capture(0.0, null)
        imageCapture.takePicture(options, ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onCaptureStarted() {
                    moved = synchronized(auto) { auto.captureStarted(System.currentTimeMillis()) }
                    shutterLog.write("撮り始め ${file.name} 決めてから%dms 動き=%.1f 傾き=%.0f".format(
                        System.currentTimeMillis() - decided, moved.motion, moved.tilt ?: -1.0))
                }

                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    capturing = false
                    val exposed = synchronized(auto) { auto.exposureEnded() }
                    shutterLog.write("露光 ${file.name} 動き=%.1f フレーム=%d".format(exposed.motion, exposed.frames))
                    // 自動で撮ったのに、撮り始めるまでに大きく動いたか(めくり始めた)、傾いたか(下ろし始めた)、
                    // 露光のあいだに動いたら(文字が二重に写る)、捨てて撮り直す
                    if (byAuto && retake == null && (auto.spoiled(moved) || auto.shaken(exposed))) {
                        file.delete()
                        synchronized(auto) { auto.discardShot() }
                        message = "撮る途中で動いたか傾いたので、この写真は捨てました。止めると撮り直します"
                        shutterLog.write("捨てた ${file.name} 動き=%.1f 傾き=%.0f 露光中の動き=%.1f".format(
                            moved.motion, moved.tilt ?: -1.0, exposed.motion))
                        return
                    }
                    shots += 1
                    enqueuePhoto(context, file, shotSettings.book, shotSettings.chapter, replace = retake != null)
                    if (retake != null) retakeSeq = null
                    lastFile = file
                    analysisExecutor.execute {  // 縮小画像は裏で作る
                        val thumb = loadPhoto(file, 320)
                        ContextCompat.getMainExecutor(context).execute { lastThumb = thumb }
                    }
                    message = if (retake != null) "${retake}枚目を撮り直しました。続きのページに戻って撮ってください"
                              else "撮りました(${if (byAuto) "自動" else "手動"})。ページをめくってください"
                    tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                    vibrator?.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
                    Log.i(TAG, "撮影: ${file.name}(${if (byAuto) "自動" else "手動"})")
                    shutterLog.write("撮影 ${file.name} ${if (byAuto) "自動" else "手動"} 傾き=%.0f".format(auto.tilt ?: -1.0))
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
                    var lastReason = ""
                    analysis.setAnalyzer(analysisExecutor) { image ->
                        val plane = image.planes[0]
                        val buf = plane.buffer
                        val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                        val frame = AutoShutter.downsample(bytes, image.width, image.height,
                            plane.rowStride, plane.pixelStride, 64, 48)
                        image.close()
                        val now = System.currentTimeMillis()
                        val d = synchronized(auto) { auto.onFrame(frame, now) }
                        // 数値の合わせ込みのため、記録に残す。判定の理由が変わった瞬間(めくり検出・静止の開始・撮影)は間引かない
                        if (now - lastLog > 200 || d.shoot || d.reason != lastReason) {
                            lastLog = now
                            lastReason = d.reason
                            val line = "判定 %s 動き=%.1f 鮮鋭度=%.0f 傾き=%.0f %s".format(d.state, d.motion, d.sharpness, d.tilt ?: -1.0, d.reason)
                            Log.i(TAG, line)
                            shutterLog.write(line)
                        }
                        ContextCompat.getMainExecutor(ctx).execute {
                            status = "動き %.1f / 鮮鋭度 %.0f / 傾き %.0f° / %s".format(d.motion, d.sharpness, d.tilt ?: -1.0, d.reason)
                            // 撮り直しの間は、目当てのページへめくる途中で切れないよう、自動では撮らない
                            if (d.shoot && autoOn && viewing == null && retakeSeq == null) shoot(byAuto = true)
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
            Text("${settings.book} / ${settings.chapter}", color = MaterialTheme.colorScheme.onPrimary)
            Text(progress.summary(), color = MaterialTheme.colorScheme.onPrimary)
            Text(message, color = MaterialTheme.colorScheme.onPrimary)
            if (autoOn) Text(status, color = MaterialTheme.colorScheme.onPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { editing = true }) { Text("本と章・送り先") }
                progress.blurry.firstOrNull()?.let { n ->
                    if (retakeSeq == null) {
                        Button(onClick = {
                            retakeSeq = n
                            synchronized(auto) { auto.reset() }
                            message = "${n}枚目のページを開いたら、「撮る」か音量ボタンで撮ってください(撮り直しの間は自動で撮りません)"
                        }) { Text("${n}枚目を撮り直す") }
                    } else {
                        Button(onClick = { retakeSeq = null; message = "撮り直しをやめました" }) { Text("撮り直しをやめる") }
                    }
                }
                if (settings.ready && progress.shot > 0) Button(onClick = { confirmDone = true }) { Text("撮り終わり") }
            }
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
        if (editing) {
            SettingsDialog(settings, onDismiss = { editing = false }) {
                it.save(context)
                settings = Settings.load(context)
                editing = false
                synchronized(auto) { auto.reset() }
            }
        }
        if (confirmDone) {
            AlertDialog(
                onDismissRequest = { confirmDone = false },
                title = { Text("撮り終わり") },
                text = { Text("「${settings.chapter}」を撮り終わりにして、サーバで文字起こしを始めますか？(${progress.shot}枚。届いていない写真は、届いてから知らせます)") },
                confirmButton = {
                    TextButton(onClick = {
                        enqueueDone(context, chapterDir, settings.book, settings.chapter)
                        finishedDir = chapterDir
                        confirmDone = false
                        message = "撮り終わりを送ります。次の章は「本と章・送り先」で章を変えてください"
                    }) { Text("撮り終わりにする") }
                },
                dismissButton = { TextButton(onClick = { confirmDone = false }) { Text("やめる") } },
            )
        }
    }
}

/** 章の進み具合。サーバの状態は、撮り終わりを送った章についてだけ尋ねる。 */
data class Progress(val shot: Int = 0, val sent: Int = 0, val noGutter: List<Int> = emptyList(),
                    val blurry: List<Int> = emptyList(),
                    val doneSent: Boolean = false, val server: String = "",
                    val pages: PageCheck = PageCheck()) {
    fun summary(): String = buildString {
        append("撮影 ${shot}枚・送信済み ${sent}枚")
        if (noGutter.isNotEmpty()) append("・本が写っていないので除いた: ${noGutter.joinToString(", ")}枚目")
        if (blurry.isNotEmpty()) append("・ぶれている: ${blurry.joinToString(", ")}枚目")
        pages.describe().takeIf { it.isNotEmpty() }?.let { append("・$it") }
        if (doneSent) append("・撮り終わりを送信済み")
        if (server.isNotEmpty()) append("・$server")
    }

    companion object {
        private val STATES = mapOf("queued" to "処理待ち", "running" to "処理中", "done" to "完了",
            "partial" to "一部失敗(あとで読み直す)", "failed" to "失敗")

        fun read(dir: File, ask: Settings?, prev: Progress): Progress {
            val photos = Shelf.photos(dir)
            val marks = photos.map { Shelf.sentMark(it) }.filter { it.exists() }
            val replies = marks.mapNotNull { m -> runCatching { JSONObject(m.readText()) }.getOrNull() }
            val blurry = replies.filter { it.optBoolean("blurry", false) }.map { it.optInt("seq") }.sorted()
            val noGutter = marks.mapNotNull { m ->
                runCatching { JSONObject(m.readText()) }.getOrNull()
                    ?.takeIf { !it.optBoolean("gutter_found", true) }?.optInt("seq")
            }
            // 抜けと重複は、サーバがいちばん最後に受け取った写真への返事が、章全体を見た最新のもの
            val pages = replies.filter { it.has("check") }.maxByOrNull { it.optDouble("received", 0.0) }
                ?.let { runCatching { PageCheck.from(it) }.getOrNull() } ?: PageCheck()
            val doneSent = Shelf.doneMark(dir).exists()
            var server = if (doneSent) prev.server else ""
            if (ask != null) {
                val r = Server.call(ask, "GET", "/api/status", null, "book" to ask.book, "chapter" to ask.chapter)
                server = runCatching {
                    val job = JSONObject(r.body).optJSONObject("job") ?: return@runCatching "サーバ: ジョブなし"
                    val state = STATES[job.optString("state")] ?: job.optString("state")
                    val note = job.optString("message").takeIf { it.isNotEmpty() }?.let { "($it)" } ?: ""
                    if (job.isNull("pages")) "サーバ: $state"
                    else "サーバ: $state ${job.optInt("ok")}/${job.optInt("pages")}ページ、要確認 ${job.optInt("review")}件$note"
                }.getOrDefault("サーバ: 状態を読めません(${r.code})")
            }
            return Progress(photos.size, marks.size, noGutter, blurry, doneSent, server, pages)
        }
    }
}
