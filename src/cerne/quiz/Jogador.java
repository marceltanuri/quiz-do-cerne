package cerne.quiz;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Um aluno na partida. O nome e o id nunca mudam (final). Os pontos mudam, e podem mudar ao mesmo tempo em que
 * outra thread lê o placar: por isso são atômicos.
 */
public final class Jogador {

    private final String id;
    private final String nome;

    // ENCONTRO 2: pontos = AtomicInteger, porque além de somar a gente LÊ o valor toda hora (placar).
    private final AtomicInteger pontos = new AtomicInteger();
    // ENCONTRO 2: acertos = LongAdder: muitas somas, leitura só no placar. (AtomicInteger também serviria.)
    private final LongAdder acertos = new LongAdder();
    // ENCONTRO 2: volatile basta: uma thread escreve (a do aluno), as outras só leem; não há operação composta.
    private volatile int pontosDaUltima;

    Jogador(String id, String nome) {
        this.id = id;
        this.nome = nome;
    }

    void pontuar(int ganho) {
        pontos.addAndGet(ganho);
        pontosDaUltima = ganho;
        if (ganho > 0) {
            acertos.increment();
        }
    }

    void zerarUltima() {
        pontosDaUltima = 0;
    }

    void reiniciar() {
        pontos.set(0);
        acertos.reset();
        pontosDaUltima = 0;
    }

    public String id() { return id; }
    public String nome() { return nome; }
    public int pontos() { return pontos.get(); }
    public long acertos() { return acertos.sum(); }
    public int pontosDaUltima() { return pontosDaUltima; }
}
