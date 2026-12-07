#!/usr/bin/env python3
"""Build the list of first names Expand never guesses from a lowercase initial. Luke Steuber.

Expand reads "hi j" as "hi" and a word starting with j. Chime knows some first names as lowercase words, so
without this list "hi j" came back as "Hi john!". The list is `model/expand/names.py`'s `strict` rule, cut to the
words Chime can produce: a word that

  - is a speaker name in SODA in at least MIN_COUNT dialogues,
  - web text capitalizes more often than not away from the start of a sentence (the proper-noun list made for
    Chime 2's training filter, `model/message_filter.py pool`), and
  - is not one of NOT_NAMES (days, months, titles, greetings: words that are speakers or capitalized for other
    reasons).

The keyboard's list differs from that rule in two ways, both its own and not in the Python search:

  - ORDINARY_WORDS are left off. SODA has speakers called King, Captain and President, and web text capitalizes
    them, but they are words anyone types: with them listed, "htk" could not offer "He's the king.".
  - Two forms of each name that stays are added, when Chime has them as words: the possessive, name + "'s"
    ("john's"), and name + "s" when the web list has that word too ("johns", but not "rays" or "pats", which are
    ordinary words). Without them "mnij" offered "My name is johns." and "My name is john's.".

Two steps, both with the Python standard library only.

``--extract DIR`` reads the two source lists under DIR (`soda-speaker-names.tsv` and `c4-proper.txt`, each checked
against its SHA-256 in `distribution/source/expand-names/sources.json`) and writes the small extract beside that file:
`candidates.tsv`, one line for every Chime word that is a SODA speaker name at all, with its dialogue count, whether
the web list has it, whether Chime has its possessive, and whether Chime has the word with an s added and, if so,
whether the web list has that. The source lists are kept outside the repository.

The default step builds `app/src/main/assets/expand_names_en.txt` from the extract: lowercase, one word per line,
sorted: the names, then mixed in among them the possessive and s forms. ``--check`` fails when the asset differs from
what the extract makes.
"""
import argparse
import hashlib
import json
import struct
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ROOT / 'distribution/source/expand-names'
ASSETS = ROOT / 'app/src/main/assets'
ASSET = ASSETS / 'expand_names_en.txt'
MODEL = ASSETS / 'cifg_int8.bin'
EXTRACT = SOURCES / 'candidates.tsv'

# model/expand/names.py: load_lists' min_count and NOT_NAMES. model/expand/tests/test_expand_names.py holds them equal.
MIN_COUNT = 5
NOT_NAMES = frozenset("""monday tuesday wednesday thursday friday saturday sunday january february march april may june july august
september october november december i i'm i'll i've i'd ok okay tv oh hi hey hello yes no yeah mr mrs ms dr sir ma'am
mom dad mum mommy daddy grandma grandpa god lol omg""".split())
# Ordinary words that are also speaker names in SODA and capitalized on the web: titles, kin, animals, landscape,
# and a few everyday words and short forms. Chosen by reading the list on 2026-12-07; not part of the Python rule,
# and kept apart from NOT_NAMES for that reason. Places, brands and adjectives of nationality stay listed, because
# Chime would write them in lowercase ("paris", "german"). Every word here is one the rule above would list.
ORDINARY_WORDS = frozenset("""lord sergeant commissioner colonel deputy chairman inspector reverend guardian madame governor
assassin ambassador emperor empress savior idol maestro chief godfather foreman senator minister oracle king queen prince
princess sheriff captain majesty secretary congressman butler pope royal president superintendent mayor rabbi saint duke
baron knight bishop marshal professor shepherd warden guru ranger sensei sultan chancellor postman deacon pharaoh messiah
barber baker hunter walker scout auntie papa mama pa island army navy polo eagle swan bush lion river lake castle dragon
angel wolf tiger fox apple west lane harbor hawk canyon ridge summit meadow cove cedar clover cypress brook boulder cannon
raven sparrow lotus emerald merry amen alpha omega delta liberty valentine rascal titan symphony infinity halo genie rogue
atlas mesa azure maven canon gala nada ty jr""".split())
HEADER = ('# name\tSODA dialogues it speaks or is named in\ton the web proper-noun list (1) or not (0)'
          "\tChime has name + 's (1) or not (0)"
          '\tname + s: not a Chime word (-), a Chime word on the web proper-noun list (1) or not on it (0)\n')


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def chime_words(data: bytes) -> list[str]:
    """The vocabulary at the end of the bundled Chime file (the layout `scripts/audit-bundled-data.py` checks)."""
    magic, version, vocab, _, _, n_vocab = struct.unpack_from('<4s5I', data)
    if magic != b'LTCF' or version != 1:
        raise ValueError('not a Chime model file')
    tokens = data[-4 - n_vocab:-4].decode('utf-8').splitlines()
    if len(tokens) != vocab:
        raise ValueError('Chime vocabulary mismatch')
    return tokens


def extract(raw: Path) -> str:
    """The extract's text, from the two source lists under `raw`."""
    pins = json.loads((SOURCES / 'sources.json').read_text(encoding='utf-8'))
    data = {}
    for key in ('soda-speaker-names', 'c4-proper'):
        pin = pins['sources'][key]
        data[key] = (raw / pin['file']).read_bytes()
        if sha256(data[key]) != pin['sha256']:
            raise ValueError(f"{pin['file']} is not the pinned file; review sources.json before rebuilding")
    model = MODEL.read_bytes()
    if sha256(model) != pins['chime']['sha256']:
        raise ValueError('cifg_int8.bin is not the model sources.json names; the list is cut to its words')
    counts: dict[str, int] = {}
    for line in data['soda-speaker-names'].decode('utf-8').splitlines():
        name, count = line.split('\t')
        counts[name.lower()] = max(counts.get(name.lower(), 0), int(count))
    proper = set(data['c4-proper'].decode('utf-8').splitlines())
    words = set(chime_words(model))
    rows = sorted((word, counts[word], int(word in proper), int(word + "'s" in words),
                   '-' if word + 's' not in words else str(int(word + 's' in proper)))
                  for word in words if word in counts)
    return HEADER + ''.join('\t'.join(map(str, row)) + '\n' for row in rows)


def names_of(text: str) -> list[str]:
    """The names the extract lists by the rule, less ORDINARY_WORDS, in the extract's order."""
    return [row[0] for row in rows_of(text)
            if int(row[1]) >= MIN_COUNT and row[2] == '1' and row[0] not in NOT_NAMES and row[0] not in ORDINARY_WORDS]


def rows_of(text: str) -> list[list[str]]:
    rows = [line.split('\t') for line in text.splitlines() if line and not line.startswith('#')]
    if any(len(row) != 5 for row in rows) or [row[0] for row in rows] != sorted({row[0] for row in rows}):
        raise ValueError('the extract is not five columns, sorted and unique')
    return rows


def build(text: str) -> bytes:
    """The asset, from the extract's text: the names, and the possessive and s forms of each that Chime has."""
    names = set(names_of(text))
    forms = set()
    for word, _, _, possessive, plural in rows_of(text):
        if word not in names:
            continue
        if possessive == '1':
            forms.add(word + "'s")
        if plural == '1':
            forms.add(word + 's')
    # A form is never a word this file leaves off on purpose.
    listed = sorted(names | (forms - NOT_NAMES - ORDINARY_WORDS))
    if any(word != word.lower() or word != word.strip() or not word or '\t' in word for word in listed):
        raise ValueError('the extract holds a word that is not plain lowercase')
    return ''.join(word + '\n' for word in listed).encode('utf-8')


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    parser.add_argument('--extract', type=Path, metavar='DIR', help='rewrite candidates.tsv from the two source lists under DIR')
    parser.add_argument('--check', action='store_true', help='fail when the asset (or, with --extract, the extract) differs')
    args = parser.parse_args(argv)
    if args.extract:
        text = extract(args.extract)
        if args.check:
            if EXTRACT.read_text(encoding='utf-8') != text:
                parser.exit(1, 'candidates.tsv differs from what the source lists make.\n')
            print(f'candidates.tsv matches the pinned source lists; {len(rows_of(text))} Chime words are SODA speaker names.')
        else:
            EXTRACT.write_text(text, encoding='utf-8', newline='\n')
    data = build(EXTRACT.read_text(encoding='utf-8'))
    words = set(chime_words(MODEL.read_bytes()))
    if any(name not in words for name in data.decode('utf-8').split()):
        raise ValueError('a listed name is not one of the bundled Chime model\'s words')
    count = len(data.splitlines())
    names = len(names_of(EXTRACT.read_text(encoding='utf-8')))
    summary = f'{count} lines ({names} names and {count - names} of their possessive and s forms), all of them Chime words'
    if args.check:
        if ASSET.read_bytes() != data:
            parser.exit(1, 'expand_names_en.txt differs from what candidates.tsv makes.\n')
        print(f'expand_names_en.txt matches candidates.tsv; {summary}.')
    else:
        ASSET.write_bytes(data)
        print(f'{summary} -> {ASSET.relative_to(ROOT)} (SHA-256 {sha256(data)})')
    return 0


if __name__ == '__main__':
    sys.exit(main())
