"""Builds app/src/main/assets/emoji.txt from Unicode's emoji-test.txt.

One line per category: "<name>\t<icon>\t<emoji> <emoji> ...". Only fully-qualified emoji, without
skin-tone variants. The keyboard hides any the phone's font can't draw.

    curl -O https://www.unicode.org/Public/emoji/16.0/emoji-test.txt
    python3 tools/build_emoji.py emoji-test.txt app/src/main/assets/emoji.txt
"""
import sys

ICONS = {
    "Smileys & Emotion": "😀", "People & Body": "👋", "Animals & Nature": "🐻",
    "Food & Drink": "🍔", "Travel & Places": "🚗", "Activities": "⚽", "Objects": "💡",
    "Symbols": "❤️", "Flags": "🏳️",
}
TONES = {0x1F3FB, 0x1F3FC, 0x1F3FD, 0x1F3FE, 0x1F3FF}

def main(src, dst):
    groups = {}
    order = []
    group = None
    for line in open(src, encoding="utf-8"):
        if line.startswith("# group:"):
            group = line.split(":", 1)[1].strip()
            continue
        if not line.strip() or line.startswith("#") or group == "Component":
            continue
        codes, rest = line.split(";", 1)
        if not rest.strip().startswith("fully-qualified"):
            continue
        cps = [int(c, 16) for c in codes.split()]
        if any(c in TONES for c in cps):
            continue
        if group not in groups:
            groups[group] = []
            order.append(group)
        groups[group].append("".join(chr(c) for c in cps))
    with open(dst, "w", encoding="utf-8") as f:
        for g in order:
            f.write(f"{g}\t{ICONS.get(g, groups[g][0])}\t{' '.join(groups[g])}\n")
    print({g: len(groups[g]) for g in order})

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
