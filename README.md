# Radio

Server-wide Minecraft radio stations played via a dynamically built resource pack, with multi-server sync.

Songs are downloaded with `yt-dlp`, split into short stereo `.ogg` chunks with `ffmpeg`, validated against Minecraft 1.8's `CodecJOrbis` decoder so bad audio can't freeze clients, and packed into a single `radio.zip` resource pack. Playing chunks back-to-back lets players tune in mid-song, pause, skip, and switch stations even on Minecraft 1.8.8.

## Project Structure

- `backend/` — Standalone Java HTTP server (`radio-backend.jar`) that manages songs, builds and serves `radio.zip`, tracks station playback state, and syncs listeners across servers. Includes `Dockerfile` and `docker-compose.yml`.
- `plugin/` — Spigot 1.8.8 plugin (`Radio.jar`) that connects to the backend, sends the resource pack to listeners, plays synced audio chunks, and provides the `/radio` command.

## Requirements

- **Java 25** (to build and run the backend; the plugin also targets Java 25 in `plugin/build.gradle.kts`)
- **Spigot / Paper 1.8.8** (newer clients connecting via ViaVersion are supported via `pack.mcmeta` format ranges)
- **yt-dlp** and **ffmpeg** on the backend host (bundled automatically if using Docker)

## Building

```bash
./gradlew build
```

Artifacts:
- Backend: `backend/build/libs/radio-backend.jar`
- Plugin: `plugin/build/libs/Radio.jar`

## Running the Backend

### Standalone

```bash
java -jar backend/build/libs/radio-backend.jar
```

On first run, the backend generates `backend.properties` with a random auth `token` and default settings:

```properties
port=8790
chunk-seconds=5
yt-dlp=yt-dlp
ffmpeg=ffmpeg
quality=1
token=<generated-hex-token>
```

You can also place a `playlist.txt` (one URL or search query per line) in the backend working directory to auto-download songs into the `main` station on startup.

### Docker Compose

Build the backend jar first, then start the container from `backend/`:

```bash
./gradlew :backend:build
cd backend
docker compose up -d --build
```

Persistent data (`backend.properties`, `listeners.properties`, `playlist.txt`, `songs/`) is stored in `backend/data/`.

## Installing the Plugin

1. Drop `plugin/build/libs/Radio.jar` into your server's `plugins/` folder and start the server to generate `plugins/Radio/config.yml`.
2. Copy the `token` from the backend's `backend.properties` into `config.yml`:

```yaml
# Where this server reaches the radio backend.
backend-url: "http://127.0.0.1:8790"
# Token from the backend's backend.properties.
token: "your-generated-token"
# Address players' clients download the pack from. Leave empty to use backend-url.
public-url: ""
```

3. Restart the server. Multiple Minecraft servers can point to the same backend to share synchronized stations and player listener preferences.

## Commands & Permissions

| Command | Description | Permission |
| --- | --- | --- |
| `/radio` | Toggle listening on/off | `radio.use` (default: `true`) |
| `/radio list` | Show the current station's playlist | `radio.use` |
| `/radio station [name]` | List stations or tune in to a station | `radio.use` |
| `/radio update` | Reload the latest resource pack | `radio.use` |
| `/radio play [n]` | Resume or play song `#n` | `radio.admin` (default: `op`) |
| `/radio pause` / `stop` | Pause or stop the current station | `radio.admin` |
| `/radio next` / `prev` | Skip to next or previous song | `radio.admin` |
| `/radio shuffle` / `loop` | Toggle shuffle or repeat | `radio.admin` |
| `/radio search <text>` | Search YouTube and click to download | `radio.admin` |
| `/radio download <url\|text>` | Download a track to the current station | `radio.admin` |
| `/radio remove <n>` | Remove song `#n` from the station | `radio.admin` |

> **Note:** Minecraft 1.8 clients reject server resource packs larger than 50 MB. At default `quality=1`, ~35–40 songs fit comfortably under that limit.

## License

This project is licensed under the [GNU General Public License v3.0](LICENSE).
