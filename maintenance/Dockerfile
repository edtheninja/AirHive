# Build from a private, minimal context with the verified binary as app.jar.
FROM eclipse-temurin:26-jdk AS compiler
WORKDIR /build
COPY app.jar RedisPreflight.java compile-preflight.sh ./
RUN bash compile-preflight.sh /build/app.jar /build/preflight
FROM eclipse-temurin:26-jre AS java
FROM postgres:18-bookworm
COPY --from=java /opt/java/openjdk /opt/java/openjdk
ENV JAVA_HOME=/opt/java/openjdk PATH="/opt/java/openjdk/bin:/opt/venv/bin:${PATH}" PYTHONDONTWRITEBYTECODE=1
RUN apt-get update && apt-get install -y --no-install-recommends python3-venv redis-server ca-certificates curl \
    && rm -rf /var/lib/apt/lists/* && python3 -m venv /opt/venv
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir --only-binary=:all: -r requirements.txt
COPY --from=compiler /build/preflight ./preflight
COPY app.jar runner.py database.py entrypoint.sh ./
RUN echo '09b4151b59a4cc1de41a64e5df89ccb297ec5072c2c46e0e7243606ecac22271  app.jar' | sha256sum -c - && chmod 444 app.jar runner.py database.py && chmod 555 entrypoint.sh
USER postgres
EXPOSE 8080
ENTRYPOINT ["/app/entrypoint.sh"]
CMD []
