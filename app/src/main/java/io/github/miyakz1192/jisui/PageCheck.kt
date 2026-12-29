package io.github.miyakz1192.jisui

import org.json.JSONObject

/**
 * サーバが写真からページ番号を読み、章の中で見つけた抜けと重複。画面に出す文を作る。
 * seq は写真の番号(n枚目)。
 */
data class PageCheck(
    val missing: List<Missing> = emptyList(),
    val duplicates: List<Pair<Int, Int>> = emptyList(),
    val surplus: List<Surplus> = emptyList(),
    val lastPage: Int? = null,
    val late: List<Pair<Int, Int>> = emptyList(),  // (写真の番号, ページ番号) 抜けを後から撮って埋めた写真
) {
    data class Missing(val after: Int, val before: Int, val first: Int, val last: Int)
    data class Surplus(val after: Int, val before: Int, val count: Int)

    /** 画面に出す文。何も無ければ空 */
    fun describe(): String = buildList {
        lastPage?.let { add("いま ${it}ページ") }
        missing.forEach { add("抜け: ${it.first}〜${it.last}ページ(${it.after}枚目と${it.before}枚目の間)") }
        duplicates.forEach { add("重複: ${it.first}枚目と${it.second}枚目が同じページ") }
        surplus.forEach { add("同じページの撮り直しが ${it.after}〜${it.before}枚目の間に${it.count}枚") }
        late.forEach { add("${it.first}枚目は ${it.second}ページの位置に並べ替えます") }
    }.joinToString("・")

    companion object {
        /** 写真への返事(JSON)から読む。lastPage は今の写真の左ページの番号(並びと合ったものだけ) */
        fun from(reply: JSONObject): PageCheck {
            val c = reply.optJSONObject("check") ?: return PageCheck()
            fun objs(name: String) = c.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.get(it) } } ?: emptyList()
            return PageCheck(
                missing = objs("missing").map { it as JSONObject }.map {
                    val p = it.getJSONArray("pages")
                    Missing(it.getInt("after"), it.getInt("before"), p.getInt(0), p.getInt(1))
                },
                duplicates = objs("duplicates").map { it as org.json.JSONArray }.map { it.getInt(0) to it.getInt(1) },
                late = objs("late").map { it as JSONObject }.map { it.getInt("seq") to it.getInt("page") },
                surplus = objs("surplus").map { it as JSONObject }.map { Surplus(it.getInt("after"), it.getInt("before"), it.getInt("count")) },
                // 読み違いを出さないよう、章の並びと合った番号だけを使う
                lastPage = c.optJSONObject("pages")?.let { p ->
                    val key = reply.optInt("seq").toString()
                    if (p.has(key)) p.getInt(key) else null
                },
            )
        }
    }
}
