package eu.kanade.tachiyomi.source

import tachiyomi.domain.source.model.StubSource
import tachiyomi.source.local.isLocal

/** Built-in sources no longer have a catalogue language filter; their display name is the label. */
fun Source.getNameForMangaInfo(): String = toString()

fun Source.isLocalOrStub(): Boolean = isLocal() || this is StubSource
