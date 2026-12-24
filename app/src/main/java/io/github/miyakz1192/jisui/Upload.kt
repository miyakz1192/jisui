package io.github.miyakz1192.jisui

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

private const val TAG = "jisui"

/** サーバの返事。code が 0 のときは、つながらなかった。 */
data class Reply(val code: Int, val body: String)

object Server {
    fun call(settings: Settings, method: String, path: String, body: File? = null,
             vararg query: Pair<String, String>): Reply {
        val conn = URL(Shelf.url(settings.server, path, *query)).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("Authorization", "Bearer ${settings.token}")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "image/jpeg")
                conn.setFixedLengthStreamingMode(body.length())
                conn.outputStream.use { out -> body.inputStream().use { it.copyTo(out) } }
            } else if (method == "POST") {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(0)
                conn.outputStream.close()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            Reply(code, stream?.bufferedReader()?.use { it.readText() } ?: "")
        } catch (e: IOException) {
            Reply(0, e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }
}

private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

/** 撮った写真を送る仕事を積む。届かなければ、間をあけて送り直す(アプリを閉じても続く)。 */
fun enqueuePhoto(context: Context, photo: File, book: String, chapter: String, replace: Boolean = false) {
    val seq = Shelf.seqOf(photo) ?: return
    val req = OneTimeWorkRequestBuilder<PhotoWorker>()
        .setInputData(workDataOf("path" to photo.path, "book" to book, "chapter" to chapter, "seq" to seq))
        .setConstraints(constraints)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
    // 撮り直しは、前の写真を送る仕事が残っていても置き換える
    WorkManager.getInstance(context).enqueueUniqueWork("photo:${photo.path}",
        if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
}

/** 撮り終わりを知らせる仕事を積む。章の写真がすべて届いてから送る。 */
fun enqueueDone(context: Context, dir: File, book: String, chapter: String) {
    val req = OneTimeWorkRequestBuilder<DoneWorker>()
        .setInputData(workDataOf("dir" to dir.path, "book" to book, "chapter" to chapter))
        .setConstraints(constraints)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork("done:${dir.path}", ExistingWorkPolicy.REPLACE, req)
}

/** 送り残しを積み直す(前に積んだ仕事が失敗で終わっていた場合のため)。 */
fun enqueueUnsent(context: Context, dir: File, book: String, chapter: String) {
    Shelf.photos(dir).filter { !Shelf.sentMark(it).exists() }.forEach { enqueuePhoto(context, it, book, chapter) }
}

class PhotoWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val photo = File(inputData.getString("path") ?: return Result.failure())
        if (!photo.exists()) return Result.failure()
        if (Shelf.sentMark(photo).exists()) return Result.success()
        val settings = Settings.load(applicationContext)  // 送るときの設定を使う(直せば次の送り直しから効く)
        if (settings.server.isBlank() || settings.token.isBlank()) return Result.retry()
        val book = inputData.getString("book") ?: return Result.failure()
        val chapter = inputData.getString("chapter") ?: return Result.failure()
        val seq = inputData.getInt("seq", 0)
        val r = Server.call(settings, "POST", "/api/photo", photo,
            "book" to book, "chapter" to chapter, "seq" to seq.toString())
        Log.i(TAG, "送信: ${photo.name} → ${r.code}")
        return when {
            r.code == 200 -> { Shelf.sentMark(photo).writeText(r.body); Result.success() }
            r.code == 0 || r.code >= 500 || r.code == 401 -> Result.retry()  // 合言葉の誤りも、直せば届く
            else -> Result.failure()
        }
    }
}

class DoneWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val dir = File(inputData.getString("dir") ?: return Result.failure())
        if (Shelf.photos(dir).any { !Shelf.sentMark(it).exists() }) return Result.retry()
        val settings = Settings.load(applicationContext)
        if (settings.server.isBlank() || settings.token.isBlank()) return Result.retry()
        val r = Server.call(settings, "POST", "/api/done", null,
            "book" to (inputData.getString("book") ?: ""), "chapter" to (inputData.getString("chapter") ?: ""))
        Log.i(TAG, "撮り終わり: ${dir.name} → ${r.code}")
        return when {
            r.code == 200 -> { Shelf.doneMark(dir).writeText(r.body); Result.success() }
            r.code == 0 || r.code >= 500 || r.code == 401 -> Result.retry()
            else -> Result.failure()
        }
    }
}
