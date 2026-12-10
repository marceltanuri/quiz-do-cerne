package cerne.quiz;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.sun.net.httpserver.HttpExchange;

/**
 * Segurança na porta: país de origem e limite de requisições por IP.
 * <p>
 * O servidor só escuta em 127.0.0.1; de fora, tudo chega pelo túnel do Cloudflare, que acrescenta dois
 * cabeçalhos: CF-Connecting-IP (o IP real do aluno) e CF-IPCountry (o país, código de duas letras).
 */
final class Porteiro {

    /** Limite de um IP: um balde de fichas que se enche sozinho. Cada requisição gasta uma ficha. */
    record Balde(double fichas, long ultimoNanos) {
    }

    record Limite(double porSegundo, double rajada) {
    }

    private final Set<String> paises;
    private final boolean bloquearPaisDesconhecido;

    // ENCONTRO 2: um mapa concorrente de IP → balde. Muitas threads virtuais, cada uma de um aluno, mexem nele.
    private final Map<String, Balde> geral = new ConcurrentHashMap<>();
    private final Map<String, Balde> entradas = new ConcurrentHashMap<>();
    private final Limite limiteGeral;
    private final Limite limiteDeEntrada;

    Porteiro(Set<String> paises, boolean bloquearPaisDesconhecido, Limite limiteGeral, Limite limiteDeEntrada) {
        this.paises = paises;
        this.bloquearPaisDesconhecido = bloquearPaisDesconhecido;
        this.limiteGeral = limiteGeral;
        this.limiteDeEntrada = limiteDeEntrada;
    }

    /** IP de quem chamou: o do aluno (pelo túnel) ou o local. */
    static String ip(HttpExchange troca) {
        String doTunel = troca.getRequestHeaders().getFirst("CF-Connecting-IP");
        return doTunel != null ? doTunel : troca.getRemoteAddress().getAddress().getHostAddress();
    }

    static boolean veioPeloTunel(HttpExchange troca) {
        return troca.getRequestHeaders().getFirst("CF-Connecting-IP") != null;
    }

    /** null = pode entrar; senão, o motivo da recusa. */
    String paisRecusado(HttpExchange troca) {
        if (!veioPeloTunel(troca)) {
            return null;                                   // acesso local (a máquina do professor)
        }
        String pais = troca.getRequestHeaders().getFirst("CF-IPCountry");
        if (pais == null || pais.isBlank() || pais.equals("XX")) {
            return bloquearPaisDesconhecido ? "país desconhecido" : null;
        }
        return paises.contains(pais.toUpperCase()) ? null : "país " + pais;
    }

    boolean podeRequisitar(String ip) {
        return gastar(geral, ip, limiteGeral);
    }

    boolean podeEntrar(String ip) {
        return gastar(entradas, ip, limiteDeEntrada);
    }

    /**
     * ENCONTRO 2: compute roda o cálculo do balde de forma atômica PARA ESTE IP: ler as fichas, repor pelo tempo
     * passado, gastar uma e gravar, sem outra thread entrar no meio. IPs diferentes não disputam entre si.
     */
    private static boolean gastar(Map<String, Balde> baldes, String ip, Limite limite) {
        boolean[] permitido = new boolean[1];
        baldes.compute(ip, (chave, balde) -> {
            long agora = System.nanoTime();
            double fichas = balde == null ? limite.rajada()
                    : Math.min(limite.rajada(), balde.fichas() + (agora - balde.ultimoNanos()) / 1e9 * limite.porSegundo());
            permitido[0] = fichas >= 1;
            return new Balde(permitido[0] ? fichas - 1 : fichas, agora);
        });
        return permitido[0];
    }

    /** Esquece IPs parados há mais de um minuto (chamado pelo relógio). */
    void limpar() {
        long limite = System.nanoTime() - 60_000_000_000L;
        geral.values().removeIf(b -> b.ultimoNanos() < limite);
        entradas.values().removeIf(b -> b.ultimoNanos() < limite);
    }
}
