package io.github.miyakz1192.jisui

import android.content.Context
import java.io.File
import java.net.URLEncoder

/** 送り先と、いま撮っている本と章。アプリ専用の設定ファイルにだけ置く(合言葉をコードやログに出さない)。 */
data class Settings(val server: String, val token: String, val book: String, val chapter: String) {
    val ready: Boolean get() = server.isNotBlank() && token.isNotBlank() && book.isNotBlank() && chapter.isNotBlank()

    fun save(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("server", server.trim()).putString("token", token.trim())
            .putString("book", book.trim()).putString("chapter", chapter.trim()).apply()
    }

    companion object {
        private const val PREFS = "jisui"

        fun load(context: Context): Settings {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return Settings(p.getString("server", "") ?: "", p.getString("token", "") ?: "",
                p.getString("book", "") ?: "", p.getString("chapter", "") ?: "")
        }
    }
}

/**
 * 章ごとの写真の置き場。captures/<書名>/<章>/0001.jpg のように、撮った順の番号で置く。
 * サーバに届いた写真には 0001.sent(サーバの返事)を、撮り終わりが届いた章には done.json を置く。
 */
object Shelf {
    private val UNSAFE = Regex("""[\\/:*?"<>|\u0000-\u001f]""")
    private val PHOTO = Regex("""^(\d{4})\.jpg$""")

    fun folderName(name: String): String = UNSAFE.replace(name.trim(), "_").trim('.', ' ').take(60).ifEmpty { "_" }

    fun chapterDir(root: File, book: String, chapter: String): File =
        File(File(root, folderName(book)), folderName(chapter))

    fun seqOf(file: File): Int? = PHOTO.matchEntire(file.name)?.groupValues?.get(1)?.toInt()

    fun photos(dir: File): List<File> =
        (dir.listFiles() ?: emptyArray()).filter { seqOf(it) != null }.sortedBy { it.name }

    fun photoFile(dir: File, seq: Int): File = File(dir, "%04d.jpg".format(seq))

    fun nextPhoto(dir: File): File {
        dir.mkdirs()
        return photoFile(dir, (photos(dir).mapNotNull { seqOf(it) }.maxOrNull() ?: 0) + 1)
    }

    fun sentMark(photo: File): File = File(photo.parentFile, photo.nameWithoutExtension + ".sent")

    fun doneMark(dir: File): File = File(dir, "done.json")

    /** 送り先のURL。書名と章は UTF-8 で符号化してクエリに入れる。 */
    fun url(server: String, path: String, vararg query: Pair<String, String>): String {
        val base = server.trim().trimEnd('/').let { if ("://" in it) it else "http://$it" }
        val q = query.joinToString("&") { (k, v) -> "$k=" + URLEncoder.encode(v, "UTF-8") }
        return "$base$path" + if (q.isEmpty()) "" else "?$q"
    }
}
