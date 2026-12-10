# Quiz do Cerne

Jogo de perguntas e respostas sobre concorrência em Java, feito **só com o JDK 21**, sem framework: servidor HTTP do próprio Java, threads virtuais, estado protegido com as ferramentas de `java.util.concurrent`. Serve também como exemplo: o código mostra, com comentários `// ENCONTRO N`, onde cada ideia do curso foi aplicada.

## Como funciona

- O professor sobe o jogo e projeta a página do professor.
- Cada aluno abre o endereço, escreve o nome e espera.
- O professor avança: cada pergunta tem tempo (padrão 20 s). Acerto vale de 500 a 1.000 pontos: quanto mais rápido, mais pontos. Só a primeira resposta vale.
- Depois de cada pergunta aparecem a resposta certa, a explicação e o placar; no fim, os vencedores.

## Subir (Docker + túnel do Cloudflare)

Requisitos: Docker com Compose e `cloudflared`.

```sh
./subir.sh
```

O script sobe o contêiner, mostra a **chave do professor** e abre um túnel rápido do Cloudflare. Procure no log o endereço `https://....trycloudflare.com`:

- alunos: `https://<endereço>/`
- professor (projetar): `https://<endereço>/professor#<chave>`

Ctrl+C fecha o túnel; `docker compose down` para o jogo. O endereço muda a cada túnel.

Sem Docker, com o JDK 21:

```sh
javac -d out $(find src -name '*.java')
java -cp out cerne.quiz.QuizDoCerne
```

## Configuração (variáveis de ambiente)

| Variável | Padrão | O que faz |
|---|---|---|
| `PORTA` | 8088 | Porta HTTP |
| `HOST` | 127.0.0.1 (0.0.0.0 no Docker) | Endereço em que o servidor escuta |
| `SEGUNDOS` | 20 | Tempo de cada pergunta |
| `MAXIMO` | 50 | Jogadores simultâneos na sala (`Semaphore`); antes de começar, quem some por 45 s devolve a vaga |
| `CHAVE` | aleatória | Chave do professor |
| `PAISES` | BR | Países aceitos (cabeçalho `CF-IPCountry` do Cloudflare), separados por vírgula |
| `PAIS_DESCONHECIDO` | bloquear | `permitir` deixa entrar quem chega pelo túnel sem país identificado |
| `LIMITE_POR_SEGUNDO` | 60 | Requisições por segundo por IP (rajada: o dobro) |

## Segurança

- **Só pelo túnel:** a porta fica em `127.0.0.1` da máquina do professor; de fora, só pelo Cloudflare.
- **País:** quem chega pelo túnel com país diferente de `PAISES` (ou sem país) recebe 403.
- **Limite por IP:** um balde de fichas por IP (`CF-Connecting-IP`). Geral folgado, porque uma turma inteira pode sair pelo mesmo IP da empresa; para entrar no jogo, 40 de uma vez e depois 1 por segundo.
- **Máximo de jogadores:** `MAXIMO` (padrão 50) vagas; a 51ª pessoa recebe "sala cheia".
- **Professor:** ações exigem a chave no cabeçalho `X-Chave`.
- **Entrada:** nome limpo (letras, números, espaço, ponto, hífen; até 20), corpo limitado a 2 KB, texto exibido sempre como texto (nunca como HTML), cabeçalhos `Content-Security-Policy`, `nosniff`, `no-store`.
- **Contêiner:** usuário sem privilégios, disco só leitura, nenhuma capacidade do kernel, `no-new-privileges`, limites de memória, CPU e processos.

## Onde está o que aprendemos

| Arquivo | O quê | Encontro |
|---|---|---|
| `QuizDoCerne.java` | `HttpServer` com `newVirtualThreadPerTaskExecutor`: uma thread virtual por requisição | 3 |
| `QuizDoCerne.java` | `LongAdder` para contar requisições; gancho de desligamento que fecha os executores | 2, 3 |
| `Partida.java` | `AtomicReference<Fase>` + `compareAndSet`: relógio, última resposta e professor encerram a pergunta uma vez só | 2 |
| `Partida.java` | `putIfAbsent`: só a primeira resposta vale; nome repetido recusado | 2 |
| `Partida.java` | `Semaphore` com `tryAcquire`: vagas na sala (máximo de jogadores simultâneos), o limite na frente do recurso; `remove(chave, valor)` devolve a vaga uma vez só | 3 (desafio 3) |
| `Partida.java` | `ScheduledExecutorService`: o relógio que encerra a pergunta | 3 |
| `Partida.java` | `AtomicIntegerArray`: contagem por opção | 2 |
| `Jogador.java` | `AtomicInteger` (pontos), `LongAdder` (acertos), `volatile` (última pontuação) | 2 |
| `Pergunta.java` | `record` imutável: lido por todas as threads sem trava | 2 |
| `Porteiro.java` | `ConcurrentHashMap.compute`: limite por IP atômico, sem trava global | 2 |
| `Robos.java` | Teste de carga: N alunos simulados, um por thread virtual | 3 |

Teste de carga local: `java -cp out cerne.quiz.Robos 30 http://localhost:8088 60`.
