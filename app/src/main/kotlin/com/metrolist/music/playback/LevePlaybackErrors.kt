/**
 * Leve Music — mensagens de erro de reprodução que dizem o motivo de verdade.
 */

package com.metrolist.music.playback

import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.StreamResolveException.Reason

object LevePlaybackErrors {
    fun message(e: StreamResolveException): String =
        when (e.reason) {
            Reason.UNAVAILABLE -> "O YouTube diz que esse vídeo está indisponível. Tente outra versão da música."
            Reason.AGE_RESTRICTED -> "Esse vídeo tem restrição de idade no YouTube."
            Reason.EXPLICIT_UNSUPPORTED -> "Essa versão explícita não está liberada aqui."
            Reason.NETWORK -> "Não deu pra falar com o YouTube. Confira a internet."
            else -> "O YouTube não liberou o áudio agora. Toque em tentar de novo."
        }

    /** Uma linha por tentativa ("cliente: motivo"), pro relatório do botão Copiar. */
    fun attempts(error: Throwable): List<String> =
        generateSequence(error) { it.cause }
            .take(8)
            .filterIsInstance<StreamResolveException>()
            .flatMap { it.diagnostics?.attempts.orEmpty() }
            .map { "${it.clientName}: ${it.outcome}" }
            .distinct()
            .take(40)
            .toList()
}
