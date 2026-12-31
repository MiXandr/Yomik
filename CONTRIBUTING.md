# Contributing to Yomik

Thanks for your interest in contributing!

## Reporting issues

Before opening a new issue, search the existing ones — the problem may already be reported.
When you file one, include:

* what you did, what you expected and what happened;
* your Yomik version (More → About) and Android version;
* relevant logcat output if the app crashed.

## Code contributions

Pull requests are welcome. For substantial changes, open an issue first so the approach can
be discussed before you invest time in it.

### Prerequisites

The following are **required**; existing contributors will not teach them:

* Basic [Android development](https://developer.android.com/)
* [Kotlin](https://kotlinlang.org/)

### Tools

* [Android Studio](https://developer.android.com/studio)
* An emulator or a phone with developer options enabled, to test your changes.

### Building

```bash
./gradlew assembleRelease
```

Release builds need a signing configuration: create `keystore.properties` in the repository
root (it is git-ignored) containing `storeFile`, `storePassword`, `keyAlias` and
`keyPassword`. Without it the release build fails by design — it never silently falls back to
the debug certificate.

Run the unit tests with:

```bash
./gradlew test
```

## Translations

Translation files live in `i18n/src/commonMain/moko-resources/<locale>/strings.xml`. When you
add a string, add it to `base/strings.xml`; other locales fall back to the base text until
they are translated. Keep the XML well-formed and do not reorder existing entries.

## Licensing

Yomik is released under the Apache License 2.0 (see [LICENSE](./meta/LICENSE)). By contributing you
agree that your contribution is licensed under the same terms.

Yomik is a fork of [Mihon](https://github.com/mihonapp/mihon), which descends from
[Tachiyomi](https://github.com/tachiyomiorg/tachiyomi). The copyright notices of those
projects are retained in [LICENSE](./meta/LICENSE) and must not be removed.
