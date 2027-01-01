# Yomik help

Yomik is a local-first reader for books and comics you already own. It is developed in the
[Yomik repository](https://github.com/MiXandr/Yomik). If something here does not match what you
see, or you hit a problem that is not covered, please
[open an issue](https://github.com/MiXandr/Yomik/issues).

## Storage and library folder

Yomik keeps its library in the folder you choose during the first-run setup. By default it uses
its own storage area and creates two sub-folders inside the reading root:

```
<reading root>/
├── novel/        # .txt and .epub
└── comic/        # folders or archives (.cbz, .zip, .cbf, .rar, .7z)
```

The folder can be changed under **Reading center → Settings → Data and storage**. Backups and
library files stay on the device or in a location you pick; Yomik has no account or cloud sync.

## Backups

Open **Reading center → Settings → Data and storage** and choose **Create backup** or
**Restore backup**. Both actions use the system file picker, so they work in the main build and
in the FOSS build (which has no All Files Access permission).

A backup can include comic and novel shelf entries, categories, chapter read state and reading
positions, history, reading sessions, and app settings. Chapter and history data are optional
when creating the backup. Private settings, such as server access tokens, are excluded unless
**Include private settings** is selected.

Book files, cover images and the library-folder path itself are **not** included. Restored
entries point at files in the library folder, so keep the files in the same relative layout.
Restoring can replace matching entries and their reading progress; restore on a fresh install
when moving devices or builds.

Both the main build (`app.yomik`) and the FOSS build (`app.yomik.foss`) use the same backup
format. They are separate Android apps and cannot replace each other. To move from main to FOSS,
create a backup in the main build, grant FOSS access to the same library folder through the
system picker, then restore the backup in FOSS and include **App settings** if you want to keep
your preferences. Keep the main build installed until the restored shelf and progress are
checked.

Before a schema upgrade, Yomik keeps a pre-migration SQLite snapshot under the app's external
files directory (`Android/data/<package>/files/database-backups/`). It is never overwritten by
a later attempt. If an upgrade cannot be completed safely, do not clear app data: copy that
snapshot somewhere safe with a file manager or USB debugging and report the issue with the
installed version and log details.

## Local files

Novels are read from `.txt` and `.epub` files in the `novel/` folder. Comics are read from
folders and archives in the `comic/` folder. Use **Import** on either shelf (also available on the
empty shelf) to choose local files with the system picker. Yomik copies the selection into the
current library folder, keeps the originals untouched, skips same-name duplicates and starts the
normal scan. Novel import accepts TXT and EPUB; comic import accepts ZIP/CBZ, RAR/CBR, 7Z/CB7,
TAR/CBT archives, or a folder containing comics/images. Import does not reference source files by
URI, so do not delete the imported copy from the library folder.
You can still add files yourself and refresh; Yomik also scans automatically when the app starts
and periodically in the background.

## Hidden shelf

Each shelf has one hidden category: tap that shelf's title six times in a row to open it.
Hidden items are filtered out of the ordinary shelf, dashboard, history, statistics, search and
update notifications. Switching tabs or backgrounding the app locks the hidden shelf again.

This is visibility only. It is not encryption, not a password-protected vault, and original
files are neither encrypted nor moved. Backups can still contain hidden items, their reading
progress and their hidden membership.

## Server reading

Server comics use a server exposing the YACReader `/v2` HTTP API. Add a server under
**Reading center → Settings → Server**, and enable the server shelf from the same page.

The app caches server library listings for browsing. Reading position is uploaded to the server
only: the server's progress never replaces a position already saved on this device. If an upload
fails, the position stays saved on this device and reading can continue.

Servers default to HTTP. Once you configure an access token, Yomik only sends that token as an
`Authorization` header over HTTPS, unless you explicitly switch on **Allow the access token over
unencrypted HTTP** for that server in its settings. With HTTP + token and no explicit opt-in, Yomik
blocks token-bearing requests locally (and shows a notice in server settings) rather than leaking
the token to the local network. HTTPS servers and anonymous HTTP servers (no token configured) work
as before. You can enable HTTPS on the server with a reverse proxy (Caddy, nginx, stunnel) and toggle
**Use HTTPS** in the server settings.

## Getting help

- Read the [project README](https://github.com/MiXandr/Yomik/blob/main/README.md).
- Search and open [issues](https://github.com/MiXandr/Yomik/issues).
- Yomik is based on [Mihon](https://github.com/mihonapp/mihon); upstream documentation describes
  Mihon, not Yomik-specific behaviour, and upstream services are not run by this project.
