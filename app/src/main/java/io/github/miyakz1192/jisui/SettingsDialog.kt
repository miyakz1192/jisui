package io.github.miyakz1192.jisui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlin.concurrent.thread

/** 本と章、送り先を入れる画面。章を変えると、写真の番号はその章の続きから振る。 */
@Composable
fun SettingsDialog(initial: Settings, onDismiss: () -> Unit, onSave: (Settings) -> Unit) {
    var book by remember { mutableStateOf(initial.book) }
    var chapter by remember { mutableStateOf(initial.chapter) }
    var server by remember { mutableStateOf(initial.server) }
    var token by remember { mutableStateOf(initial.token) }
    var check by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本と章・送り先") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(book, { book = it }, label = { Text("書名") }, singleLine = true)
                OutlinedTextField(chapter, { chapter = it }, label = { Text("章(例: 第14章 マルコフ連鎖)") }, singleLine = true)
                OutlinedTextField(server, { server = it }, label = { Text("サーバ(アドレス:ポート)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(token, { token = it }, label = { Text("合言葉") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        check = "確かめています…"
                        val s = Settings(server, token, book, chapter)
                        thread {
                            val r = Server.call(s, "GET", "/api/ping")
                            check = when (r.code) {
                                200 -> "つながりました"
                                401 -> "つながりましたが、合言葉が違います"
                                0 -> "つながりません(${r.body})"
                                else -> "サーバの返事: ${r.code}"
                            }
                        }
                    }) { Text("つながるか確かめる") }
                    Text(check)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(Settings(server, token, book, chapter)) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("やめる") } },
    )
}
