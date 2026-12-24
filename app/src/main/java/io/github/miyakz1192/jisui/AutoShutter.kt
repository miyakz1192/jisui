package io.github.miyakz1192.jisui

import kotlin.math.abs

/**
 * 自動シャッターの判定。カメラの低解像度の映像(白黒の縮小画像)を1フレームずつ受け取り、
 * 「撮る」タイミングを決める。Android に依存しないので、JVM のテストで確かめられる。
 *
 * 状態の移り変わり:
 *   静止待ち --(動きの小さい状態が stableMillis 続き、ピントが合っている)--> 撮影 --> めくり待ち
 *   めくり待ち --(大きな動き = ページをめくった、手を動かした)--> 静止待ち
 * 撮る直前に、前回撮った画像とほぼ同じなら撮らない(めくらずに手だけ動かした場合の重複防止)。
 * スマホが水平から大きく傾いているときも撮らない(下ろす途中や、床・机を写したときに切れないため)。
 */
class AutoShutter(var settings: Settings = Settings()) {

    data class Settings(
        /** これ未満の動き(縮小画像の画素の差の平均、0〜255)なら静止とみなす。手持ちの揺れを許す値にする */
        val stillBelow: Double = 4.0,
        /** これを超える動きがあれば、めくった(または構え直した)とみなす */
        val moveAbove: Double = 12.0,
        /** 静止がこの時間続いたら撮る */
        val stableMillis: Long = 700,
        /** ピントの目安(鮮鋭度)がこれ未満なら撮らない */
        val minSharpness: Double = 30.0,
        /** 前回撮った画像との差がこれ未満なら、同じページとみなして撮らない */
        val duplicateBelow: Double = 6.0,
        /** 水平からの傾き(度)がこれを超えたら撮らない。実測では、撮るときは14〜16度、構える途中や下ろすときは30〜55度 */
        val maxTilt: Double = 25.0,
    )

    enum class State { WAIT_STILL, WAIT_TURN }

    /** 1フレームの判定結果。画面の表示と、合わせ込みのための記録に使う */
    data class Decision(
        val state: State,
        val shoot: Boolean,
        val motion: Double,
        val sharpness: Double,
        val reason: String,
        val tilt: Double? = null,
    )

    var state = State.WAIT_STILL
        private set
    private var previous: Frame? = null
    private var lastShot: Frame? = null
    private var stillSince: Long? = null

    /** スマホの水平からの傾き(度)。センサーから入れる。null なら傾きでは止めない */
    @Volatile var tilt: Double? = null

    fun reset() {
        state = State.WAIT_STILL
        previous = null
        lastShot = null
        stillSince = null
    }

    /** 手動で撮ったときにも呼ぶ。次は、めくりを待つ */
    fun markShot(frame: Frame?) {
        lastShot = frame ?: previous
        state = State.WAIT_TURN
        stillSince = null
    }

    fun onFrame(frame: Frame, timeMillis: Long): Decision = decide(frame, timeMillis).copy(tilt = tilt)

    private fun decide(frame: Frame, timeMillis: Long): Decision {
        val prev = previous
        previous = frame
        val sharp = sharpness(frame)
        if (prev == null || prev.width != frame.width || prev.height != frame.height) {
            return Decision(state, false, 0.0, sharp, "最初のフレーム")
        }
        val motion = difference(prev, frame)
        val s = settings
        when (state) {
            State.WAIT_TURN -> {
                if (motion > s.moveAbove) {
                    state = State.WAIT_STILL
                    stillSince = null
                    return Decision(state, false, motion, sharp, "動きを検出")
                }
                return Decision(state, false, motion, sharp, "めくりを待っています")
            }
            State.WAIT_STILL -> {
                if (motion >= s.stillBelow) {
                    stillSince = null
                    return Decision(state, false, motion, sharp, "動いています")
                }
                val since = stillSince ?: timeMillis.also { stillSince = it }
                if (timeMillis - since < s.stableMillis) {
                    return Decision(state, false, motion, sharp, "静止を確かめています")
                }
                val t = tilt
                if (t != null && t > s.maxTilt) {
                    return Decision(state, false, motion, sharp, "傾いています。スマホを水平に構えてください")
                }
                if (sharp < s.minSharpness) {
                    return Decision(state, false, motion, sharp, "ピントが合っていません")
                }
                val shot = lastShot
                if (shot != null && shot.width == frame.width && difference(shot, frame) < s.duplicateBelow) {
                    return Decision(state, false, motion, sharp, "前のページと同じです。めくってください")
                }
                markShot(frame)
                return Decision(State.WAIT_STILL, true, motion, sharp, "撮影")
            }
        }
    }

    /** 白黒の縮小画像。画素は 0〜255 */
    class Frame(val width: Int, val height: Int, val pixels: IntArray) {
        init {
            require(pixels.size == width * height)
        }
    }

    companion object {
        /** 重力の向き(端末の x, y, z 軸の成分)から、画面が水平からどれだけ傾いているか(度)を求める */
        fun tiltDegrees(x: Float, y: Float, z: Float): Double {
            val g = kotlin.math.sqrt((x * x + y * y + z * z).toDouble())
            if (g < 1e-3) return 0.0
            return Math.toDegrees(kotlin.math.acos((abs(z) / g).coerceIn(0.0, 1.0)))
        }

        /** 2枚の縮小画像の、画素の差の平均 */
        fun difference(a: Frame, b: Frame): Double {
            var sum = 0L
            for (i in a.pixels.indices) sum += abs(a.pixels[i] - b.pixels[i])
            return sum.toDouble() / a.pixels.size
        }

        /** ピントの目安。隣り合う画素の差(ラプラシアン)の分散。ぼけていると小さくなる */
        fun sharpness(f: Frame): Double {
            val w = f.width
            val h = f.height
            if (w < 3 || h < 3) return 0.0
            var sum = 0.0
            var sumSq = 0.0
            var n = 0
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    val lap = (4 * f.pixels[i] - f.pixels[i - 1] - f.pixels[i + 1] - f.pixels[i - w] - f.pixels[i + w]).toDouble()
                    sum += lap
                    sumSq += lap * lap
                    n++
                }
            }
            val mean = sum / n
            return sumSq / n - mean * mean
        }

        /**
         * カメラの輝度(Y)の面から、縮小した白黒画像を作る。ブロックごとの平均をとる。
         * rowStride と pixelStride は、カメラが返す面の並び方。
         */
        fun downsample(
            y: ByteArray, srcWidth: Int, srcHeight: Int, rowStride: Int, pixelStride: Int,
            outWidth: Int, outHeight: Int,
        ): Frame {
            val out = IntArray(outWidth * outHeight)
            val bw = srcWidth / outWidth
            val bh = srcHeight / outHeight
            val step = maxOf(1, bw / 4)  // ブロック内は間引いて読む(速さのため)
            for (oy in 0 until outHeight) {
                for (ox in 0 until outWidth) {
                    var sum = 0
                    var n = 0
                    var yy = oy * bh
                    while (yy < (oy + 1) * bh) {
                        var xx = ox * bw
                        while (xx < (ox + 1) * bw) {
                            sum += y[yy * rowStride + xx * pixelStride].toInt() and 0xFF
                            n++
                            xx += step
                        }
                        yy += step
                    }
                    out[oy * outWidth + ox] = if (n > 0) sum / n else 0
                }
            }
            return Frame(outWidth, outHeight, out)
        }
    }
}
