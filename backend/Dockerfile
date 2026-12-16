# Build context: this backend/ folder, after `gradlew :backend:build` (the jar comes from build/libs).
FROM eclipse-temurin:25-jre

# ffmpeg cuts the songs; yt-dlp is the standalone build, so no Python is needed.
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg ca-certificates curl \
    && rm -rf /var/lib/apt/lists/* \
    && curl -fsSL -o /usr/local/bin/yt-dlp https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux \
    && chmod +x /usr/local/bin/yt-dlp

COPY build/libs/radio-backend.jar /app/radio-backend.jar

# backend.properties, playlist.txt and songs/ live here; mount it to keep them.
WORKDIR /data
VOLUME /data
EXPOSE 8790

# YouTube changes often and old yt-dlp builds stop working, so update it on every start.
CMD ["sh", "-c", "yt-dlp -U || true; exec java -jar /app/radio-backend.jar"]
