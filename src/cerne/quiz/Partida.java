package cerne.quiz;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

/**
 * O estado da partida. Dezenas de alunos chamam ao mesmo tempo (cada requisição numa thread virtual), o professor
 * clica, e um relógio encerra a pergunta sozinho. Tudo o que é compartilhado tem a proteção do seu tamanho.
 */
public final class Partida {

    public enum Tipo { AGUARDANDO, PERGUNTA, RESULTADO, FIM }

    /**
     * Uma fase do jogo. Imutável: trocar de fase é trocar o objeto inteiro de uma vez (AtomicReference), e quem
     * leu a fase antiga continua com uma fase coerente. As respostas da rodada ficam num mapa concorrente.
     */
    public record Fase(Tipo tipo, int indice, long inicioNanos, long duracaoMs,
            Map<String, Integer> respostas, AtomicIntegerArray porOpcao) {

        long restanteMs() {
            if (tipo != Tipo.PERGUNTA) {
                return 0;
            }
            long passou = (System.nanoTime() - inicioNanos) / 1_000_000;
            return Math.max(0, duracaoMs - passou);
        }
    }

    public enum Resultado { ACEITA, JA_RESPONDEU, FORA_DO_TEMPO, JOGADOR_DESCONHECIDO, OPCAO_INVALIDA }

    private final List<Pergunta> perguntas;
    private final long duracaoMs;

    // ENCONTRO 2: dois mapas concorrentes. Um por id (quem é você?), outro por nome (o nome já existe?).
    private final Map<String, Jogador> porId = new ConcurrentHashMap<>();
    private final Map<String, Jogador> porNome = new ConcurrentHashMap<>();

    // ENCONTRO 3 / DESAFIO 3: o limite mora na frente do recurso. Aqui o recurso é a sala: N vagas.
    private final Semaphore vagas;
    private final int maximoDeJogadores;

    // A fase atual. ENCONTRO 2: compareAndSet resolve "verificar e depois agir" sem trava.
    private final AtomicReference<Fase> fase;

    // ENCONTRO 3: o relógio é um pool de UMA thread que agenda o fim de cada pergunta.
    private final ScheduledExecutorService relogio =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("relogio").daemon().factory());

    private final AtomicInteger rodada = new AtomicInteger();   // conta as rodadas para o relógio não encerrar a pergunta errada

    public Partida(List<Pergunta> perguntas, long duracaoMs, int maximoDeJogadores) {
        this.perguntas = perguntas;
        this.duracaoMs = duracaoMs;
        this.vagas = new Semaphore(maximoDeJogadores);
        this.maximoDeJogadores = maximoDeJogadores;
        this.fase = new AtomicReference<>(aguardando());
    }

    private static Fase aguardando() {
        return new Fase(Tipo.AGUARDANDO, -1, 0, 0, Map.of(), new AtomicIntegerArray(4));
    }

    // ------------------------------------------------------------------------------------------- alunos

    /** Entra na sala. Devolve o jogador, ou null se o nome já está em uso. Lança IllegalStateException se lotou. */
    public Jogador entrar(String nome) {
        String chave = nome.toLowerCase(Locale.ROOT);
        if (porNome.containsKey(chave)) {
            return null;                                   // atalho: só evita gastar uma vaga à toa
        }
        if (!vagas.tryAcquire()) {                         // não espera: sala cheia responde na hora
            throw new IllegalStateException("sala cheia");
        }
        Jogador novo = new Jogador(UUID.randomUUID().toString(), nome);
        // ENCONTRO 2: putIfAbsent é verificar-e-inserir numa operação só. Dois alunos com o mesmo nome ao
        // mesmo tempo: um ganha, o outro recebe o jogador que já estava lá.
        Jogador existente = porNome.putIfAbsent(chave, novo);
        if (existente != null) {
            vagas.release();                               // devolve a vaga que não foi usada
            return null;
        }
        porId.put(novo.id(), novo);
        return novo;
    }

    public Jogador jogador(String id) {
        Jogador j = id == null ? null : porId.get(id);
        if (j != null) {
            j.visto();
        }
        return j;
    }

    /**
     * Antes de começar, libera a vaga de quem fechou a página (sem aparecer há mais de {@code millis}).
     * Depois que o jogo começa, ninguém sai: a pontuação fica no placar.
     */
    public int removerInativos(long millis) {
        if (fase.get().tipo() != Tipo.AGUARDANDO) {
            return 0;
        }
        int removidos = 0;
        for (Jogador j : porId.values()) {
            // remove(chave, valor): só quem de fato tirou o jogador do mapa devolve a vaga, uma vez só.
            if (j.inativoHaMaisDe(millis) && porId.remove(j.id(), j)) {
                porNome.remove(j.nome().toLowerCase(Locale.ROOT), j);
                vagas.release();
                removidos++;
            }
        }
        return removidos;
    }

    public Resultado responder(String idDoJogador, int opcao) {
        Jogador jogador = jogador(idDoJogador);
        if (jogador == null) {
            return Resultado.JOGADOR_DESCONHECIDO;
        }
        if (opcao < 0 || opcao > 3) {
            return Resultado.OPCAO_INVALIDA;
        }
        Fase atual = fase.get();
        long restante = atual.restanteMs();
        if (atual.tipo() != Tipo.PERGUNTA || restante <= 0) {
            return Resultado.FORA_DO_TEMPO;
        }
        // ENCONTRO 2: só a PRIMEIRA resposta vale, mesmo com dois cliques chegando juntos em threads diferentes.
        if (atual.respostas().putIfAbsent(jogador.id(), opcao) != null) {
            return Resultado.JA_RESPONDEU;
        }
        atual.porOpcao().incrementAndGet(opcao);
        Pergunta p = perguntas.get(atual.indice());
        // Acerto vale de 500 a 1.000: quanto mais rápido, mais pontos.
        jogador.pontuar(opcao == p.correta() ? 500 + (int) (500 * restante / atual.duracaoMs()) : 0);

        if (atual.respostas().size() >= porId.size()) {
            encerrarPergunta(atual);                       // todo mundo respondeu: não precisa esperar o relógio
        }
        return Resultado.ACEITA;
    }

    // ------------------------------------------------------------------------------------------- professor

    /** Próximo passo: da sala de espera ou do resultado para a próxima pergunta; depois da última, para o fim. */
    public void avancar() {
        Fase atual = fase.get();
        if (atual.tipo() == Tipo.PERGUNTA || atual.tipo() == Tipo.FIM) {
            return;
        }
        int proxima = atual.indice() + 1;
        Fase nova = proxima >= perguntas.size()
                ? new Fase(Tipo.FIM, atual.indice(), 0, 0, Map.of(), new AtomicIntegerArray(4))
                : new Fase(Tipo.PERGUNTA, proxima, System.nanoTime(), duracaoMs,
                        new ConcurrentHashMap<>(), new AtomicIntegerArray(4));
        // Dois cliques do professor ao mesmo tempo: só um compareAndSet ganha; o outro não faz nada.
        if (!fase.compareAndSet(atual, nova)) {
            return;
        }
        if (nova.tipo() == Tipo.PERGUNTA) {
            porId.values().forEach(Jogador::zerarUltima);
            int estaRodada = rodada.incrementAndGet();
            relogio.schedule(() -> {
                if (rodada.get() == estaRodada) {
                    encerrarPergunta(nova);
                }
            }, duracaoMs, TimeUnit.MILLISECONDS);
        }
    }

    /** Professor encerra a pergunta antes do tempo. */
    public void encerrarAgora() {
        Fase atual = fase.get();
        if (atual.tipo() == Tipo.PERGUNTA) {
            encerrarPergunta(atual);
        }
    }

    /**
     * Três caminhos chegam aqui quase ao mesmo tempo: o relógio, a última resposta e o professor.
     * O compareAndSet garante que a pergunta é encerrada UMA vez só.
     */
    private void encerrarPergunta(Fase pergunta) {
        Fase resultado = new Fase(Tipo.RESULTADO, pergunta.indice(), 0, 0, pergunta.respostas(), pergunta.porOpcao());
        fase.compareAndSet(pergunta, resultado);
    }

    public void reiniciar() {
        rodada.incrementAndGet();
        porId.values().forEach(Jogador::reiniciar);
        fase.set(aguardando());
    }

    public void desligar() {
        relogio.shutdownNow();
    }

    // ------------------------------------------------------------------------------------------- leitura

    public Fase fase() { return fase.get(); }
    public List<Pergunta> perguntas() { return perguntas; }
    public int quantidadeDeJogadores() { return porId.size(); }
    public int maximoDeJogadores() { return maximoDeJogadores; }

    /** Placar: uma cópia ordenada. Quem lê não segura trava nenhuma; quem soma pontos não espera o placar. */
    public List<Jogador> placar() {
        return porId.values().stream()
                .sorted(Comparator.comparingInt(Jogador::pontos).reversed().thenComparing(Jogador::nome))
                .toList();
    }
}
