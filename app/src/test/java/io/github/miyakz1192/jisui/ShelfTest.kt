package io.github.miyakz1192.jisui

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShelfTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun 番号はその章の続きから振る() {
        val dir = Shelf.chapterDir(tmp.root, "ダミーの本", "第3章 ダミー")
        assertEquals("0001.jpg", Shelf.nextPhoto(dir).name)
        Shelf.nextPhoto(dir).writeText("x")
        java.io.File(dir, "0001.sent").writeText("{}")
        assertEquals("0002.jpg", Shelf.nextPhoto(dir).name)
        assertEquals(1, Shelf.photos(dir).size)
    }

    @Test fun フォルダ名に使えない文字を置き換える() {
        assertEquals("a_b_c", Shelf.folderName(" a/b:c "))
        assertEquals("_", Shelf.folderName(".."))
    }

    @Test fun 書名と章を符号化してURLにする() {
        assertEquals("http://host:1/api/done?book=%E6%9C%AC&chapter=a+b",
            Shelf.url("host:1/", "/api/done", "book" to "本", "chapter" to "a b"))
        assertEquals("https://h/api/ping", Shelf.url("https://h", "/api/ping"))
    }
}
