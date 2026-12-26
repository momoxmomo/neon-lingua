package com.example.livetranslator

import android.content.Context
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL

// 自宅のPCへの道を自動で選ぶ。直接届けばそのまま、届かなければ外からの道(自分用の版だけにある)を通る
object Route {
    interface Away {
        val ready: Boolean                  // 一度ログインしてあるか
        fun open(): Proxy?                  // 外からの道を開く(開けなければ null)
        fun setup(show: (String) -> Unit)   // 初回のログイン(裏のスレッドで呼ぶ)
    }

    private const val PROBE_MS = 600
    private const val KEEP_MS = 30_000L
    const val AWAY_EXTRA_MS = 3000         // 外からは往復が遅いので、そのぶん長く待つ

    var away: Away? = null
        private set
    private val checked = HashMap<String, Pair<Long, Proxy?>>()

    // 自分用の版にだけある部品を読み込む。公開用の版では何もしない
    fun load(context: Context) {
        if (away != null || !BuildConfig.MINE) return
        away = try {
            Class.forName("com.example.livetranslator.AwayRoute").getConstructor(Context::class.java)
                .newInstance(context.applicationContext) as Away
        } catch (_: Throwable) { null }
    }

    // この相手へ使う道(null なら直接)。結果はしばらく覚えておく
    @Synchronized
    private fun proxyFor(url: URL): Proxy? {
        val a = away?.takeIf { it.ready } ?: return null
        if (!isHome(url.host)) return null
        val key = "${url.host}:${url.port}"
        val now = System.currentTimeMillis()
        checked[key]?.let { (at, proxy) -> if (now - at < KEEP_MS) return proxy }
        val direct = try {
            Socket().use { it.connect(InetSocketAddress(url.host, url.port), PROBE_MS) }
            true
        } catch (_: Exception) { false }
        val proxy = if (direct) null else a.open()
        if (direct || proxy != null) checked[key] = now to proxy
        return proxy
    }

    // 自宅のLANの住所だけを外からの道に通す(Gemini や DeepL は通さない)
    private fun isHome(host: String) = host.startsWith("192.168.")

    // 接続を作る。外からの道を通るときは、待ち時間を延ばす
    fun open(url: URL, connectMs: Int, readMs: Int): HttpURLConnection {
        val proxy = proxyFor(url)
        val conn = (if (proxy == null) url.openConnection() else url.openConnection(proxy)) as HttpURLConnection
        conn.connectTimeout = if (proxy == null) connectMs else connectMs + AWAY_EXTRA_MS
        conn.readTimeout = if (proxy == null) readMs else readMs + AWAY_EXTRA_MS
        return conn
    }

    // つながらなかったときは、次の接続で道を選び直す
    @Synchronized
    fun forget() = checked.clear()
}
