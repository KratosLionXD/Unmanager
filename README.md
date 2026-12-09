# Unmanager

Native Android app (Kotlin + Jetpack Compose) to manage an Unraid server from your phone.
It works over **SSH/SFTP**, so it needs no plugin and works with any Unraid version (no GraphQL API / Unraid 7.2 required).

App Android nativa per gestire un server Unraid dal telefono, via SSH/SFTP: funziona con qualsiasi versione di Unraid.

## Features
- **Server**: customizable dashboard (tiles you can show, hide and reorder): system, CPU/RAM, network, array and parity, disks (tap one to browse it), UPS, Docker and plugin updates, sensors; server name shown instead of the IP; reboot / shut down.
- **Services**: Jellyfin (who is watching), qBittorrent and Transmission (speed, torrents), Syncthing (sync state, devices). They are found from the containers on the connected server and filled in automatically where possible; you can also add them by hand.
- **Docker**: list with icons, CPU/RAM, start / stop / restart / pause / remove (optionally with its image), logs, WebUI, autostart; commands for all containers (start, stop, pause, resume, check for updates, update all, add a container); folders from the FolderView plugin with a preview and their own commands; update with live progress and edit ports / paths / variables (containers with an Unraid template).
- **Apps**: browse and search the Community Applications catalog and install Docker apps or plugins.
- **Plugins**: installed plugins, check for updates, update, remove, install from a `.plg` link.
- **VM**: start, shut down, force off (via `virsh`).
- **Files**: browse, upload, download, rename, delete, move, copy, new folder; open photos and text in the app, stream videos/audio to an external player.
- **Terminal**: run single commands.
- Choose which tabs to show and in which order.
- Pull to refresh, light/dark/system theme, Italian/English, optional auto-login.
- Optional update check on launch (from the GitHub releases of this repository), with in-app download.

## Setup
1. On Unraid enable SSH: *Settings → Management Access → Use SSH*.
2. Install the APK from the [Releases](../../releases) page.
3. Enter your server IP/hostname, user (`root`) and password (or an SSH private key).

## Security notes
- Credentials are stored on the device in `EncryptedSharedPreferences`; *Log out* in Settings forgets them.
- Host keys are **not** verified (`StrictHostKeyChecking=no`): meant for a trusted local network. Do not expose SSH to the internet.
- No analytics or backend: the app only talks to your server, loads icons from the URLs set on your containers and in the app catalog, downloads the Community Applications catalog (about 24 MB, at most once a day) when you open Apps and, if you enable or run the update check, contacts GitHub.

Installing, updating and editing run Unraid's own scripts on your server as `root`. These features are new and have been tested against a simulated server: try them on something unimportant first.

## Build
Requires JDK 17 and the Android SDK (`local.properties` with `sdk.dir`).

```
./gradlew assembleDebug
```

For a signed release, create `keystore.properties` (git-ignored) with `storeFile`, `storePassword`, `keyAlias`, `keyPassword`, then run `./gradlew assembleRelease`.

Not affiliated with or endorsed by Lime Technology / Unraid.
