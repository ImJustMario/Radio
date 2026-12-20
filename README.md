# Radio

[![CI](https://github.com/ImJustMario/Radio/actions/workflows/ci.yml/badge.svg)](https://github.com/ImJustMario/Radio/actions/workflows/ci.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Plugin: Java 17+](https://img.shields.io/badge/Plugin-Java%2017%2B-orange.svg)](#requirements)
[![Backend: Java 25](https://img.shields.io/badge/Backend-Java%2025-orange.svg)](#requirements)

Server-wide Minecraft radio stations played via a dynamically built resource pack, with multi-server sync.

Songs are downloaded with `yt-dlp`, split into short stereo `.ogg` chunks with `ffmpeg`, validated against Minecraft 1.8's `CodecJOrbis` decoder so bad audio can't freeze clients, and packed into a single `radio.zip` resource pack. Playing chunks back-to-back lets players tune in mid-song, pause, skip, and switch stations even on Minecraft 1.8.8.

## Project Structure

- `backend/` — Standalone Java HTTP server (`radio-backend.jar`) that manages songs, builds and serves `radio.zip`, tracks station playback state, and syncs listeners across servers. Includes a multi-stage `Dockerfile` and `docker-compose.yml`.
- `plugin/` — Spigot 1.8.8 plugin (`Radio.jar`, Java 17+) that connects to the backend, sends the resource pack to listeners, plays synced audio chunks, and provides FM radio menus (`FastInv`), ACF commands (`/radio`, `/fm`, `/musica`, `/music`), live song queues, personal playlists, and vote-skip.

## Requirements

- **Plugin**: Spigot / Paper 1.8.8 running on **Java 17+** (newer clients connecting via ViaVersion are supported via `pack.mcmeta` format ranges)
- **Backend**: **Java 25** with `yt-dlp` and `ffmpeg` installed — or just **Docker** (everything is bundled in the container)

## Building

```bash
./gradlew build
```

Artifacts:
- Backend: `backend/build/libs/radio-backend.jar`
- Plugin: `plugin/build/libs/Radio.jar`

## Running the Backend

### Docker Compose (Recommended)

The Dockerfile uses a multi-stage build, so no local Java installation is required:

```bash
cd backend
docker compose up -d --build
```

Persistent data (`backend.properties`, `listeners.properties`, `playlist.txt`, `songs/`) is stored in `backend/data/`.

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
js-runtimes=auto
cookies=
proxies=
token=<generated-hex-token>
```

- `cookies`: optional path to a Netscape `cookies.txt` file passed to `yt-dlp --cookies` (helps bypass YouTube bot checks).
- `proxies`: optional proxy URL or comma-separated list of proxy URLs (e.g. `socks5h://127.0.0.1:40000`) rotated round-robin per `yt-dlp` call.

You can also place a `playlist.txt` (one URL or search query per line) in the backend working directory to auto-download songs into the `main` station on startup.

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

Command aliases: `/radio`, `/fm`, `/musica`, `/music` (powered by Aikar's ACF with tab completion for stations and personal playlists).

| Command | Description | Permission |
| --- | --- | --- |
| `/radio` / `/radio menu` | Open the interactive FM radio menu (`FastInv`) | `radio.use` (default: `true`) |
| `/radio toggle` (`on` / `off`) | Toggle listening on/off | `radio.use` |
| `/radio station [name]` | Open the FM dial or tune in to a station | `radio.use` |
| `/radio list` | Show the current station's songs (clickable to queue) | `radio.use` |
| `/radio now` (`np`) | Show the currently playing track and progress bar | `radio.use` |
| `/radio info` | Show backend status, listeners, queue, library count, and pack size | `radio.use` |
| `/radio update` (`loadpack`) | Load the current live block/pack | `radio.use` |
| `/radio nextpack` (`more` / `mas` / `disco`) | Load another block/pack of songs (≤ 45 MB) | `radio.use` |
| `/radio voteskip` (`vs` / `skip`) | Vote to skip the current live track (or skip in Personal Mode) | `radio.use` |
| `/radio live` | Return from Personal Mode to the live FM station | `radio.use` |
| `/radio queue [n]` | View the selected live queue or queue song `#n` | `radio.queue` (default: `true`) |
| `/radio playlist` (`pl`) | Open personal playlists (`Favoritas` + custom playlists) | `radio.use` |
| `/radio playlist create\|delete\|play <name>` | Create, delete, or play a personal playlist | `radio.use` |
| `/radio playlist add <playlist> <n>` | Add song `#n` to a personal playlist | `radio.use` |
| `/radio play [n]` | Resume or play song `#n` live | `radio.admin` (default: `op`) |
| `/radio pause` / `stop` | Pause or stop the current station | `radio.admin` |
| `/radio next` / `prev` | Skip to next or previous song live | `radio.admin` |
| `/radio shuffle` / `loop` | Toggle shuffle or repeat | `radio.admin` |
| `/radio clearqueue` | Clear the selected live queue | `radio.admin` |
| `/radio search <text>` | Search YouTube and click to download | `radio.admin` |
| `/radio download <url\|text>` | Download a track to the current station | `radio.admin` |
| `/radio remove <n>` | Remove song `#n` from the station | `radio.admin` |
| `/radio spotify [url] [station]` (`sp` / `import`) | Import songs from a Spotify playlist, album, or track | `radio.admin` |
| `/radio reload` | Reload `config.yml` and `playlists.yml` | `radio.admin` |

> **Note:** Minecraft 1.8 clients reject individual server resource packs larger than 50 MB. Libraries can grow beyond 50 MB freely — the backend automatically serves **hybrid dynamic packs capped at 45 MB**: live FM stations split into cached volumes (with clickable chat prompts to load more music), while personal playlists and on-demand selections generate cached custom packs on the fly when needed.

## License

This project is licensed under the [GNU General Public License v3.0](LICENSE).
