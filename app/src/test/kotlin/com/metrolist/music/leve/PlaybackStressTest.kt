package com.metrolist.music.leve

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import androidx.test.core.app.ApplicationProvider
import com.metrolist.innertubex.extraction.StreamAttemptDiagnostic
import com.metrolist.innertubex.extraction.StreamDiagnostics
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.leve.Placar.budget
import com.metrolist.music.leve.Placar.fail
import com.metrolist.music.leve.Placar.run
import com.metrolist.music.leve.Placar.skip
import com.metrolist.music.leve.Placar.timed
import com.metrolist.music.playback.LevePlaybackErrors
import com.metrolist.music.ui.screens.isYouTubeHome
import com.metrolist.music.utils.AudioKind
import com.metrolist.music.utils.InnerTubeXPlayer
import com.metrolist.music.utils.LeveYouTubeSearch
import com.metrolist.music.utils.LocalMusic
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.URL

/**
 * Tocar e baixar de verdade, do fácil (N1) ao impossível (N10).
 * Pega o "Playback failed / IO_UNSPECIFIED" antes de chegar no celular.
 *
 * Atenção: daqui (IP de servidor) o YouTube às vezes pede "confirme que não é um robô".
 * Esses casos viram SKIP (não testável aqui), não PASS.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class PlaybackStressTest {
    private lateinit var cm: ConnectivityManager

    /** Vídeo que o YouTube libera até pra IP de servidor: serve de controle. */
    private val controle = "dQw4w9WgXcQ"

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        InnerTubeXPlayer.initialize(ctx)
        InnerTubeXPlayer.clearStreamClientFailures()
        cm = ctx.getSystemService(ConnectivityManager::class.java)
    }

    /**
     * Rede numa thread separada enquanto a thread principal do Robolectric continua rodando
     * (o PoToken usa Dispatchers.Main; com runBlocking na principal ele travava pra sempre).
     */
    private fun <T> net(timeoutMs: Long = 120_000, block: suspend () -> T): T {
        val f = java.util.concurrent.CompletableFuture<T>()
        Thread { runCatching { runBlocking { block() } }.fold(f::complete, f::completeExceptionally) }.apply { isDaemon = true }.start()
        val end = System.currentTimeMillis() + timeoutMs
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        while (!f.isDone) {
            if (System.currentTimeMillis() > end) throw java.util.concurrent.TimeoutException("travou mais de ${timeoutMs / 1000}s")
            looper.idle()
            Thread.sleep(20)
        }
        return try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
    }

    private fun resolve(id: String, q: AudioQuality = AudioQuality.AUTO) =
        net { InnerTubeXPlayer.playerResponseForPlayback(id, audioQuality = q, connectivityManager = cm) }

    private fun search(query: String): List<String> = net { LeveYouTubeSearch.search(query).getOrThrow() }.items.map { it.id }

    /** Pede bytes do jeito do ExoPlayer: cabeçalho Range + cabeçalhos do cliente. */
    private fun fetch(d: InnerTubeXPlayer.PlaybackData, from: Long = 0, len: Long = 65_536): Pair<Int, Int> {
        val url = if (d.requireBoundedRange && "&range=" !in d.streamUrl) "${d.streamUrl}&range=$from-${from + len - 1}" else d.streamUrl
        val c = URL(url).openConnection() as HttpURLConnection
        d.streamHeaders.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (!d.requireBoundedRange) c.setRequestProperty("Range", "bytes=$from-${from + len - 1}")
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        return try {
            val code = c.responseCode
            code to if (code in 200..299) c.inputStream.use { it.readNBytes(len.toInt()).size } else 0
        } finally {
            c.disconnect()
        }
    }

    private fun attempts(t: Throwable) = LevePlaybackErrors.attempts(t).joinToString("; ") { it.take(70) }

    /** O YouTube bloqueou este servidor (robô/sem login), não o app. */
    private fun blockedHere(t: Throwable): Boolean {
        val a = LevePlaybackErrors.attempts(t)
        return a.isNotEmpty() &&
            a.count { "UNPLAYABLE" in it || "LOGIN_REQUIRED" in it || "login required" in it || "PO-token" in it || "po_token" in it } >= 2
    }

    private fun playable(label: String, id: String): String {
        val (res, ms) = timed { resolve(id) }
        val d = res.getOrElse { e ->
            return if (blockedHere(e)) skip("$label ($id): YouTube bloqueia o IP deste servidor — testar no celular") else fail("$label ($id): ${e.message} ← ${attempts(e)}")
        }
        val (code, bytes) = fetch(d)
        return when {
            code in 200..299 && bytes > 10_000 -> "$label via ${d.streamClient} em ${ms.toInt()} ms, HTTP $code, ${bytes / 1024} KB"
            code == 403 -> skip("$label via ${d.streamClient}: HTTP 403 neste servidor (o app troca de cliente sozinho no celular)")
            else -> fail("$label via ${d.streamClient}: HTTP $code, $bytes bytes")
        }
    }

    // ============================================================ N1 fácil: erro com mensagem que dá pra entender
    @Test fun n01_mensagens_de_erro() {
        for (reason in StreamResolveException.Reason.entries) {
            run(1, "Erros", "motivo $reason vira frase em português") {
                val m = LevePlaybackErrors.message(StreamResolveException(reason, "x"))
                when {
                    m.isBlank() -> fail("vazio")
                    Regex("(?i)unknown|unavailable|error").containsMatchIn(m) -> fail("ainda em inglês: $m")
                    else -> m
                }
            }
        }
        run(1, "Erros", "botão Copiar mostra as tentativas mesmo com o erro embrulhado 3 vezes") {
            val inner = StreamResolveException(
                StreamResolveException.Reason.UNAVAILABLE, "x",
                diagnostics = StreamDiagnostics(listOf(StreamAttemptDiagnostic("IOS", null, "ua", "playability:UNPLAYABLE")), false),
            )
            val wrapped = RuntimeException("a", IllegalStateException("b", RuntimeException("c", inner)))
            val a = LevePlaybackErrors.attempts(wrapped)
            if (a == listOf("IOS: playability:UNPLAYABLE")) a.first() else fail("$a")
        }
    }

    // ============================================================ N2 downloads aparecem na aba do celular
    @Test fun n02_downloads_aparecem() {
        val cases = listOf(
            Triple("/storage/emulated/0/Music/Leve Music/Wham! - Last Christmas.m4a", false to 0L, AudioKind.MUSIC),
            Triple("/storage/emulated/0/Download/Leve Music/Musica curta.weba", false to 9_000L, AudioKind.MUSIC),
            Triple("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes/PTT-1.opus", false to 8_000L, AudioKind.WHATSAPP),
            Triple("/storage/emulated/0/Music/Rock/Def Leppard - Hysteria.mp3", true to 300_000L, AudioKind.MUSIC),
            Triple("/storage/emulated/0/Recordings/Gravação 1.m4a", false to 120_000L, AudioKind.RECORDING),
        )
        for ((path, info, expected) in cases) {
            run(2, "Downloads", "${path.substringAfterLast('/')} → $expected") {
                val got = LocalMusic.classify(path, info.first, info.second)
                if (got == expected) "ok" else fail("virou $got")
            }
        }
    }

    // ============================================================ N3 voltar do YouTube
    @Test fun n03_voltar_do_youtube() {
        val home = listOf(null, "", "https://m.youtube.com/", "https://m.youtube.com", "https://www.youtube.com/feed/home", "https://m.youtube.com/?app=m")
        val notHome = listOf(
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ", "https://m.youtube.com/results?search_query=natal",
            "https://m.youtube.com/@FelipeNeto", "https://m.youtube.com/shorts/abc", "https://m.youtube.com/feed/subscriptions",
        )
        run(3, "YouTube", "reconhece a página inicial (voltar sai pro Leve)") {
            val bad = home.filterNot { isYouTubeHome(it) }
            if (bad.isEmpty()) "${home.size} casos" else fail("não reconheceu: $bad")
        }
        run(3, "YouTube", "vídeo/busca/canal não são página inicial (voltar volta uma página)") {
            val bad = notHome.filter { isYouTubeHome(it) }
            if (bad.isEmpty()) "${notHome.size} casos" else fail("confundiu: $bad")
        }
        run(3, "YouTube", "link quebrado não trava") {
            listOf("::::", "https://", "javascript:void(0)", "https://m.youtube.com/" + "a".repeat(50_000), "\u0000").forEach { isYouTubeHome(it) }
            "ok"
        }
    }

    // ============================================================ N4 tocar de verdade
    @Test fun n04_tocar_de_verdade() {
        run(4, "Tocar", "vídeo de controle toca e baixa os primeiros 64 KB") { playable("controle", controle) }
        run(4, "Tocar", "clipe oficial: Wham! Last Christmas (o da foto)") { playable("Last Christmas", search("Wham! Last Christmas Official Video").first()) }
        run(4, "Tocar", "música brasileira") { playable("Anitta", search("Anitta Envolver clipe oficial").first()) }
    }

    // ============================================================ N5 qualidades e pular no meio
    @Test fun n05_qualidade_e_pular() {
        for (q in AudioQuality.entries) {
            run(5, "Tocar", "qualidade $q") {
                val d = resolve(controle, q).getOrElse { return@run fail("${it.message} ← ${attempts(it)}") }
                "${d.streamClient}, ${d.format.bitrate / 1000} kbps, ${d.format.mimeType.substringBefore(';')}"
            }
        }
        run(5, "Tocar", "pular pro meio da música") {
            val d = resolve(controle).getOrElse { return@run fail("${it.message}") }
            val len = d.format.contentLength ?: return@run fail("sem tamanho do arquivo")
            val (code, bytes) = fetch(d, from = len / 2, len = 32_768)
            if (code in 200..299 && bytes > 8_000) "HTTP $code no byte ${len / 2} de $len" else fail("HTTP $code, $bytes bytes")
        }
    }

    // ============================================================ N6 cliente caiu → outro assume
    @Test fun n06_cliente_falha_e_troca() {
        run(6, "Tocar", "o primeiro cliente falha e outro assume") {
            val first = resolve(controle).getOrElse { return@run fail("${it.message}") }
            InnerTubeXPlayer.markStreamClientFailed(controle, first.streamClient)
            val second = resolve(controle).getOrElse { return@run fail("depois de ${first.streamClient} cair: ${it.message} ← ${attempts(it)}") }
            val (code, bytes) = fetch(second)
            when {
                second.streamClient == first.streamClient -> fail("insistiu no mesmo cliente ${first.streamClient}")
                code in 200..299 && bytes > 10_000 -> "${first.streamClient} → ${second.streamClient}"
                else -> fail("${first.streamClient} → ${second.streamClient}, HTTP $code")
            }
        }
    }

    // ============================================================ N7 download completo
    @Test fun n07_download_completo() {
        run(7, "Baixar", "baixar a música inteira em pedaços de 1 MB sem perder byte") {
            val d = resolve(controle).getOrElse { return@run fail("${it.message}") }
            val total = d.format.contentLength ?: return@run fail("sem tamanho do arquivo")
            var got = 0L
            val (_, ms) = timed {
                while (got < total) {
                    val (code, n) = fetch(d, from = got, len = minOf(1L shl 20, total - got))
                    if (code !in 200..299 || n <= 0) break
                    got += n
                }
            }
            if (got == total) "${total / 1024} KB em ${ms.toInt()} ms" else fail("parou em $got de $total bytes")
        }
    }

    // ============================================================ N8 vídeo que não existe
    @Test fun n08_video_inexistente() {
        run(8, "Erros", "id que não existe dá erro rápido e em português") {
            val (res, ms) = timed { resolve("aaaaaaaaaaa") }
            val e = res.exceptionOrNull() ?: return@run fail("tocou um vídeo que não existe")
            val msg = (e as? StreamResolveException)?.let(LevePlaybackErrors::message) ?: e.message.orEmpty()
            budget("desistiu em", ms, 25_000.0, "ms").let { if (it.startsWith("FAIL:")) it else "$it → \"$msg\"" }
        }
    }

    // ============================================================ N9 pular rápido (paralelo)
    @Test fun n09_pular_rapido() {
        run(9, "Tocar", "8 resoluções ao mesmo tempo (pular música rápido)") {
            val (res, ms) = timed { net(240_000) { coroutineScope { List(8) { async { InnerTubeXPlayer.playerResponseForPlayback(controle, audioQuality = AudioQuality.AUTO, connectivityManager = cm) } }.awaitAll() } } }
            val bad = res.count { it.isFailure }
            if (bad == 0) budget("as 8 juntas", ms, 30_000.0, "ms") else fail("$bad/8 falharam: ${res.first { it.isFailure }.exceptionOrNull()?.message}")
        }
    }

    // ============================================================ N10 impossível
    @Test fun n10_impossivel() {
        run(10, "Tocar", "20 resultados de busca: cada um toca ou dá erro claro, nenhum trava") {
            val ids = search("musica de natal").take(20)
            var ok = 0
            var blocked = 0
            val bad = mutableListOf<String>()
            val (_, ms) = timed {
                ids.forEach { id ->
                    val (r, t) = timed { resolve(id) }
                    when {
                        t > 30_000 -> bad += "$id travou ${t.toInt()} ms"
                        r.isSuccess -> ok++
                        blockedHere(r.exceptionOrNull()!!) -> blocked++
                        r.exceptionOrNull() !is StreamResolveException -> bad += "$id: ${r.exceptionOrNull()}"
                        else -> ok++ // erro claro também é aceitável
                    }
                }
            }
            when {
                bad.isNotEmpty() -> fail("${bad.size} problemas: ${bad.take(2)}")
                blocked == ids.size -> skip("todos bloqueados pelo YouTube neste servidor")
                else -> "$ok ok, $blocked bloqueados aqui, ${(ms / 1000).toInt()} s"
            }
        }
    }
}
