package io.github.miyakz1192.jisui

import org.junit.Assert.assertEquals
import org.junit.Test

/** 抜けと重複の知らせ方のテスト。番号はすべて作った値。 */
class PageCheckTest {
    @Test
    fun 何も無ければ空() {
        assertEquals("", PageCheck().describe())
    }

    @Test
    fun 抜けと重複を文にする() {
        val c = PageCheck(
            missing = listOf(PageCheck.Missing(after = 2, before = 3, first = 56, last = 57)),
            duplicates = listOf(4 to 5),
            surplus = listOf(PageCheck.Surplus(after = 6, before = 9, count = 1)),
            lastPage = 62,
        )
        assertEquals(
            "いま 62ページ・抜け: 56〜57ページ(2枚目と3枚目の間)・重複: 4枚目と5枚目が同じページ" +
                "・同じページの撮り直しが 6〜9枚目の間に1枚",
            c.describe(),
        )
    }

    @Test
    fun 後から撮った抜けを並べ替えると知らせる() {
        assertEquals("5枚目は 56ページの位置に並べ替えます", PageCheck(late = listOf(5 to 56)).describe())
    }
}
