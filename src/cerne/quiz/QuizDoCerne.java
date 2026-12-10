package cerne.quiz;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.LongAdder;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Quiz do Cerne: um jogo de perguntas e respostas feito só com o JDK 21, sem framework.
 * <pre>
 * uso: java -cp out cerne.quiz.QuizDoCerne
 * variáveis: HOST (127.0.0.1; no Docker 0.0.0.0) · PORTA (8088) · SEGUNDOS por pergunta (20) · MAXIMO de jogadores (50) · PAISES (BR)
 *            PAIS_DESCONHECIDO (bloquear | permitir) · LIMITE_POR_SEGUNDO (60) · CHAVE do professor (aleatória)
 * </pre>
 */
public final class QuizDoCerne {

    private static final int CORPO_MAXIMO = 2_048;

    private final Partida partida;
    private final Porteiro porteiro;
    private final String chave;
    private final Path web;

    // ENCONTRO 2: LongAdder para contar requisições: muitas somas, leitura só no painel do professor.
    private final LongAdder requisicoes = new LongAdder();
    private final LongAdder recusadas = new LongAdder();

    QuizDoCerne(Partida partida, Porteiro porteiro, String chave, Path web) {
        this.partida = partida;
        this.porteiro = porteiro;
        this.chave = chave;
        this.web = web;
    }

    public static void main(String[] args) throws IOException {
        int porta = inteiro("PORTA", 8088);
        long duracaoMs = inteiro("SEGUNDOS", 20) * 1_000L;
        String chave = System.getenv().getOrDefault("CHAVE", HexFormat.of().formatHex(new SecureRandom().generateSeed(6)));
        Set<String> paises = Set.of(System.getenv().getOrDefault("PAISES", "BR").toUpperCase().split(","));
        boolean bloquearDesconhecido = !"permitir".equalsIgnoreCase(System.getenv("PAIS_DESCONHECIDO"));
        double porSegundo = inteiro("LIMITE_POR_SEGUNDO", 60);

        Partida partida = new Partida(Perguntas.todas(), duracaoMs, inteiro("MAXIMO", 50));
        Porteiro porteiro = new Porteiro(paises, bloquearDesconhecido,
                new Porteiro.Limite(porSegundo, porSegundo * 2),     // geral: folgado (a turma pode sair por um IP só)
                new Porteiro.Limite(1, 40));                          // entrar: 40 de uma vez, depois 1 por segundo
        QuizDoCerne quiz = new QuizDoCerne(partida, porteiro, chave, Path.of("web"));

        // ENCONTRO 3: o servidor HTTP do próprio JDK atende cada requisição numa thread virtual nova.
        // Um aluno esperando a resposta da rede não ocupa uma thread do sistema.
        HttpServer servidor = HttpServer.create(new InetSocketAddress(System.getenv().getOrDefault("HOST", "127.0.0.1"), porta), 0);
        ExecutorService atendimento = Executors.newVirtualThreadPerTaskExecutor();
        servidor.setExecutor(atendimento);
        servidor.createContext("/", quiz::atender);

        // ENCONTRO 3: um pool de uma thread para a faxina periódica do porteiro.
        ScheduledExecutorService faxina = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("faxina").daemon().factory());
        faxina.scheduleAtFixedRate(porteiro::limpar, 1, 1, TimeUnit.MINUTES);
        // Na sala de espera, quem sumiu há mais de 45 s devolve a vaga.
        faxina.scheduleAtFixedRate(() -> partida.removerInativos(45_000), 15, 15, TimeUnit.SECONDS);

        // ENCONTRO 3: pool que ninguém fecha deixa thread viva. Ctrl+C fecha tudo na ordem.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            servidor.stop(1);
            atendimento.close();
            faxina.shutdownNow();
            partida.desligar();
        }));

        servidor.start();
        System.out.printf("Quiz do Cerne em http://localhost:%d  (%d perguntas, %d s cada, até %d jogadores, países %s%s)%n",
                porta, partida.perguntas().size(), duracaoMs / 1000, partida.maximoDeJogadores(), paises, bloquearDesconhecido ? "" : " + desconhecido");
        System.out.printf("Professor: http://localhost:%d/professor#%s%n", porta, chave);
    }

    // ------------------------------------------------------------------------------------------- rotas

    private void atender(HttpExchange troca) throws IOException {
        try (troca) {
            requisicoes.increment();
            String ip = Porteiro.ip(troca);
            String recusa = porteiro.paisRecusado(troca);
            if (recusa != null) {
                recusadas.increment();
                texto(troca, 403, "Acesso só do Brasil.");
                return;
            }
            if (!porteiro.podeRequisitar(ip)) {
                recusadas.increment();
                texto(troca, 429, "Muitas requisições. Espere um pouco.");
                return;
            }
            String metodo = troca.getRequestMethod();
            String caminho = troca.getRequestURI().getPath();
            Map<String, String> q = consulta(troca);

            switch (metodo + " " + caminho) {
                case "GET /" -> arquivo(troca, "jogo.html");
                case "GET /saude" -> saude(troca, "Quiz do Cerne");
                case "GET /professor" -> arquivo(troca, "professor.html");
                case "POST /api/entrar" -> entrar(troca, ip);
                case "GET /api/estado" -> json(troca, 200, estado(partida.jogador(q.get("id")), false));
                case "POST /api/responder" -> responder(troca, q);
                default -> {
                    if (caminho.startsWith("/api/professor/")) {
                        professor(troca, caminho.substring("/api/professor/".length()), q);
                    } else {
                        texto(troca, 404, "Não encontrado.");
                    }
                }
            }
        } catch (RuntimeException e) {
            // A exceção não pode sumir em silêncio (lição do get() no encontro 3): registra e responde 500.
            System.err.println("erro ao atender: " + e);
        }
    }

    private void entrar(HttpExchange troca, String ip) throws IOException {
        if (!porteiro.podeEntrar(ip)) {
            texto(troca, 429, "Muitas entradas deste endereço. Espere um pouco.");
            return;
        }
        String nome = limpar(corpo(troca));
        if (nome.length() < 2) {
            texto(troca, 400, "Escreva um nome com pelo menos 2 letras.");
            return;
        }
        try {
            Jogador jogador = partida.entrar(nome);
            if (jogador == null) {
                texto(troca, 409, "Esse nome já está no jogo. Escolha outro.");
                return;
            }
            json(troca, 200, "{\"id\":" + j(jogador.id()) + ",\"nome\":" + j(jogador.nome()) + "}");
        } catch (IllegalStateException cheia) {
            texto(troca, 503, "A sala está cheia (" + partida.maximoDeJogadores() + " jogadores).");
        }
    }

    private void responder(HttpExchange troca, Map<String, String> q) throws IOException {
        int opcao;
        try {
            opcao = Integer.parseInt(q.getOrDefault("opcao", "-1"));
        } catch (NumberFormatException e) {
            opcao = -1;
        }
        Partida.Resultado r = partida.responder(q.get("id"), opcao);
        json(troca, r == Partida.Resultado.ACEITA ? 200 : 409, "{\"resultado\":" + j(r.name()) + "}");
    }

    private void professor(HttpExchange troca, String acao, Map<String, String> q) throws IOException {
        if (!chave.equals(troca.getRequestHeaders().getFirst("X-Chave"))) {
            recusadas.increment();
            texto(troca, 403, "Chave do professor inválida.");
            return;
        }
        switch (acao) {
            case "avancar" -> partida.avancar();
            case "encerrar" -> partida.encerrarAgora();
            case "reiniciar" -> partida.reiniciar();
            case "estado" -> { }
            default -> {
                texto(troca, 404, "Ação desconhecida.");
                return;
            }
        }
        json(troca, 200, estado(null, true));
    }

    // ------------------------------------------------------------------------------------------- estado em JSON

    private String estado(Jogador eu, boolean professor) {
        Partida.Fase f = partida.fase();       // uma leitura só: a fase inteira é coerente
        List<Pergunta> ps = partida.perguntas();
        StringBuilder s = new StringBuilder("{");
        s.append("\"fase\":").append(j(f.tipo().name()));
        s.append(",\"indice\":").append(f.indice()).append(",\"total\":").append(ps.size());
        s.append(",\"jogadores\":").append(partida.quantidadeDeJogadores());
        s.append(",\"maximo\":").append(partida.maximoDeJogadores());
        s.append(",\"respondidos\":").append(f.respostas().size());
        s.append(",\"restanteMs\":").append(f.restanteMs()).append(",\"duracaoMs\":").append(f.duracaoMs());
        boolean mostrarPergunta = f.tipo() == Partida.Tipo.PERGUNTA || f.tipo() == Partida.Tipo.RESULTADO;
        if (mostrarPergunta) {
            Pergunta p = ps.get(f.indice());
            s.append(",\"enunciado\":").append(j(p.enunciado()));
            s.append(",\"opcoes\":[");
            for (int i = 0; i < p.opcoes().size(); i++) {
                s.append(i == 0 ? "" : ",").append(j(p.opcoes().get(i)));
            }
            s.append("]");
            if (f.tipo() == Partida.Tipo.RESULTADO || professor) {
                s.append(",\"correta\":").append(p.correta()).append(",\"explicacao\":").append(j(p.explicacao()));
                s.append(",\"porOpcao\":").append(lista(f.porOpcao()));
            }
        }
        if (eu != null) {
            Integer minha = f.respostas().get(eu.id());
            s.append(",\"eu\":{\"nome\":").append(j(eu.nome())).append(",\"pontos\":").append(eu.pontos())
             .append(",\"ultima\":").append(eu.pontosDaUltima()).append(",\"resposta\":").append(minha == null ? -1 : minha)
             .append(",\"posicao\":").append(posicao(eu)).append("}");
        }
        if (f.tipo() == Partida.Tipo.RESULTADO || f.tipo() == Partida.Tipo.FIM || professor) {
            List<Jogador> placar = partida.placar();
            int n = professor ? placar.size() : Math.min(10, placar.size());
            s.append(",\"placar\":[");
            for (int i = 0; i < n; i++) {
                Jogador x = placar.get(i);
                s.append(i == 0 ? "" : ",").append("{\"nome\":").append(j(x.nome())).append(",\"pontos\":")
                 .append(x.pontos()).append(",\"acertos\":").append(x.acertos()).append("}");
            }
            s.append("]");
        }
        if (professor) {
            s.append(",\"requisicoes\":").append(requisicoes.sum()).append(",\"recusadas\":").append(recusadas.sum());
        }
        return s.append("}").toString();
    }

    private int posicao(Jogador eu) {
        List<Jogador> placar = partida.placar();
        return placar.indexOf(eu) + 1;
    }

    // ------------------------------------------------------------------------------------------- utilidades

    private void arquivo(HttpExchange troca, String nome) throws IOException {
        byte[] bytes = Files.readAllBytes(web.resolve(nome));
        troca.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data:");
        enviar(troca, 200, "text/html; charset=utf-8", bytes);
    }

    private static void json(HttpExchange troca, int status, String corpo) throws IOException {
        enviar(troca, status, "application/json; charset=utf-8", corpo.getBytes(StandardCharsets.UTF_8));
    }

    /** Teste de rede: o aluno chama /saude e vê se chega até aqui (e com que país o Cloudflare o identificou). */
    private static void saude(HttpExchange troca, String nome) throws IOException {
        String pais = troca.getRequestHeaders().getFirst("CF-IPCountry");
        String hora = java.time.LocalTime.now(java.time.ZoneId.of("America/Sao_Paulo")).withNano(0).toString();
        String ip = Porteiro.ip(troca).replaceAll("[.:][0-9a-fA-F]+$", ".x");
        System.out.printf("saude %s %s %s%n", hora, pais == null ? "local" : pais, ip);
        texto(troca, 200, "ok · " + nome + " responde · país " + (pais == null ? "local" : pais) + " · " + hora + "\n");
    }

    private static void texto(HttpExchange troca, int status, String corpo) throws IOException {
        enviar(troca, status, "text/plain; charset=utf-8", corpo.getBytes(StandardCharsets.UTF_8));
    }

    private static void enviar(HttpExchange troca, int status, String tipo, byte[] bytes) throws IOException {
        troca.getResponseHeaders().set("Content-Type", tipo);
        troca.getResponseHeaders().set("Cache-Control", "no-store");
        troca.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        troca.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        troca.sendResponseHeaders(status, bytes.length);
        try (OutputStream saida = troca.getResponseBody()) {
            saida.write(bytes);
        }
    }

    /** Lê o corpo com limite de tamanho: ninguém manda megabytes para o servidor. */
    private static String corpo(HttpExchange troca) throws IOException {
        try (InputStream entrada = troca.getRequestBody()) {
            byte[] bytes = entrada.readNBytes(CORPO_MAXIMO);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /** Nome do aluno: só letras, números, espaço, ponto e hífen; no máximo 20 caracteres. */
    private static String limpar(String nome) {
        String s = nome.replaceAll("[^\\p{L}\\p{N} .\\-]", "").replaceAll("\\s+", " ").strip();
        return s.length() > 20 ? s.substring(0, 20).strip() : s;
    }

    private static Map<String, String> consulta(HttpExchange troca) {
        Map<String, String> q = new HashMap<>();   // local a esta requisição: uma thread só, HashMap basta
        String bruta = troca.getRequestURI().getRawQuery();
        if (bruta == null) {
            return q;
        }
        for (String par : bruta.split("&")) {
            int igual = par.indexOf('=');
            if (igual > 0) {
                q.put(URLDecoder.decode(par.substring(0, igual), StandardCharsets.UTF_8),
                        URLDecoder.decode(par.substring(igual + 1), StandardCharsets.UTF_8));
            }
        }
        return q;
    }

    private static String lista(AtomicIntegerArray a) {
        StringBuilder s = new StringBuilder("[");
        for (int i = 0; i < a.length(); i++) {
            s.append(i == 0 ? "" : ",").append(a.get(i));
        }
        return s.append("]").toString();
    }

    /** Texto como string JSON, com escape. */
    private static String j(String t) {
        StringBuilder s = new StringBuilder("\"");
        for (char c : t.toCharArray()) {
            switch (c) {
                case '"' -> s.append("\\\"");
                case '\\' -> s.append("\\\\");
                case '\n' -> s.append("\\n");
                case '<' -> s.append("\\u003c");
                default -> {
                    if (c < 0x20) {
                        s.append(String.format("\\u%04x", (int) c));
                    } else {
                        s.append(c);
                    }
                }
            }
        }
        return s.append('"').toString();
    }

    private static int inteiro(String variavel, int padrao) {
        String v = System.getenv(variavel);
        return v == null || v.isBlank() ? padrao : Integer.parseInt(v.strip());
    }
}
