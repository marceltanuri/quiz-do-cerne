# Quiz do Cerne: compila com o JDK 21 e roda só com o JRE 21, como usuário sem privilégios.
FROM eclipse-temurin:21-jdk AS compilacao
WORKDIR /fonte
COPY src ./src
RUN javac -d /out $(find src -name '*.java')

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home --shell /usr/sbin/nologin quiz
WORKDIR /app
COPY --from=compilacao /out ./out
COPY web ./web
USER 10001
ENV HOST=0.0.0.0 PORTA=8088
EXPOSE 8088
# memória da JVM limitada ao contêiner; sem arquivo de dump em disco (o disco é só leitura)
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:-UsePerfData", "-cp", "out", "cerne.quiz.QuizDoCerne"]
