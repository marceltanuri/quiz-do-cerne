package cerne.quiz;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Uma pergunta do jogo. Imutável (record): pode ser lida por qualquer número de threads sem proteção nenhuma.
 * ENCONTRO 2: dado que ninguém altera não precisa de trava.
 */
public record Pergunta(String enunciado, List<String> opcoes, int correta, String explicacao) {

    /** Monta a pergunta com a resposta certa primeiro e embaralha as opções (sempre do mesmo jeito para a mesma semente). */
    static Pergunta embaralhada(long semente, String enunciado, String explicacao, String certa, String... erradas) {
        List<String> opcoes = new ArrayList<>();
        opcoes.add(certa);
        opcoes.addAll(List.of(erradas));
        Collections.shuffle(opcoes, new Random(semente));
        return new Pergunta(enunciado, List.copyOf(opcoes), opcoes.indexOf(certa), explicacao);
    }
}
