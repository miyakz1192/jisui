package io.github.miyakz1192.jisui

import io.github.miyakz1192.jisui.AutoShutter.Frame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 自動シャッターの判定のテスト。画像はすべて計算で作ったダミー。 */
class AutoShutterTest {

    /** 縞模様の「ページ」。seed を変えると別のページになる。shift で手の揺れを真似る */
    private fun page(seed: Int, shift: Int = 0, blur: Boolean = false): Frame {
        val w = 64
        val h = 48
        val px = IntArray(w * h) { i ->
            val x = i % w + shift
            val y = i / w
            if (blur) 128 else if (((x / (2 + seed % 3)) + (y / 3) * seed) % 2 == 0) 30 else 220
        }
        return Frame(w, h, px)
    }

    private fun feed(a: AutoShutter, frames: List<Frame>, startMillis: Long = 0, stepMillis: Long = 100) =
        frames.mapIndexed { i, f -> a.onFrame(f, startMillis + i * stepMillis) }

    @Test
    fun 静止が続いたら1回だけ撮る() {
        val a = AutoShutter()
        val shots = feed(a, List(20) { page(1) }).count { it.shoot }
        assertEquals(1, shots)
        assertEquals(AutoShutter.State.WAIT_TURN, a.state)
    }

    @Test
    fun 静止の時間が足りなければ撮らない() {
        val a = AutoShutter()
        assertFalse(feed(a, List(5) { page(1) }).any { it.shoot })  // 400ms しか静止していない
    }

    @Test
    fun めくったら次のページを撮る() {
        val a = AutoShutter()
        val frames = List(10) { page(1) } + listOf(page(2, shift = 7), page(3, shift = 3)) + List(10) { page(2) }
        assertEquals(2, feed(a, frames).count { it.shoot })
    }

    @Test
    fun めくらずに手だけ動かしたら同じページは撮らない() {
        val a = AutoShutter()
        val frames = List(10) { page(1) } + listOf(page(2, shift = 7)) + List(10) { page(1) }
        val decisions = feed(a, frames)
        assertEquals(1, decisions.count { it.shoot })
        assertTrue(decisions.last().reason.contains("同じ"))
    }

    @Test
    fun ぼけていたら撮らない() {
        val a = AutoShutter()
        val decisions = feed(a, List(20) { page(1, blur = true) })
        assertFalse(decisions.any { it.shoot })
        assertTrue(decisions.last().reason.contains("ピント"))
    }

    @Test
    fun 縮小画像はブロックの平均になる() {
        // 左半分が 0、右半分が 200 の 8x4 の画像を 2x1 に縮める
        val w = 8
        val h = 4
        val y = ByteArray(w * h) { i -> if (i % w < 4) 0 else 200.toByte() }
        val f = AutoShutter.downsample(y, w, h, rowStride = w, pixelStride = 1, outWidth = 2, outHeight = 1)
        assertEquals(listOf(0, 200), f.pixels.toList())
    }

    @Test
    fun 傾いているあいだは撮らず_水平に戻したら撮る() {
        val a = AutoShutter()
        a.tilt = 60.0  // 下ろす途中
        val tilted = feed(a, List(20) { page(1) })
        assertFalse(tilted.any { it.shoot })
        assertTrue(tilted.last().reason.contains("傾いて"))
        a.tilt = 10.0
        assertEquals(1, feed(a, List(3) { page(1) }, startMillis = 2000).count { it.shoot })
    }

    @Test
    fun 重力の向きから傾きを求める() {
        assertEquals(0.0, AutoShutter.tiltDegrees(0f, 0f, 9.8f), 0.1)    // 画面を上に水平
        assertEquals(0.0, AutoShutter.tiltDegrees(0f, 0f, -9.8f), 0.1)   // 画面を下に水平
        assertEquals(90.0, AutoShutter.tiltDegrees(0f, 9.8f, 0f), 0.1)   // 立てている
        assertEquals(45.0, AutoShutter.tiltDegrees(0f, 6.93f, 6.93f), 0.5)
    }

    /** 下側に「手」(暗い帯)を描き足したページ */
    private fun withHand(f: Frame, rows: IntRange): Frame {
        val px = f.pixels.copyOf()
        for (y in rows) for (x in 10 until 40) px[y * f.width + x] = 90
        return Frame(f.width, f.height, px)
    }

    @Test
    fun めくろうと手を伸ばしただけなら_同じページは撮らない() {
        val a = AutoShutter()
        val frames = List(10) { page(1) } + listOf(page(2, shift = 7)) + List(10) { withHand(page(1), 34 until 48) }
        val decisions = feed(a, frames)
        assertEquals(1, decisions.count { it.shoot })
        assertTrue(decisions.last().reason.contains("同じ"))
    }

    @Test
    fun 撮り始めるまでの動きを返し_捨てたら同じページを撮り直す() {
        val a = AutoShutter()
        assertEquals(1, feed(a, List(10) { page(1) }).count { it.shoot })
        feed(a, listOf(page(2, shift = 5)), startMillis = 1000)    // 撮る前にめくり始めた
        assertTrue(a.spoiled(a.captureStarted()))
        a.discardShot()
        assertEquals(AutoShutter.State.WAIT_STILL, a.state)
        assertEquals(1, feed(a, List(10) { page(1) }, startMillis = 2000).count { it.shoot })
    }

    @Test
    fun 撮り始めるまでに傾いたら_捨てる写真とみなす() {
        val a = AutoShutter()
        a.tilt = 15.0
        assertEquals(1, feed(a, List(10) { page(1) }).count { it.shoot })
        a.tilt = 36.0                                                // 撮り終えて下ろし始めた
        feed(a, listOf(page(1)), startMillis = 1000)
        a.tilt = 15.0                                                // 撮り始めには戻っていても
        val c = a.captureStarted()
        assertEquals(36.0, c.tilt!!, 0.01)
        assertTrue(a.spoiled(c))
    }

    @Test
    fun 撮り始めるまで静かで水平なら_捨てない() {
        val a = AutoShutter()
        a.tilt = 15.0
        assertEquals(1, feed(a, List(10) { page(1) }).count { it.shoot })
        feed(a, listOf(page(1)), startMillis = 1000)
        assertFalse(a.spoiled(a.captureStarted()))
    }

    @Test
    fun 境目の25度で止めて構えても撮らず_普段の19度なら撮る() {
        val a = AutoShutter()
        a.tilt = 25.0  // 遠くから本と机を写すように構えた(テスト7・10で関係ない写真が撮れた角度)
        assertFalse(feed(a, List(20) { page(1) }).any { it.shoot })
        a.tilt = 19.0  // 正しく撮れたページの最大
        assertEquals(1, feed(a, List(10) { page(1) }, startMillis = 3000).count { it.shoot })
    }

    @Test
    fun 露光のあいだに動いたら_捨てる写真とみなす() {
        val a = AutoShutter()
        assertEquals(1, feed(a, List(10) { page(1) }).count { it.shoot })
        a.captureStarted(1000)
        feed(a, listOf(page(1), page(2, shift = 5)), startMillis = 1100)  // 露光のあいだに手が動いた
        feed(a, listOf(page(3, shift = 9)), startMillis = 1600)          // 露光のあと(めくり始め)は数えない
        val e = a.exposureEnded()
        assertEquals(2, e.frames)
        assertTrue(a.shaken(e))
    }

    @Test
    fun 露光のあいだ静かなら_捨てない_フレームが届かなければ判断しない() {
        val a = AutoShutter()
        assertEquals(1, feed(a, List(10) { page(1) }).count { it.shoot })
        a.captureStarted(1000)
        feed(a, List(3) { page(1) }, startMillis = 1100)
        assertFalse(a.shaken(a.exposureEnded()))
        a.captureStarted(5000)
        assertFalse(a.shaken(a.exposureEnded()))  // 撮影中に映像が止まる端末
    }
}
