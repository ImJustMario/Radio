# Build context: repository root (configured in backend/docker-compose.yml).
FROM eclipse-temurin:25-jdk AS builder

WORKDIR /src
COPY gradlew settings.gradle.kts ./
COPY gradle gradle
COPY backend/build.gradle.kts backend/
COPY backend/src backend/src
RUN chmod +x gradlew && ./gradlew :backend:jar --no-daemon

FROM eclipse-temurin:25-jre

# ffmpeg cuts the songs; nodejs gives yt-dlp a JS runtime for YouTube; yt-dlp is the standalone build, so no Python is needed.
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg nodejs ca-certificates curl \
    && rm -rf /var/lib/apt/lists/* \
    && curl -fsSL -o /usr/local/bin/yt-dlp https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux \
    && chmod +x /usr/local/bin/yt-dlp

COPY --from=builder /src/backend/build/libs/radio-backend.jar /app/radio-backend.jar

# backend.properties, playlist.txt and songs/ live here; mount it to keep them.
WORKDIR /data
VOLUME /data
EXPOSE 8790

# YouTube changes often and old yt-dlp builds stop working, so update it on every start.
CMD ["sh", "-c", "yt-dlp -U || true; exec java -jar /app/radio-backend.jar"]
