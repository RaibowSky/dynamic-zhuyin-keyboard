"""Build app/src/main/assets/sentence_model.bin, the scores used to pick a whole sentence.

Input: the bundled dictionary (which words exist), McBopomofo phrase.occ (MIT),
tools/data/sentence_corpus.txt.gz (short Taiwanese clauses) and tools/data/0c_word_pairs.tsv.gz
(word-pair counts from everyday Taiwanese writing). Sources: tools/data/README.md.
Output holds counts turned into scores only, no sentences. Run again after changing any input.
"""
import collections
import gzip
import hashlib
import math
import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DICTIONARY = ROOT / "app/src/main/assets/zhuyin_cedict.tsv"
OCCURRENCES = ROOT / "tools/data/mcbopomofo_phrase.occ"
CORPUS = ROOT / "tools/data/sentence_corpus.txt.gz"
PAIRS = ROOT / "tools/data/0c_word_pairs.tsv.gz"
TARGET = ROOT / "app/src/main/assets/sentence_model.bin"

SCALE = 256          # scores are natural-log units * 256 in a signed 16-bit value
OCC_SHARE = 0.1      # share of the general word counts; the rest comes from the corpus
DISCOUNT = 0.5
MIN_PAIR = 2         # word pairs seen once are left out; character pairs are all kept
PAIR_WEIGHT = 3.0    # words in the 0c counts, after scaling, per word of our own clauses
PAIR_MIN = 1000      # 0c pairs seen less often are left out
PAIR_GAIN = 1.0      # and so are those the rest of the model already predicts this well (log units)
PAIR_SMOOTH = 1.0
PAIR_CAP = 6.0
START, END = "^", "$"


def fnv(text, value=0x811C9DC5):
    for unit in struct.unpack(f"<{len(text.encode('utf-16-le')) // 2}H", text.encode("utf-16-le")):
        value = ((value ^ unit) * 0x01000193) & 0xFFFFFFFF
    return value


def signed(value):
    return value - (1 << 32) if value >= 1 << 31 else value


def segment(text, words, cost):
    size = len(text)
    best = [(0.0, 0)] + [(1e9, 0)] * size
    for start in range(size):
        for end in range(start + 1, min(size, start + 8) + 1):
            word = text[start:end]
            if end > start + 1 and word not in words:
                continue
            total = best[start][0] + cost(word)
            if total < best[end][0]:
                best[end] = (total, start)
    result, end = [], size
    while end:
        start = best[end][1]
        result.append(text[start:end])
        end = start
    return result[::-1]


def expected_adjust(seen, expected):
    prior = PAIR_SMOOTH * expected / (expected + 1)
    return max(-PAIR_CAP, min(PAIR_CAP, math.log((seen + prior + .05) / (expected + prior + .05))))


def table(rows):
    """Sorted int keys, then their 16-bit scores."""
    rows = sorted(rows.items())
    clamp = lambda value: max(-32768, min(32767, round(value * SCALE)))
    return (struct.pack(">i", len(rows)) + struct.pack(f">{len(rows)}i", *(key for key, _ in rows)) +
            struct.pack(f">{len(rows)}h", *(clamp(value) for _, value in rows)))


def load_pairs():
    """0c counts of words, of word pairs, and of characters meeting between words."""
    single, pair, joined = {}, {}, {}
    with gzip.open(PAIRS, "rt", encoding="utf-8") as rows:
        for row in rows:
            *key, count = row.rstrip("\n").split("\t")
            if len(key) == 1:
                single[key[0]] = int(count)
            elif key[0] == "~":
                joined[key[1]] = int(count)
            else:
                pair[tuple(key)] = int(count)
    single[END] = sum(count for (_, right), count in pair.items() if right == END)
    return single, pair, joined


def main():
    words = set()
    for line in DICTIONARY.open(encoding="utf-8"):
        if not line.startswith("#") and "\t" in line:
            words.update(line.rstrip("\n").split("\t")[1].split(" "))
    occ = {}
    for line in OCCURRENCES.open(encoding="utf-8"):
        parts = line.split()
        if len(parts) == 2:
            occ[parts[0]] = int(parts[1])
    occ_total = sum(occ.values())
    general = lambda word: -math.log((occ.get(word, 0) + .3) / occ_total)

    single, pair = collections.Counter(), collections.Counter()
    with gzip.open(CORPUS, "rt", encoding="utf-8") as corpus:
        for clause in corpus:
            parts = [START] + segment(clause.strip(), words, general) + [END]
            single.update(parts)
            pair.update(zip(parts, parts[1:]))
    own_chars = {left[-1] + right[0] for left, right in pair} | {
        word[index:index + 2] for word in single for index in range(len(word) - 1)}
    more_single, more_pair, more_chars = load_pairs()
    scale = PAIR_WEIGHT * sum(single.values()) / sum(more_single.values())
    for word, count in more_single.items():
        single[word] += count * scale
    total = sum(single.values())

    chars = collections.Counter()
    for (left, right), count in pair.items():
        if left != START and right != END:
            chars[left[-1] + right[0]] += count
    for both, count in more_chars.items():
        chars[both] += count * scale
    for word, count in single.items():
        for index in range(len(word) - 1):
            chars[word[index:index + 2]] += count
    lefts, rights = collections.Counter(), collections.Counter()
    for both, count in chars.items():
        lefts[both[0]] += count
        rights[both[1]] += count
    char_total = sum(chars.values())

    cost = lambda word: -math.log(OCC_SHARE * (occ.get(word, 0) + .3) / occ_total +
                                  (1 - OCC_SHARE) * single.get(word, 0) / total)

    def char_fit(both):
        return expected_adjust(chars.get(both, 0), lefts[both[0]] * rights[both[1]] / char_total)

    def worth_keeping(left, right, count):
        """Whether the pair is much likelier than the words and characters alone suggest."""
        joined = 0 if left == START or right == END else char_fit(left[-1] + right[0])
        return cost(right) - joined + math.log(count / single[left]) > PAIR_GAIN

    seen = {}
    for key in pair.keys() | more_pair.keys():
        ours, theirs = pair.get(key, 0), more_pair.get(key, 0)
        count = max(ours - DISCOUNT, 0) + scale * max(theirs - DISCOUNT, 0)
        if ours >= MIN_PAIR or theirs >= PAIR_MIN and worth_keeping(*key, count):
            seen[key] = count
    explained = collections.Counter()
    for (left, _), count in seen.items():
        explained[left] += count
    # The two sources split some words differently, so pairs can outnumber a word's own count.
    whole = {word: max(single[word], count * 1.02) for word, count in explained.items()}
    word_rows, clash = {}, 0
    for word in words | {END}:
        if word in occ or word in single:
            key = signed(fnv(word))
            clash += key in word_rows
            word_rows[key] = min(cost(word), word_rows.get(key, 1e9))
    backoff = {signed(fnv(word)): -math.log(1 - count / whole[word])
               for word, count in explained.items() if count > 0}
    pair_rows = {signed(fnv("\t" + right, fnv(left))): -math.log(count / whole[left])
                 for (left, right), count in seen.items()}
    char_key = lambda both: signed(ord(both[0]) << 16 | ord(both[1]))
    basic = lambda text: all(ord(char) < 0x10000 for char in text)
    char_rows = {char_key(both): expected_adjust(count, lefts[both[0]] * rights[both[1]] / char_total)
                 for both, count in chars.items() if basic(both) and (
                     both in own_chars or char_fit(both) - expected_adjust(
                         0, lefts[both[0]] * rights[both[1]] / char_total) > PAIR_GAIN)}
    # log(share) of each character as the left and right half of a pair, for pairs never seen.
    half = math.log(char_total) / 2
    left_rows = {ord(char): math.log(count) - half for char, count in lefts.items() if basic(char)}
    right_rows = {ord(char): math.log(count) - half for char, count in rights.items() if basic(char)}

    data = b"ZSM1" + struct.pack(">f", -math.log(OCC_SHARE * .3 / occ_total))
    for rows in (word_rows, backoff, pair_rows, char_rows, left_rows, right_rows):
        data += table(rows)
        print(len(rows), end=" ")
    TARGET.write_bytes(data)
    print(f"rows, {clash} word key clashes, {len(data)} bytes, SHA-256 {hashlib.sha256(data).hexdigest()}")


if __name__ == "__main__":
    main()
