package io.github.miyakz1192.jisui

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 自動シャッターの判定を、アプリのフォルダのファイルに残す(端末の記録はすぐ流れて消えるため)。
 * 数値の合わせ込みに使う。一定の大きさを超えたら1世代だけ残して書き直す。
 */
class ShutterLog(private val file: File, private val maxBytes: Long = 2_000_000) {
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun write(line: String) {
        runCatching {
            file.parentFile?.mkdirs()
            if (file.length() > maxBytes) file.renameTo(File(file.path + ".1"))
            file.appendText("${fmt.format(Date())} $line\n")
        }
    }
}
