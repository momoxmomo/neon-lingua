package com.example.livetranslator

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

// 登録したサーバーをまとめて確かめる。全部を同時に始めるので、1つが失敗や無応答でも残りは続く
object ServerTest {
    class Job(val name: String, val run: () -> String)   // run は成功時の説明を返す。失敗なら例外を投げる
    class Result(val name: String, val ok: Boolean, val message: String)

    // すぐに戻り、終わったものから onResult を1回ずつ呼ぶ(別スレッドから)。timeoutMs を過ぎたら無応答とみなす
    fun runAll(jobs: List<Job>, timeoutMs: Long, onResult: (Int, Result) -> Unit) = jobs.forEachIndexed { i, job ->
        val told = AtomicBoolean(false)
        fun tell(ok: Boolean, message: String) { if (told.compareAndSet(false, true)) onResult(i, Result(job.name, ok, message)) }
        val worker = thread(isDaemon = true) {
            try { tell(true, job.run()) } catch (e: Exception) { tell(false, e.message ?: e.javaClass.simpleName) }
        }
        thread(isDaemon = true) { worker.join(timeoutMs); tell(false, "応答がありません") }
    }
}
