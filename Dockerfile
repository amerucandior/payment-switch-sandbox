# syntax=docker/dockerfile:1

FROM maven:3.9.11-eclipse-temurin-25-alpine AS builder
WORKDIR /workspace

COPY pom.xml .
RUN mvn -B dependency:go-offline

COPY src src
RUN mvn -B package -DskipTests

FROM eclipse-temurin:25-jre-alpine AS runtime
RUN addgroup -S switch && adduser -S switch -G switch \
    && mkdir -p /data/sftp-drop \
    && chown -R switch:switch /data/sftp-drop

WORKDIR /app
COPY --from=builder --chown=switch:switch /workspace/target/payment-switch-sandbox-*.jar /app/app.jar

USER switch
EXPOSE 8080 8443

HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=5 \
    CMD wget -qO- http://localhost:8080/actuator/health/liveness || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
