package com.metrolist.music.leve

import java.io.File
import java.util.Locale

/** Placar dos testes de estresse do Leve Music: cada verificação vira uma linha em app/build/stress/music.tsv. */
object Placar {
    private val out: File by lazy {
        File(System.getProperty("leve.stress.out") ?: "build/stress", "music.tsv").also { it.parentFile?.mkdirs() }
    }

    @Synchronized
    fun check(level: Int, area: String, name: String, ok: Boolean, detail: String, skipped: Boolean = false) {
        val clean = detail.replace('\t', ' ').replace('\n', ' ').take(1500)
        val n = name.replace('\t', ' ').replace('\n', ' ')
        val tag = if (skipped) "SKIP" else if (ok) "PASS" else "FAIL"
        out.appendText("$level\t$area\t$n\t$tag\t$clean\n")
        println((if (skipped) "  ~ " else if (ok) "  ✔ " else "  ✘ ") + "N$level [$area] $name — $clean")
    }

    /** Roda a verificação; exceção = falha (o resto continua). Devolver "FAIL:..." também é falha. */
    fun run(level: Int, area: String, name: String, block: () -> String?) {
        try {
            val d = block()
            val skipped = d?.startsWith("SKIP:") == true
            val ok = d == null || !d.startsWith("FAIL:")
            check(level, area, name, ok, d?.removePrefix("FAIL:")?.removePrefix("SKIP:") ?: "ok", skipped)
        } catch (t: Throwable) {
            var r: Throwable = t
            while (r.cause != null && r.cause !== r) r = r.cause!!
            val at = r.stackTrace.firstOrNull { it.className.startsWith("com.metrolist") }
            check(level, area, name, false, "CRASH $r${at?.let { " em $it" } ?: ""}")
        }
    }

    fun fail(why: String) = "FAIL:$why"

    /** Não deu pra testar aqui (ex.: YouTube bloqueia IP de servidor). Não conta como passou nem falhou. */
    fun skip(why: String) = "SKIP:$why"

    fun budget(what: String, value: Double, max: Double, unit: String): String {
        val d = String.format(Locale.ROOT, "%s %.1f %s (limite %.0f)", what, value, unit, max)
        return if (value <= max) d else fail(d)
    }

    inline fun <T> timed(block: () -> T): Pair<T, Double> {
        val t = System.nanoTime()
        val r = block()
        return r to (System.nanoTime() - t) / 1e6
    }

    fun usedMb(): Long {
        val rt = Runtime.getRuntime()
        repeat(3) { System.gc(); Thread.sleep(30) }
        return (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
    }
}
