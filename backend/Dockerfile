# syntax=docker/dockerfile:1.7

FROM maven:3.9.9-eclipse-temurin-21-alpine AS builder
WORKDIR /build

COPY pom.xml ./
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -DskipTests clean package \
 && cp target/sync-engine-backend-*.jar /build/app.jar

FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

# Install only the Docker CLI client (never a daemon) so DockerSandboxExecutor can launch
# hardened sibling sandbox containers over the explicitly mounted socket boundary.
RUN apk add --no-cache docker-cli \
 && addgroup -g 10001 -S syncgroup \
 && adduser -u 10001 -S -G syncgroup -h /app -s /sbin/nologin syncuser \
 && mkdir -p /tmp/sync-engine-exec \
 && chown -R 10001:10001 /app /tmp/sync-engine-exec \
 && chmod 0711 /tmp/sync-engine-exec

COPY --from=builder --chown=10001:10001 /build/app.jar /app/app.jar

ENV SERVER_PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:InitialRAMPercentage=35.0 -XX:MaxRAMPercentage=70.0 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/urandom" \
    EXECUTION_TEMP_DIR=/tmp/sync-engine-exec

USER 10001:10001

EXPOSE 8080

HEALTHCHECK --interval=20s --timeout=5s --start-period=45s --retries=3 \
  CMD wget -qO- http://127.0.0.1:${SERVER_PORT:-8080}/actuator/health/readiness | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
