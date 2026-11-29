"""Create word fingerprints from the English text dump for known dialogue subtitle keys."""
import argparse
import csv
import gzip
import hashlib
import io
import json
from pathlib import Path
import re
import struct
import unicodedata
from zipfile import ZipFile

TAGS = re.compile(r"<[^<>]{0,40}>")
CONTRACTIONS = dict(whats="what's", dont="don't", wont="won't", cant="can't", thats="that's",
                    youre="you're", aint="ain't", isnt="isn't", didnt="didn't", couldnt="couldn't",
                    ive="i've", youve="you've", weve="we've")
WORDS = re.compile(r"\b(" + "|".join(CONTRACTIONS) + r")\b")


def canonical(text):
    normalized = unicodedata.normalize("NFD", unicodedata.normalize("NFKC", TAGS.sub(" ", text)).lower())
    return " ".join("".join(char if unicodedata.category(char)[0] in "LN" else " "
                            for char in normalized if unicodedata.category(char)[0] != "M").split())


def spoken(text):
    text = text.lower().translate(str.maketrans("’‘ʼ", "'''"))
    text = re.sub(r"\b([a-z]+) (n t|nt)\b", r"\1n't", text)
    text = WORDS.sub(lambda m: CONTRACTIONS[m[0]], text)
    text = re.sub(r"\b(can't|cannot)\b", "can not", text)
    text = re.sub(r"\bwon't\b", "will not", text)
    for before, after in (("n't", " not"), ("'re", " are"), ("'ve", " have"), ("'m", " am"), ("'ll", " will")):
        text = text.replace(before, after)
    for before, after in (("gonna", "going to"), ("gotta", "got to"), ("wanna", "want to")):
        text = re.sub(r"\b" + before + r"\b", after, text)
    return canonical(text).split()


def fnv1a(word):
    result = 0x811C9DC5
    for value in word.encode("utf-8"):
        result = ((result ^ value) * 0x01000193) & 0xFFFFFFFF
    return result


def build(baseline, english, output):
    with ZipFile(baseline) as apk:
        asset, = [name for name in apk.namelist() if name.startswith("assets/gta-6-personal-conversations-")]
        with ZipFile(io.BytesIO(apk.read(asset))) as archive:
            expected = {bytes.fromhex(row["subtitleKey"]) for name in archive.namelist() if name.startswith("texts/")
                        for row in json.loads(archive.read(name)) if row.get("type") == "dialogue" and row.get("subtitleKey")}
    found = {}
    with ZipFile(english) as source:
        table, = [name for name in source.namelist() if name.endswith("/all_rows.tsv")]
        with source.open(table) as data:
            reader = csv.DictReader(io.TextIOWrapper(data, encoding="utf-8-sig"), delimiter="\t")
            for row in reader:
                if row["category"] != "dialogue" or not row["en"]:
                    continue
                text = row["en"]
                key = hashlib.sha256(canonical(text).encode("utf-8")).digest()[:8]
                if key in expected and key not in found:
                    tokens = spoken(text)
                    if 4 <= len(tokens) <= 70:
                        found[key] = tuple(fnv1a(word) for word in tokens)
    if len(found) < 10_000:
        raise ValueError("The supplied English text dump does not match the mission archive")
    with output.open("wb") as dest, gzip.GzipFile(fileobj=dest, mode="wb", mtime=0, filename="", compresslevel=9) as gzip_file:
        gzip_file.write(struct.pack(">I", len(found)))
        for key, tokens in sorted(found.items()):
            gzip_file.write(key + struct.pack(f">B{len(tokens)}I", len(tokens), *tokens))
    return len(found)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("baseline", "english", "output"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    print(f"Indexed {build(args.baseline, args.english, args.output)} distinct dialogues")
