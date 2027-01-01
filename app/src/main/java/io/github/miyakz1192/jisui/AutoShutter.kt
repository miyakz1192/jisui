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
 * 前のページとの比較は、手が写りやすい下側を除いて行う(めくろうと手を伸ばしただけで、同じページを撮らないため)。
 * 撮ると決めてからカメラが実際に撮り始めるまでに大きく動いたら、その写真は捨てて撮り直す
 * (画質優先の撮影は0.6〜1.2秒遅れ、その間にめくり始めると、めくりの途中が写るため)。
 * その間にスマホが大きく傾いたときも捨てる(撮り終えて下ろす途中や、構え直す途中に、机などが写るため)。
 * 撮り始めてからしばらく(露光と、画質優先の撮影で重ねる数枚の間)に動いたときも捨てる(文字が二重に写るため)。
 */
class AutoShutter(var settings: Settings = Settings()) {

    data class Settings(
        /** これ未満の動き(縮小画像の画素の差の平均、0〜255)なら静止とみなす。手持ちの揺れを許す値にする */
        val stillBelow: Double = 4.0,
        /** これを超える動きがあれば、めくった(または構え直した)とみなす */
        val moveAbove: Double = 12.0,
        /** 静止がこの時間続いたら撮る */
        val stableMillis: Long = 700,
        /** ピントの目安(鮮鋭度)がこれ未満なら撮らない。実測では、ページは1800〜3600、
         *  撮り終えて置く途中に何かへ近づいたぼけた写真は55 */
        val minSharpness: Double = 300.0,
        /** 前回撮った画像との差がこれ未満なら、同じページとみなして撮らない */
        val duplicateBelow: Double = 6.0,
        /** 水平からの傾き(度)がこれを超えたら撮らない。実測(自動で撮った63枚)では、正しく撮れたページは7〜19度、
         *  傾き25度で撮れた4枚はすべて関係ない写真(遠くの本や机)。構える途中や下ろすときは30〜55度 */
        val maxTilt: Double = 22.0,
        /** 前のページとの比較に使う、上からの割合。下側は、本を押さえる手やめくる手が写りやすい */
        val compareTop: Double = 0.65,
        /** 撮ると決めてから撮り始めるまでに、これを超える動きがあれば、その写真を捨てる */
        val captureMoveAbove: Double = 8.0,
        /** 撮り始めてから、この時間のあいだを露光とみなして動きを見張る */
        val exposureMillis: Long = 400,
        /** 露光のあいだに、これを超える動きがあれば、その写真を捨てる(文字が二重に写る) */
        val exposureMoveAbove: Double = 8.0,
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
    private var shotBefore: Frame? = null  // 捨てた写真の前に撮った画像(捨てたら比較の相手を戻す)
    private var watching = false
    private var motionWhileCapturing = 0.0
    private var tiltWhileCapturing: Double? = null
    private var exposeUntil: Long? = null  // 露光の見張りを終える時刻
    private var motionWhileExposing = 0.0
    private var framesWhileExposing = 0

    /** スマホの水平からの傾き(度)。センサーから入れる。null なら傾きでは止めない */
    @Volatile var tilt: Double? = null

    fun reset() {
        state = State.WAIT_STILL
        previous = null
        lastShot = null
        shotBefore = null
        stillSince = null
        watching = false
        exposeUntil = null
    }

    /** 手動で撮ったときにも呼ぶ。次は、めくりを待つ。撮り始めるまでの動きの見張りも始める */
    fun markShot(frame: Frame?) {
        shotBefore = lastShot
        lastShot = frame ?: previous
        state = State.WAIT_TURN
        stillSince = null
        watching = true
        motionWhileCapturing = 0.0
        tiltWhileCapturing = tilt
    }

    /** 撮ると決めてから撮り始めるまでの、いちばん大きな動きと傾き */
    data class Capture(val motion: Double, val tilt: Double?)

    /** カメラが撮り始めたときに呼ぶ。撮ると決めてからの、いちばん大きな動きと傾きを返す。
     *  timeMillis を渡すと、そこから露光の見張りを始める(フレームと同じ時計で渡す) */
    fun captureStarted(timeMillis: Long? = null): Capture {
        watching = false
        noteTilt(tilt)
        if (timeMillis != null) {
            exposeUntil = timeMillis + settings.exposureMillis
            motionWhileExposing = 0.0
            framesWhileExposing = 0
        }
        return Capture(motionWhileCapturing, tiltWhileCapturing)
    }

    /** 露光のあいだの、いちばん大きな動きと、そのあいだに届いたフレームの数 */
    data class Exposure(val motion: Double, val frames: Int)

    /** 写真ができたときに呼ぶ。露光のあいだの動きを返し、見張りを終える */
    fun exposureEnded(): Exposure {
        exposeUntil = null
        return Exposure(motionWhileExposing, framesWhileExposing)
    }

    /** 露光のあいだに大きく動いたか(文字が二重に写る)。フレームが届かなければ判断しない */
    fun shaken(e: Exposure): Boolean = e.frames > 0 && e.motion > settings.exposureMoveAbove

    /** 撮り始めるまでに大きく動いたか、傾いたか(自動で撮った写真を捨てるかどうか) */
    fun spoiled(c: Capture): Boolean =
        c.motion > settings.captureMoveAbove || (c.tilt ?: 0.0) > settings.maxTilt

    private fun noteTilt(t: Double?) {
        if (t != null) tiltWhileCapturing = maxOf(tiltWhileCapturing ?: t, t)
    }

    /** 撮った写真を捨てたときに呼ぶ。同じページを、もう一度撮れるようにする */
    fun discardShot() {
        lastShot = shotBefore
        state = State.WAIT_STILL
        stillSince = null
        watching = false
        exposeUntil = null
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
        if (watching) {
            motionWhileCapturing = maxOf(motionWhileCapturing, motion)
            noteTilt(tilt)
        }
        val until = exposeUntil
        if (until != null && timeMillis <= until) {
            motionWhileExposing = maxOf(motionWhileExposing, motion)
            framesWhileExposing++
        }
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
                if (shot != null && shot.width == frame.width && difference(shot, frame, s.compareTop) < s.duplicateBelow) {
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
        fun difference(a: Frame, b: Frame, top: Double = 1.0): Double {
            val n = (a.width * maxOf(1, (a.height * top).toInt())).coerceAtMost(a.pixels.size)
            var sum = 0L
            for (i in 0 until n) sum += abs(a.pixels[i] - b.pixels[i])
            return sum.toDouble() / n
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
