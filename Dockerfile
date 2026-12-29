# syntax=docker/dockerfile:1

FROM docker.io/library/maven:3.10.2-eclipse-temurin-27-alpine@sha256:6fdeb96964873346e2e93372cd271dd7519251575add06a39b3a8d4268b2de44 AS builder
WORKDIR /workspace

COPY pom.xml .
RUN mvn -B dependency:go-offline

COPY src src
RUN mvn -B package -DskipTests \
    && java -Djarmode=tools -jar target/payment-switch-sandbox-*.jar extract --layers --launcher --destination /workspace/extracted

FROM docker.io/library/eclipse-temurin:25-jre-alpine@sha256:69c2a26e9894016e274c880fa542956d005b3755f84db765145185e87405bd89 AS runtime

LABEL org.opencontainers.image.title="payment-switch-sandbox" \
      org.opencontainers.image.description="Synthetic-data regulated payment switch reference implementation (Java 25, Spring Boot 4, PostgreSQL 17)" \
      org.opencontainers.image.source="https://github.com/amerucandior/payment-switch-sandbox" \
      org.opencontainers.image.licenses="MIT"

RUN addgroup -S -g 10001 switch \
    && adduser -S -u 10001 -G switch -H -s /sbin/nologin switch \
    && mkdir -p /data/sftp-drop /app \
    && chown -R 10001:10001 /data/sftp-drop /app

WORKDIR /app

# Copy Spring Boot layers from least-frequently to most-frequently changed
COPY --from=builder --chown=10001:10001 /workspace/extracted/dependencies/ ./
COPY --from=builder --chown=10001:10001 /workspace/extracted/spring-boot-loader/ ./
COPY --from=builder --chown=10001:10001 /workspace/extracted/snapshot-dependencies/ ./
COPY --from=builder --chown=10001:10001 /workspace/extracted/application/ ./

USER 10001:10001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError -Djava.io.tmpdir=/tmp"
EXPOSE 8080 8443

HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=5 \
    CMD wget -qO- http://localhost:8080/actuator/health/liveness || exit 1

ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
