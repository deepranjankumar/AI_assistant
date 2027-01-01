#!/usr/bin/env python3
"""Builds core/src/main/resources/english-in-hindi.tsv: how common English words sound, written in Devanagari.

The Hindi voice says English words written in Latin letters badly ("meeting" comes out as "मीत") and the same
words written in Devanagari well ("मीटिंग"). The app therefore rewrites English words for speech only, from
this table. The sounds come from the CMU Pronouncing Dictionary (BSD licence, see THIRD_PARTY.md); a
word-frequency list only chooses which words are kept and is not copied into the table. Words that Hindi
speakers say differently from the dictionary's American sounds are listed by hand in
english_in_hindi_by_hand.tsv and win over the dictionary.

    python3 english_in_hindi.py cmudict.dict count_1w.txt english_in_hindi_by_hand.tsv out.tsv [how-many-words]
"""
import re
import sys

CONSONANTS = {
    "B": "ब", "CH": "च", "D": "ड", "DH": "द", "F": "फ़", "G": "ग", "HH": "ह", "JH": "ज", "K": "क", "L": "ल",
    "M": "म", "N": "न", "P": "प", "R": "र", "S": "स", "SH": "श", "T": "ट", "TH": "थ", "V": "व", "W": "व",
    "Y": "य", "Z": "ज़", "ZH": "ज़",
}
# sound -> (letter at the start of a syllable, sign after a consonant)
VOWELS = {
    "AA": ("आ", "ा"), "AE": ("ऐ", "ै"), "AH": ("अ", ""), "AO": ("ऑ", "ॉ"), "AW": ("आउ", "ाउ"),
    "AY": ("आइ", "ाइ"), "EH": ("ए", "े"), "EY": ("ए", "े"), "IH": ("इ", "ि"), "IY": ("ई", "ी"),
    "OW": ("ओ", "ो"), "OY": ("ऑइ", "ॉइ"), "UH": ("उ", "ु"), "UW": ("ऊ", "ू"),
}
HALANT = "्"
DOT = "ं"
# A nasal before one of these is written as the dot above the line, as Hindi does.
AFTER_DOT = {"T", "D", "CH", "JH", "K", "G", "S", "Z", "TH"}


def letter_groups(word):
    """The runs of vowel letters that are sounded, in order: "payment" -> ["ay", "e"]."""
    # A y or w after a vowel belongs to it ("ay", "ew") unless a vowel follows ("player", "power").
    groups = [m.group() for m in re.finditer(r"[aeiou]+(?:[yw](?![aeiou]))?|(?<!^)y(?![aeiou])", word)]
    silent_last = re.search(r"[^aeiou]e$", word) and not re.search(r"[^aeiou]le$", word)
    if len(groups) > 1 and silent_last:
        groups.pop()                                         # "time"; but the end of "possible" is sounded
    return groups


def devanagari(word, said):
    """[word] written in Devanagari from its sounds (CMU names with stress marks)."""
    names = [re.sub(r"\d", "", s) for s in said]
    stress = [int(s[-1]) if s[-1].isdigit() else -1 for s in said]
    groups = letter_groups(word)
    sounded = [i for i, s in enumerate(names) if s in VOWELS or s == "ER"]
    written = dict(zip(sounded, groups)) if len(groups) == len(sounded) else {}

    flat = []                                                # (sound, stress, the letters it is written with)
    for i, s in enumerate(names):
        g = written.get(i, "")
        if s == "ER":                                        # "bird" is B ER D: the consonant's own vowel, then र
            flat.append(("AH", 1, ""))
            flat.append(("R", -1, ""))
        elif s == "UW" and i > 0 and names[i - 1] in ("N", "D", "T") and g in ("u", "ew", "ue", "eu") \
                and not (i > 1 and names[i - 2] == "S"):
            flat.append(("Y", -1, ""))                       # new, due, tune: said with a य in India
            flat.append((s, stress[i], g))
        else:
            flat.append((s, stress[i], g))

    out = []
    n = len(flat)
    after_consonant = False          # the last thing written is a consonant that still needs its vowel
    for i, (s, st, g) in enumerate(flat):
        nxt = flat[i + 1][0] if i + 1 < n else None
        nxt2 = flat[i + 2][0] if i + 2 < n else None
        last = i == n - 1
        if s in VOWELS:
            start, sign = VOWELS[s]
            glide = None
            r_closes = nxt == "R" and (nxt2 is None or nxt2 not in VOWELS)
            if s == "AH" and last and n > 2:
                start, sign = "आ", "ा"                      # data, camera, India
            elif s == "AH" and st == 0 and g == "i":
                start, sign = "इ", "ि"                      # capital, credit, family
            elif s == "AH" and st == 0 and g == "e" and ((nxt == "T" and nxt2 is None) or (nxt == "N" and nxt2 in ("T", "D", "S"))):
                start, sign = "ए", "े"                      # market, payment, conference
            elif s == "AA" and g.startswith("o"):
                start, sign = "ऑ", "ॉ"                      # project, stop, sorry
            elif s == "AY" and last:
                start, sign = "आई", "ाई"                    # apply, buy
            elif s == "OY" and last:
                start, sign = "ऑय", "ॉय"
            elif s == "IY" and nxt in VOWELS:
                start, sign, glide = "इ", "ि", "य"          # India, media, radio
            elif s == "IY" and st == 0 and not last and g == "e":
                start, sign = "इ", "ि"                      # report, review, reminder
            elif s in ("IH", "IY") and r_closes:
                start, sign, glide = "इ", "ि", "य"          # here, clear, engineer
            elif s == "EH" and r_closes:
                glide = "य"                                  # share, care, software
            elif s == "UH" and nxt == "R":
                start, sign = "ऊ", "ू"                      # tour, secure
            elif s == "EY" and nxt in VOWELS:
                glide = "य"                                  # player
            elif s == "AY" and nxt == "AH":
                start, sign, glide = "आ", "ा", "य"          # client, trial, fire
            elif s == "AW" and nxt == "AH":
                start, sign, glide = "आ", "ा", "व"          # power, hour
            out.append(sign if after_consonant else start)
            after_consonant = False
            if glide:
                out.append(glide)
                after_consonant = not r_closes               # in "here" the य keeps its own vowel before र
        else:
            if after_consonant:
                out.append(HALANT)
            if s == "NG":
                out.append(DOT)
                after_consonant = False
                if nxt not in ("K", "G"):
                    out.append("ग")
                    after_consonant = True
            elif out and not after_consonant and ((s == "N" and nxt in AFTER_DOT) or (s == "M" and nxt in ("P", "B"))):
                out.append(DOT)
                after_consonant = False
            else:
                out.append(CONSONANTS[s])
                after_consonant = True
    return "".join(out)


def main():
    cmu, counts, by_hand, target = sys.argv[1:5]
    keep = int(sys.argv[5]) if len(sys.argv) > 5 else 30000
    said = {}
    with open(cmu, encoding="utf-8") as f:
        for line in f:
            line = line.split("#")[0].strip()
            if not line:
                continue
            word, *sounds = line.split()
            if not re.fullmatch(r"[a-z]+", word):            # other ways of saying a word are "word(2)"; the first is kept
                continue
            said.setdefault(word, sounds)
    table = {}
    with open(counts, encoding="utf-8") as f:
        for line in f:
            word = line.split("\t")[0].strip().lower()
            if len(word) < 2 or word not in said:
                continue
            table[word] = devanagari(word, said[word])
            if len(table) >= keep:
                break
    hand = 0
    with open(by_hand, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            word, hindi = line.split("\t")
            table[word.lower()] = hindi
            hand += 1
    with open(target, "w", encoding="utf-8") as f:
        for word in sorted(table):
            f.write(f"{word}\t{table[word]}\n")
    print(f"{len(table)} words written to {target}, {hand} of them by hand")


if __name__ == "__main__":
    main()
