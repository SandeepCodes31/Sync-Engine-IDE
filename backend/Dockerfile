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

# Create unprivileged application user; code execution uses external HTTPS OnlineCompiler.io API.
RUN addgroup -g 10001 -S syncgroup \
 && adduser -u 10001 -S -G syncgroup -h /app -s /sbin/nologin syncuser \
 && chown -R 10001:10001 /app

COPY --from=builder --chown=10001:10001 /build/app.jar /app/app.jar

ENV SERVER_PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:InitialRAMPercentage=35.0 -XX:MaxRAMPercentage=70.0 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/urandom"

USER 10001:10001

EXPOSE 8080

HEALTHCHECK --interval=20s --timeout=5s --start-period=45s --retries=3 \
  CMD wget -qO- http://127.0.0.1:${SERVER_PORT:-8080}/actuator/health/readiness | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
