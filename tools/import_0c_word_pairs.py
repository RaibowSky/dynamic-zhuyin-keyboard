"""Build tools/data/0c_word_pairs.tsv.gz from the 0c-ime-data word-pair statistics.

Only the two files Funmula collected itself (0c_collect-ns and 0c_collect-ss, CC BY-SA 4.0)
are used. They list P(word | previous) for pairs seen at least twice, so a word's rarest pair
gives back its count (2 / P) and every other pair's count. Kept: words in our dictionary, and
pairs seen MIN_PAIR times or more. Rows starting with "~" total, over all pairs, how often one
word's last character meets the next word's first. Source and license: tools/data/README.md.

Usage: python tools/import_0c_word_pairs.py <folder holding the two .tsv files>
"""
import collections
import gzip
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DICTIONARY = ROOT / "app/src/main/assets/zhuyin_cedict.tsv"
TARGET = ROOT / "tools/data/0c_word_pairs.tsv.gz"
FILES = ("0c_collect-ns.tsv", "0c_collect-ss.tsv")
MIN_PAIR = 300
MIN_WORD = 5
MIN_CHARS = 50
MARKS = {"<s>": "^", "</s>": "$"}   # start and end of a clause


def main():
    words = set(MARKS)
    for line in DICTIONARY.open(encoding="utf-8"):
        if not line.startswith("#") and "\t" in line:
            words.update(line.rstrip("\n").split("\t")[1].split(" "))
    lowest, rows = {}, []
    for name in FILES:
        with (Path(sys.argv[1]) / name).open(encoding="utf-8") as source:
            for line in source:
                if line.startswith("#"):
                    continue
                left, right, share = line.rstrip("\n").split("\t")
                share = float(share)
                if share < lowest.get(left, 2):
                    lowest[left] = share
                if left in words and right in words:
                    rows.append((left, right, share))
    count = {word: 2 / share for word, share in lowest.items()}
    mark = lambda word: MARKS.get(word, word)
    lines = [f"{mark(word)}\t{round(n)}" for word, n in count.items() if word in words and n >= MIN_WORD]
    lines += [f"{mark(left)}\t{mark(right)}\t{round(share * count[left])}"
              for left, right, share in rows if share * count[left] >= MIN_PAIR]
    chars = collections.Counter()
    for left, right, share in rows:
        if left not in MARKS and right not in MARKS and share * count[left] >= MIN_WORD:
            chars[left[-1] + right[0]] += share * count[left]
    lines += [f"~\t{both}\t{round(n)}" for both, n in chars.items() if n >= MIN_CHARS]
    text = "\n".join(sorted(lines)) + "\n"
    TARGET.write_bytes(gzip.compress(text.encode("utf-8"), 9, mtime=0))
    print(f"wrote {TARGET}: {len(lines)} rows, {TARGET.stat().st_size} bytes")


if __name__ == "__main__":
    main()
