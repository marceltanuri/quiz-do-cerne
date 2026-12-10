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
    // Última vez que o aluno apareceu (consultou o estado ou respondeu). Mesma regra: volatile basta.
    private volatile long vistoEmNanos = System.nanoTime();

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

    void visto() {
        vistoEmNanos = System.nanoTime();
    }

    boolean inativoHaMaisDe(long millis) {
        return System.nanoTime() - vistoEmNanos > millis * 1_000_000;
    }

    public String id() { return id; }
    public String nome() { return nome; }
    public int pontos() { return pontos.get(); }
    public long acertos() { return acertos.sum(); }
    public int pontosDaUltima() { return pontosDaUltima; }
}
