# syntax=docker/dockerfile:1
#
# CareBridge with its operator UI, for the Compose profile "app" in infra/compose.yaml. See ADR 24.
#
# Docker Official Images, each pinned to a full version. Their tags and sources are listed by Docker:
# https://github.com/docker-library/official-images/blob/master/library/node (from github.com/nodejs/docker-node)
# https://github.com/docker-library/official-images/blob/master/library/eclipse-temurin (from github.com/adoptium/containers)
# Node is the 24 release that frontend/package.json asks for, Java the 21 of backend/build.gradle.kts.

# The operator UI, with the same two npm commands as the Gradle tasks installFrontend and buildFrontend.
FROM node:24.24.0-trixie-slim AS frontend
WORKDIR /src/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build -- --emptyOutDir --outDir /out/static

# The jar. The UI is put where buildFrontend would put it, so Gradle skips both Node tasks.
FROM eclipse-temurin:21.0.13.1_2-jdk-noble AS backend
WORKDIR /src/backend
COPY backend/ ./
COPY --from=frontend /out/static build/frontend/static
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon --quiet bootJar -x installFrontend -x buildFrontend \
    && cp build/libs/carebridge-backend-0.1.0-SNAPSHOT.jar /carebridge.jar

FROM eclipse-temurin:21.0.13.1_2-jre-noble
# Its own user without a login or a home, so that nothing in the container runs as root.
RUN groupadd --system carebridge \
    && useradd --system --gid carebridge --no-create-home --shell /usr/sbin/nologin carebridge
COPY --from=backend /carebridge.jar /app/carebridge.jar
USER carebridge
# HTTP, MLLP, and health with metrics. The Compose file says on which addresses they listen.
EXPOSE 8080 2575 8082
ENTRYPOINT ["java", "-jar", "/app/carebridge.jar"]
