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

The folder can be changed later under **More → Settings → Data and storage**. Backups are made
from the same screen. Backups and library files are stored on the device or in a location you
pick; Yomik has no account or cloud sync of its own.

## Local files

Novels are read from `.txt` and `.epub` files in the `novel/` folder. Comics are read from
folders and archives in the `comic/` folder. After adding files, run a rescan from the library;
Yomik also scans automatically when the app starts and periodically in the background.

## Tracking

Connect a tracker under **More → Settings → Tracking**. Yomik supports MangaBaka, MyAnimeList,
AniList, Kitsu, MangaUpdates, Shikimori, Bangumi and Hikka. You sign in to each service yourself;
Yomik only stores the token the service returns. The feature is optional and can be ignored
entirely for local reading.

## Library updates and bulk updates

An update refreshes the library's sources for entries that support it. When a very large number
of entries would be updated at once, Yomik warns first; this is intentional, so that a bulk
update does not run unexpectedly.

If a library update reports errors, open the error log from the notification or the library
screen. Local-only entries do not need network access; entries backed by a source or server need
that source or server to be reachable.

## Migrating between sources

Open an entry's menu and choose **Migrate**. Pick the destination source, then search for and
select the matching entry. Yomik copies reading progress where the matching chapters can be
found. Migration is only meaningful for entries that belong to a source you have installed.

## Upcoming

**Upcoming** lists entries that have new chapters on their source. It needs at least one source
that provides new-chapter dates. Local-library entries appear there only if their source
supports it.

## Cloudflare and WebView problems

Some websites challenge embedded browsers with Cloudflare. If a page keeps showing a
verification loop, open it in your regular browser or retry later. Yomik does not try to bypass
these checks.

## Getting help

- Read the [project README](https://github.com/MiXandr/Yomik/blob/main/README.md).
- Search and open [issues](https://github.com/MiXandr/Yomik/issues).
- Yomik is based on [Mihon](https://github.com/mihonapp/mihon); upstream documentation describes
  Mihon, not Yomik-specific behaviour, and upstream services are not run by this project.
