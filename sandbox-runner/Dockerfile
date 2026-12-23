# syntax=docker/dockerfile:1.7

FROM maven:3.9.9-eclipse-temurin:21-alpine AS builder
WORKDIR /build

COPY pom.xml ./
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -DskipTests clean package \
 && cp target/sync-engine-sandbox-runner-*.jar /build/runner.jar

FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

# Install only the Docker CLI client (never a daemon) so DockerRunnerService spawns
# isolated sibling containers against the host socket or TLS-authenticated remote daemon.
RUN apk add --no-cache docker-cli \
 && addgroup -g 10001 -S runnergroup \
 && adduser -u 10001 -S -G runnergroup -h /app -s /sbin/nologin runneruser \
 && mkdir -p /tmp/sync-sandbox-runner \
 && chown -R 10001:10001 /app /tmp/sync-sandbox-runner \
 && chmod 0711 /tmp/sync-sandbox-runner

COPY --from=builder --chown=10001:10001 /build/runner.jar /app/runner.jar

ENV SERVER_PORT=8090 \
    JAVA_TOOL_OPTIONS="-XX:InitialRAMPercentage=30.0 -XX:MaxRAMPercentage=65.0 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError" \
    EXECUTION_TEMP_DIR=/tmp/sync-sandbox-runner

USER 10001:10001

EXPOSE 8090

HEALTHCHECK --interval=20s --timeout=5s --start-period=25s --retries=3 \
  CMD wget -qO- http://127.0.0.1:${SERVER_PORT:-8090}/actuator/health/liveness | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["java", "-jar", "/app/runner.jar"]
