"""Builds app/src/main/assets/fonts/GoogleSansFlex-Rounded.ttf, the key label font.

Starts from the variable Google Sans Flex in google/fonts (OFL, no reserved font name):
    curl -o GSF.ttf 'https://raw.githubusercontent.com/google/fonts/main/ofl/googlesansflex/GoogleSansFlex%5BROND,opsz,slnt,wdth,wght%5D.ttf'
    pip install fonttools
    python3 tools/build_font.py GSF.ttf

Pins roundness to 100, width to 100 and slant to 0, keeps weight 400-700 and optical
size 10-32 variable, and keeps only Latin, punctuation and the symbols on the keyboard.
Characters it drops fall back to the system font.
"""
import sys
from pathlib import Path

from fontTools import subset
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer

OUT = Path(__file__).resolve().parent.parent / "app/src/main/assets/fonts/GoogleSansFlex-Rounded.ttf"

UNICODES = [
    *range(0x20, 0x7F),      # Basic Latin
    *range(0xA0, 0x180),     # Latin-1 and Latin Extended-A (the accent popups)
    0x0394, 0x03A9, 0x03C0,  # Δ Ω π
    *range(0x2000, 0x2070),  # General Punctuation (• … – — ‘ ’ “ ”)
    *range(0x20A0, 0x20C1),  # currency
    0x2116, 0x2122, 0x2190, 0x2191, 0x2192, 0x2193,
    0x2202, 0x2206, 0x220F, 0x2211, 0x2212, 0x2215, 0x2219, 0x221A, 0x221E,
    0x222B, 0x2248, 0x2260, 0x2264, 0x2265,
]


def main(src: str) -> None:
    font = TTFont(src, lazy=False)
    opts = subset.Options()
    opts.layout_features = ["*"]
    opts.name_IDs = ["*"]
    opts.notdef_outline = True
    sub = subset.Subsetter(opts)
    sub.populate(unicodes=UNICODES)
    sub.subset(font)  # before instancing: the other order trips over glyphs gvar no longer has
    font = instancer.instantiateVariableFont(
        font, {"ROND": 100, "wdth": 100, "slnt": 0, "wght": (400, 700), "opsz": (10, 32)}
    )
    OUT.parent.mkdir(parents=True, exist_ok=True)
    font.save(OUT)
    print(f"{OUT}: {OUT.stat().st_size // 1024} KB, axes",
          [(a.axisTag, a.minValue, a.maxValue) for a in font["fvar"].axes])


if __name__ == "__main__":
    main(sys.argv[1])
