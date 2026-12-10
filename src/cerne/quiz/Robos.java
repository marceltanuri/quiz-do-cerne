package cerne.quiz;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Teste de carga: N alunos de mentira jogando ao mesmo tempo, um por thread virtual.
 * <pre>
 * uso: java -cp out cerne.quiz.Robos [alunos (30)] [endereço (http://localhost:8088)] [segundos (60)]
 * </pre>
 * Cada robô entra, consulta o estado a cada segundo e responde uma opção ao acaso depois de 1 a 5 s.
 */
public final class Robos {

    private static final Pattern ID = Pattern.compile("\"id\":\"([^\"]+)\"");
    private static final Pattern FASE = Pattern.compile("\"fase\":\"(\\w+)\",\"indice\":(-?\\d+)");

    public static void main(String[] args) throws Exception {
        int alunos = args.length > 0 ? Integer.parseInt(args[0]) : 30;
        String base = args.length > 1 ? args[1] : "http://localhost:8088";
        long fim = System.currentTimeMillis() + (args.length > 2 ? Long.parseLong(args[2]) : 60) * 1_000;
        HttpClient http = HttpClient.newHttpClient();
        LongAdder requisicoes = new LongAdder();
        LongAdder respostas = new LongAdder();

        // ENCONTRO 3: uma thread virtual por aluno. 30 ou 3.000, o custo é o mesmo: quase todas estão esperando.
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 1; i <= alunos; i++) {
                String nome = "robo " + i;
                executor.submit(() -> {
                    String corpo = enviar(http, "POST", base + "/api/entrar", nome, requisicoes);
                    Matcher m = ID.matcher(corpo);
                    if (!m.find()) {
                        System.out.println(nome + ": não entrou: " + corpo);
                        return null;
                    }
                    String id = m.group(1);
                    int respondida = -1;
                    while (System.currentTimeMillis() < fim) {
                        Matcher f = FASE.matcher(enviar(http, "GET", base + "/api/estado?id=" + id, null, requisicoes));
                        if (f.find() && f.group(1).equals("PERGUNTA") && Integer.parseInt(f.group(2)) != respondida) {
                            respondida = Integer.parseInt(f.group(2));
                            Thread.sleep(ThreadLocalRandom.current().nextLong(1_000, 5_000));
                            enviar(http, "POST", base + "/api/responder?id=" + id + "&opcao="
                                    + ThreadLocalRandom.current().nextInt(4), null, requisicoes);
                            respostas.increment();
                        }
                        Thread.sleep(1_000);
                    }
                    return null;
                });
            }
        }
        System.out.printf("%d robôs · %d requisições · %d respostas%n", alunos, requisicoes.sum(), respostas.sum());
    }

    private static String enviar(HttpClient http, String metodo, String url, String corpo, LongAdder contador) {
        try {
            contador.increment();
            HttpRequest r = HttpRequest.newBuilder(URI.create(url))
                    .method(metodo, corpo == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(corpo))
                    .build();
            return http.send(r, HttpResponse.BodyHandlers.ofString()).body();
        } catch (Exception e) {
            return "erro: " + e.getMessage();
        }
    }
}
