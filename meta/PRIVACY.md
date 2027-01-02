# Yomik privacy policy

Last updated: 2027-01-01 · applies to version 0.0.6-6

Yomik is a local-first reader. There is no Yomik account, no Yomik cloud sync, no advertising, and
Yomik does not include analytics or automatic crash-report upload. Your reading data stays on your
device unless you export it or connect to a server you configure.

## 1. Local library and reading data

Yomik reads the book and comic files in the library folder you choose. By default this is shared
storage under `Yomik/`, with `novel/` and `comic/` subfolders. The app also keeps an index, chapter
progress, reading statistics, categories, settings and cached server listings in its private app
storage (SQLite databases, SharedPreferences and cache files). Original books are never uploaded
to Yomik.

## 2. File permissions

Yomik uses Android's Storage Access Framework when you choose a library folder or backup file; the
app keeps the read/write grant you approve. The main build also offers an optional default shared
folder, which needs All Files Access on Android 11+ (`WRITE_EXTERNAL_STORAGE` on Android 8–10). The
FOSS build does not include All Files Access and uses the folder picker. Notification permission is
used for local backup/restore and library notifications; denying it does not block reading.

## 3. Backups

Create backup and Restore backup use a backup file you choose (`.tachibk`). When library entries
are included in the backup options, a backup can contain shelf entries, categories, book and
chapter metadata, read flags, reading positions, highlights (selected text excerpts and colours),
notes (your annotation text and quoted passages), position bookmarks (titles, remarks and text
excerpts), reading history and reading sessions, alongside the settings you select. Book files,
cover images and the library-folder path are not included, and notes/highlights/bookmarks are not
exported by a settings-only backup. Server access tokens and other app-internal state are kept out
of the export. Backup files are not encrypted: treat a backup as personal data, because anyone
who opens it may learn what you read, your progress and the text you highlighted or annotated.
Offline pinyin lookup works on-device and does not upload selected text.

## 4. Hidden shelf

Hidden shelf is an in-app visibility filter only. It is not encryption, not a password-protected
vault and not a separate secure container. Files are not encrypted or moved, the database is not
encrypted, and a backup can still contain hidden items and their reading progress. Anyone with
access to the device or its app data may be able to read them.

## 5. Remote YACReader servers

If you add a YACReader-compatible server, Yomik connects only to the LAN or Tailscale address you
configure and uses its `/v2` API. Yomik sends library requests, cover/page requests and
reading-progress uploads to that server, and can send a delete request when you ask it to. Your
server configuration, optional access token and cached listings/progress are stored in app-private
storage. The access token is sent as an `Authorization` header only over HTTPS, or over HTTP when
you explicitly allow unencrypted token transport for that server. Yomik does not log the token
value. The server is operated by you or its provider and has its own privacy and retention
practices; Yomik does not control server-side data. Remote reading is not a cross-device sync
service.

## 6. Optional diagnostics

Yomik has no telemetry. The **About → Version** row copies local debug information to the clipboard
only when you tap it; nothing is sent automatically. Android or your device vendor may collect
crash information under the operating system's own settings, which Yomik does not control.

## 7. Deleting your data

To remove app-managed data, open Android **Settings → Apps → Yomik → Storage** and clear the app's
storage, or uninstall the app. This removes the local database, settings, server configuration,
caches and reading statistics kept by Yomik. It does not delete your original book files or backup
files; delete those yourself in your file manager. You can delete backup files, server entries and
library folders from their respective screens or file locations at any time.

## 8. Contact

Questions or privacy requests can be filed at <https://github.com/MiXandr/Yomik/issues>. Yomik is
an open-source project; the repository and issue tracker are public.
