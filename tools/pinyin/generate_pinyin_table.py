#!/usr/bin/env python3
"""Generate the compact offline pinyin binary table (pinyin_table_v1.bin).

Data sources (license-clean: NO large_pinyin.txt, NO JPinyin/pinyin4j dict files):
  1. Unihan_Readings.txt inside Unicode Unihan.zip
     - License: Unicode License v3 (https://www.unicode.org/license.txt)
     - Fields used: kMandarin (primary first), kHanyuPinlu (frequency ordered),
       kHanyuPinyin (comma-separated readings after 'location:').
  2. phrase-pinyin-data/pinyin.txt (MIT)
     - Upstream https://github.com/mozillazg/phrase-pinyin-data
     - Upstream Makefile merges ONLY pinyin.txt and overwrite.txt into pinyin.txt
       (large_pinyin.txt is the one that merges CC-CEDICT/zdic; we never touch it).
     - Our local phrase_pinyin.txt header records version 0.20.1.

Expected source SHA-256 (verified by script by default):
  Unihan.zip:
    4c93ea9c1f636451729a840978f1667a53886af37ba854fdcce109721c63d43e
    (Unihan_Readings.txt header: Date 2026-07-31, Unicode Version 18.0.0)
  phrase_pinyin.txt (upstream pinyin.txt merged with overwrite.txt):
    8dc18f4d07772759d8a96ca3a0882d5aa8b5db012fe654c71ed5e48a6a457aa8

Binary layout (ALL integers BIG-ENDIAN; Kotlin ByteBuffer default BIG_ENDIAN):
  Header, 48 bytes:
    0..7   : magic b"YPINv1\x00\x00" (8 bytes)
    8      : u32 version = 1
    12     : u32 syllableCount
    16     : u32 syllablePoolOffset   (absolute byte offset)
    20     : u32 charCount
    24     : u32 charCodePointsOffset (absolute byte offset, charCount * u32 ascending)
    28     : u32 charRecordOffsetsOffset (absolute byte offset, charCount * u32 absolute record offsets)
    32     : u32 phraseCount
    36     : u32 phraseOffsetsOffset  (absolute byte offset, phraseCount * u32 absolute record offsets)
    40     : u32 maxPhraseCharLen     (max UTF-16 length of any stored phrase, <= 10)
    44     : u32 phraseRecordsOffset  (absolute byte offset, informational)
  Syllable pool section:
    syllableCount records of: u16 utf8ByteLen, utf8 bytes (NFC tone-marked syllable)
  Char record (at charRecordOffsets[i], indexed by charCodePoints[i] via binary search):
    u16 syllableCount (>= 1; index 0 is primary kMandarin/first available)
    syllableCount * u16 syllable pool index (deduplicated, primary first)
  Phrase record (at phraseOffsets[i], sorted ascending by UTF-16 code units):
    u8 charLen (2..maxPhraseCharLen; all chars BMP Han so charLen == UTF-16 length)
    charLen * u16 UTF-16 code units of the phrase
    charLen * u16 syllable pool indices (parallel to chars)

Usage:
  python tools/pinyin/generate_pinyin_table.py \
      --unihan-zip E:/ZZZZZZZData/yomik-research-pinyin-data/Unihan.zip \
      --phrase-txt E:/ZZZZZZZData/yomik-research-pinyin-data/phrase_pinyin.txt \
      --out app/src/main/resources/pinyin/pinyin_table_v1.bin
"""

from __future__ import annotations

import argparse
import hashlib
import re
import struct
import unicodedata
import zipfile
from pathlib import Path

EXPECTED_UNIHAN_SHA256 = "4c93ea9c1f636451729a840978f1667a53886af37ba854fdcce109721c63d43e"
EXPECTED_PHRASE_SHA256 = "8dc18f4d07772759d8a96ca3a0882d5aa8b5db012fe654c71ed5e48a6a457aa8"
MAGIC = b"YPINv1\x00\x00"
VERSION = 1
MAX_PHRASE_LEN = 10

# Clean precomposed Mandarin syllables only (no tone digits, no ASCII v/u:, no
# leftover combining marks such as m\u0304 or non-Mandarin tones like \u1ec1).
SYLLABLE_RE = re.compile(
    r"^[a-züāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜêḿńňǹ]+$"
)
PINLU_TOKEN_RE = re.compile(r"([^\s(]+)\(\d+\)")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def norm_syllable(raw: str) -> str | None:
    s = unicodedata.normalize("NFC", raw.strip().lower())
    if not s or len(s) > 8 or not SYLLABLE_RE.match(s):
        return None
    return s


def is_bmp_han(ch: str) -> bool:
    code = ord(ch)
    return 0x3400 <= code <= 0x4DBF or 0x4E00 <= code <= 0x9FFF or 0xF900 <= code <= 0xFAFF


def load_unihan(zip_path: Path) -> tuple[dict[int, list[str]], str]:
    mandarin: dict[int, list[str]] = {}
    pinlu: dict[int, list[str]] = {}
    pinyin: dict[int, list[str]] = {}
    header_lines: list[str] = []
    with zipfile.ZipFile(zip_path) as zf:
        raw_text = zf.read("Unihan_Readings.txt").decode("utf-8")
    for raw in raw_text.splitlines():
        if raw.startswith("#"):
            if len(header_lines) < 12:
                header_lines.append(raw)
            continue
        if not raw:
            continue
        parts = raw.split("\t")
        if len(parts) != 3:
            continue
        code = int(parts[0][2:], 16)
        field, value = parts[1], parts[2]
        if field == "kMandarin":
            sylls = [s for s in (norm_syllable(tok) for tok in value.split()) if s]
            if sylls:
                mandarin.setdefault(code, []).extend(sylls)
        elif field == "kHanyuPinlu":
            sylls = [s for s in (norm_syllable(m.group(1)) for m in PINLU_TOKEN_RE.finditer(value)) if s]
            if sylls:
                pinlu.setdefault(code, []).extend(sylls)
        elif field == "kHanyuPinyin":
            sylls: list[str] = []
            for group in value.split():
                if ":" not in group:
                    continue
                for tok in group.split(":", 1)[1].split(","):
                    s = norm_syllable(tok)
                    if s:
                        sylls.append(s)
            if sylls:
                pinyin.setdefault(code, []).extend(sylls)

    char_map: dict[int, list[str]] = {}
    for code in sorted(set(mandarin) | set(pinlu) | set(pinyin)):
        ordered: list[str] = []
        seen: set[str] = set()
        # Primary (kMandarin first syllable) first, then rest of kMandarin,
        # then frequency-ordered kHanyuPinlu, then kHanyuPinyin; deduplicate.
        for seq in (mandarin.get(code, ()), pinlu.get(code, ()), pinyin.get(code, ())):
            for s in seq:
                if s not in seen:
                    seen.add(s)
                    ordered.append(s)
        if ordered:
            char_map[code] = ordered
    version_info = " | ".join(h for h in header_lines if "Date:" in h or "Version" in h)
    return char_map, version_info


def load_phrases(txt_path: Path) -> tuple[dict[str, list[str]], dict[str, int]]:
    stats = {"bad_lines": 0, "bad_syllables": 0, "non_han": 0, "non_bmp_or_len": 0, "duplicates": 0}
    phrases: dict[str, list[str]] = {}
    with txt_path.open("r", encoding="utf-8") as f:
        for raw in f:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            if ":" not in line:
                stats["bad_lines"] += 1
                continue
            word, rest = line.split(":", 1)
            word = word.strip()
            raw_sylls = rest.strip().split()
            if not (2 <= len(word) <= MAX_PHRASE_LEN):
                stats["non_bmp_or_len"] += 1
                continue
            if len(word) != len(raw_sylls):
                stats["bad_syllables"] += 1
                continue
            if not all(is_bmp_han(c) for c in word):
                stats["non_han"] += 1
                continue
            sylls = [norm_syllable(s) for s in raw_sylls]
            if any(s is None for s in sylls):
                stats["bad_syllables"] += 1
                continue
            clean_sylls = [s for s in sylls if s is not None]
            if word in phrases:
                stats["duplicates"] += 1
            phrases[word] = clean_sylls
    return phrases, stats


def build(char_map: dict[int, list[str]], phrases: dict[str, list[str]], out_path: Path) -> None:
    pool_set: set[str] = set()
    for sylls in char_map.values():
        pool_set.update(sylls)
    for sylls in phrases.values():
        pool_set.update(sylls)
    pool = sorted(pool_set)
    assert len(pool) < 65535, f"too many syllables: {len(pool)}"
    pool_index = {s: i for i, s in enumerate(pool)}

    sorted_codes = sorted(char_map.keys())
    # Phrase sort must match Java String.compareTo for BMP strings (code unit order).
    sorted_phrases = sorted(phrases.keys())
    assert all(len(w) <= MAX_PHRASE_LEN for w in sorted_phrases)

    # Pre-encode phrase records to compute their absolute offsets.
    phrase_records = bytearray()
    phrase_rel_offsets: list[int] = []
    for w in sorted_phrases:
        sylls = phrases[w]
        phrase_rel_offsets.append(len(phrase_records))
        rec = bytearray()
        rec.append(len(w))
        for ch in w:
            rec += struct.pack(">H", ord(ch))
        for s in sylls:
            rec += struct.pack(">H", pool_index[s])
        phrase_records += rec

    char_records = bytearray()
    char_rel_offsets: list[int] = []
    for code in sorted_codes:
        sylls = char_map[code]
        char_rel_offsets.append(len(char_records))
        char_records += struct.pack(">H", len(sylls))
        for s in sylls:
            char_records += struct.pack(">H", pool_index[s])

    syll_pool_bytes = bytearray()
    for s in pool:
        encoded = s.encode("utf-8")
        assert len(encoded) <= 65535
        syll_pool_bytes += struct.pack(">H", len(encoded)) + encoded

    header_size = 48

    def align4(n: int) -> int:
        return (n + 3) & ~3

    syllable_pool_offset = header_size
    char_codepoints_offset = align4(syllable_pool_offset + len(syll_pool_bytes))
    char_record_offsets_offset = char_codepoints_offset + 4 * len(sorted_codes)
    phrase_offsets_offset = char_record_offsets_offset + 4 * len(sorted_codes)
    char_records_offset = phrase_offsets_offset + 4 * len(sorted_phrases)
    phrase_records_offset = char_records_offset + len(char_records)
    total_size = phrase_records_offset + len(phrase_records)

    buf = bytearray(total_size)
    struct.pack_into(
        ">8s10I",
        buf,
        0,
        MAGIC,
        VERSION,
        len(pool),
        syllable_pool_offset,
        len(sorted_codes),
        char_codepoints_offset,
        char_record_offsets_offset,
        len(sorted_phrases),
        phrase_offsets_offset,
        MAX_PHRASE_LEN,
        phrase_records_offset,
    )
    # Header fields used:
    #  0 magic(8s), 8 version, 12 syllableCount, 16 syllablePoolOffset,
    # 20 charCount, 24 charCodePointsOffset, 28 charRecordOffsetsOffset,
    # 32 phraseCount, 36 phraseOffsetsOffset, 40 maxPhraseCharLen, 44 phraseRecordsOffset.
    # charRecordsOffset is computed, stored implicitly via absolute charRecordOffsets entries.

    buf[syllable_pool_offset : syllable_pool_offset + len(syll_pool_bytes)] = syll_pool_bytes
    struct.pack_into(f">{len(sorted_codes)}I", buf, char_codepoints_offset, *sorted_codes)
    abs_char_offsets = [char_records_offset + rel for rel in char_rel_offsets]
    struct.pack_into(f">{len(abs_char_offsets)}I", buf, char_record_offsets_offset, *abs_char_offsets)
    abs_phrase_offsets = [phrase_records_offset + rel for rel in phrase_rel_offsets]
    struct.pack_into(f">{len(abs_phrase_offsets)}I", buf, phrase_offsets_offset, *abs_phrase_offsets)
    buf[char_records_offset : char_records_offset + len(char_records)] = char_records
    buf[phrase_records_offset : phrase_records_offset + len(phrase_records)] = phrase_records

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(buf)
    sha = hashlib.sha256(buf).hexdigest()
    print(f"syllables={len(pool)} chars={len(sorted_codes)} phrases={len(sorted_phrases)} maxPhraseLen={MAX_PHRASE_LEN}")
    print(f"binary bytes={total_size} sha256={sha} out={out_path}")


def main() -> None:
    repo_root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--unihan-zip", type=Path, required=True)
    parser.add_argument("--phrase-txt", type=Path, required=True)
    parser.add_argument(
        "--out",
        type=Path,
        default=repo_root / "app/src/main/resources/pinyin/pinyin_table_v1.bin",
    )
    parser.add_argument("--skip-sha-check", action="store_true")
    args = parser.parse_args()

    unihan_sha = sha256_file(args.unihan_zip)
    phrase_sha = sha256_file(args.phrase_txt)
    print(f"Unihan.zip sha256={unihan_sha}")
    print(f"phrase_pinyin.txt sha256={phrase_sha}")
    if not args.skip_sha_check:
        assert unihan_sha == EXPECTED_UNIHAN_SHA256, "Unihan.zip SHA-256 mismatch"
        assert phrase_sha == EXPECTED_PHRASE_SHA256, "phrase_pinyin.txt SHA-256 mismatch"

    char_map, version_info = load_unihan(args.unihan_zip)
    print("Unihan version:", version_info)
    phrases, stats = load_phrases(args.phrase_txt)
    print(f"phrases kept={len(phrases)} filter stats={stats}")
    build(char_map, phrases, args.out)


if __name__ == "__main__":
    main()
