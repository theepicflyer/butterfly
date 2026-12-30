# decoder: swipes and taps to words

Pure Kotlin, no Android dependencies, so it runs fast in JVM unit tests. Coordinates are in key units (1 = one key width or one row height), not pixels.

## Files

- `GestureDecoder.kt`: swipe decoding. Two or more strokes means two thumbs. For each word, a depth-first search assigns every letter to a stroke (`search`/`evaluate`): a stroke may take letters on its own half (`KeyGeometry.SIDE` of its start key), or letters on the other half that its path passes within `crossRadius` of (cost `crossWeight` each). Each stroke's first and last letters must be in its start/end masks; assignments whose letters are wildly out of time order (`orderSlackMs`) are skipped. Each stroke is compared with the ideal path through its letters by DTW, plus endpoint and corner terms, combined with the frequency prior. The top `rerank` candidates are re-ranked with thumb timing ("from" vs "form"), which can also pick a different assignment. Tunables are in `GestureDecoder.Params`.
- `TapCorrector.kt`: corrections for tapped words, from tap positions.
- `Respeller.kt`: other spellings for a word already in the text, where no tap positions are left (the cursor put in a word, see `ime/CLAUDE.md`). Weighted edit distance (OSA: letter added, dropped, replaced, two swapped), cheaper for a neighboring QWERTY key (0.7), a doubled letter too many (0.6) or one left out of a double (0.8), a swap (0.8), or the same letters in another form (0.3, "dont" → "don't"). At most 1 edit for 3-4 letters, 2 above; none under 3 letters. Ranked by prior − 5 nats per edit. On the full dictionary (Python port): "especiallly" → especially, "recieve" → receive, "thier" → their, "becuase" → because, "helko" → hello.
- `TypoFixer.kt`: what replaces a tapped word the dictionary lacks, and the fixes the bar offers. Puts `TapCorrector` (a neighboring key) and `Respeller` (a letter swapped, left out or added: 6 nats per edit, one edit, two from 7 letters) on one scale and compares them with the chance that the word is meant as typed (`unknownPrior`, by length). Before 0.20 any same-length word near enough won, however unlikely. See "Tapped typos".
- `Lexicon.kt`: the dictionary (`assets/words_en.txt`, built by `tools/build_dictionary.py`), learned words, blocked words, completions. One entry per lowercase word; `display` is the form committed, `baseDisplay` the file's case ("Claude", "iPhone"), which "Forget learned words" goes back to. Entries are never removed, so `Entry.index` stays valid; it indexes the language model's per-word arrays. A word added later is put into the sorted and by-length indexes in place: rebuilding them took 35-45 ms on a desktop JVM, on the main thread, at the key press after each newly learned word.
- Context: `GestureDecoder.decode`, `TapCorrector.correct`/`score` and `Lexicon.completions` take an optional `context`, priors from the language model indexed like the lexicon (see `lm/CLAUDE.md`). `Lexicon.prior(i, context)` uses it for the entries it covers (learned words added since keep their frequency) and adds the user boost either way. Null means word frequency, as before.
- `NextWords.kt`: next-word suggestions. A table of up to 8 next words per word with P(next | word) (`assets/bigrams_en.txt`, built by `tools/build_bigrams.py` from web text: formal, and "it's"/"I'll" have nothing because the source has no apostrophes), plus pairs the user typed, which add n / (N + 2): typed once beats all but the strongest table pairs ("thank you" is 0.67). Not used to rank swipes or corrections. With the language model, `predict` takes its word probabilities instead of the table (the user's pairs still add), and works without a previous word.
- `TouchOffsets.kt`: where this person's thumbs land on each key, learned from swiped words they kept, one table per layout (key centers relative to Q, so the number row and screen width share one). The IME decodes with `apply(geometry)`, which moves each key center by its learned offset. It learns the start and end of each stroke against the first and last letter that stroke swiped: on the split layout per half (a thumb's letters are those on its half), on the full layout from one-finger words only. A key's mean is pulled toward its half's mean while it has few samples (`PER_KEY` 3), the half's toward zero (`PER_HALF` 5); counts are capped (40 per key, 200 per half), so old samples fade; shifts are clamped to a key; samples over 1.5 keys off are skipped. One row moves x only. Replay (`RecordedSwipesTest.learningWhereThumbsLand`, learning only from earlier swipes whose word was in the top three), with lm-3 at the old 0.75 `endpointMargin`: 82.9% → 87.8% of 556 (at 0.9: 84.5% → 89.4%). By group: split 2026-12-11 73.0 → 87.4% (row stagger off; the right thumb landed about 0.4 key right, 0.9 on H, where staggered keys would be); folded 2026-12-04 78.8 → 86.3; split 2026-12-04 89.5 → 91.2; folded 2026-12-11 88.4 → 87.1. Variants tried on the same replay:
  - Half-level only: 86.2%.
  - Scaling the shift down: 0.7 gave 86.7%, 0.5 gave 86.2%; the folded loss went away, but split gained less.
  - Separate tables for one-finger and two-thumb words, with two-thumb words learned on the full layout too: 86.0–86.2%.
  - Shift clamped to 0.5 key: 87.1%.
  - A fixed shift of the right half by the Dec 11 mean, with no learning: +3.7 points on Dec 11 but −5.8 on Dec 4. That is why the shift is learned, not fixed.
- `KeyGeometry.kt`: letter key centers and which half each letter is on. `rowY` is set when every letter is on one row (the one-row layout); then `GestureDecoder` and `TapCorrector` move touches onto that row (`onRow`), so only x counts. Detected from the geometry, so recordings replay without a flag.
- Seam keys (`KeyGeometry.SEAM`, `altX`/`altY`): split, each half has a second key for the other half's letters next to the gap, one step past its own edge along the row: Y H B on the left (T+(T−R), G+(G−F), V+(V−C)), T G V on the right (Y−(U−Y), and so on), as on an iPad's split keyboard; Gboard's split has a "duplicated keys" toggle for G and V. Not on one row, nor when the halves are under 4 keys apart. Derived from the 26 centers, so recordings replay with them and no format change. Why: the owner's left thumb typed B just past V (4 of 39 split B words, Dec 11: "be" → "verse", "better" → "verge", "bread" → "verses" in the checked-in recording, one in the everyday one; the right thumb typed T once, in the everyday recording), from a Lily58 desktop split whose left half ends at T G B and right half starts at Y H N. `GestureDecoder` picks per stroke which of a letter's two keys it uses (`chooseKeys`: the second if the path comes `altMargin` 0.5 key nearer to it; a finger crossing the gap passes over the second key on its way to the first). A second key costs `seamWeight` 0.5 a letter and, like a crossing, must be on the path. `TouchOffsets` learns second keys apart (`^b` lines in its save). `dist` and `sideAt` count both keys, so taps on them correct like any. Replay of all 1788 recordings with lm-3 and learned offsets (the everyday file included): 82.4% → 82.6% top-1; won "be", "better", "that" and one everyday word (the right thumb's T), lost one everyday word (a left stroke that ended between G and H' read with H'); "bread" still missed (a sloppy path), as did the everyday B word (its N never swiped). Simulated split: one word of 1200 changed ("five" → "fibre": a noisy V read as the left B). `seamWeight` 0 to 1 and `altMargin` 0.25 to 1 made no difference on the recordings.

## One-row letters

- Same `Params` as the other layouts: a grid over sigma, lm, endpoint, corner and length weights moved simulated one-row accuracy by a point or two at most. Tighter endpoint margin (0.5) halved decode time but cost 4-5 points top-3; one row stays at the default 0.75, about 7-15 ms per word on a desktop JVM (more words pass the start/end masks in 1D).
- Simulated numbers (`DecoderAccuracyTest.oneRowLayouts`, posSd 0.28 as elsewhere): two thumbs split 78% top-1 on common words, one finger folded 63%, two thumbs folded 76%. Two thumbs beat one finger: the interleaving carries information a 1D path lacks.
- Taps: `TapCorrector.rowSigma` 0.3 (vs 0.45), and the IME replaces a tapped real word when a correction beats it by `ONE_ROW_MARGIN` (2 nats). Without the tighter sigma a precise "nut" became "but". Learned words get a prior boost, so a word typed on purpose a few times stops being replaced.
- Ideas not tried: a speed term (fingers slow at letters in the middle of a straight run, which DTW on arc length ignores).

## Tapped typos (Dec 30 2026)

- Simulated slips in common words, tapped with 0.18 key of scatter, by the letters typed; "unknown" are 400 words per length that wordfreq has and the dictionary doesn't (names, acronyms). Fixed right, before 0.20 → now:

  | Letters | Swapped | Left out | Extra | Neighbor key | Unknown changed |
  |---|---|---|---|---|---|
  | 3 | 4 → 81% | 0 → 19% | | 92 → 92% | 65 → 30% |
  | 4 | 6 → 79% | 0 → 23% | 0 → 82% | 92 → 88% | 60 → 41% |
  | 5 | 13 → 78% | 0 → 49% | 0 → 84% | 95 → 94% | 53 → 35% |
  | 6 | 17 → 91% | 0 → 68% | 0 → 80% | 99 → 99% | 37 → 30% |
  | 7+ | 16 → 95% | 0 → 81% | 0 → 88% | 100 → 99% | 12 → 12% |

- With the language model's priors on the collection phrases: swapped 97%, left out 80%, extra 95%, neighbor 99%, fewer unknown words changed than without. `unknownPrior` fits both scales.
- One row: edits rarely help (the letters read from taps are off anyway: swapped 20-28%), so mostly the unknown-word threshold matters there: unknown 4+ letters changed 54 → about 25%.
- The bar: fixes and completions in one list by score. The word being typed is among the two slots beside the typed letters 63% of the time after 2+ letters, against 20% when same-length corrections came first.
- 0.3 ms a word on a desktop JVM. `Lexicon.Entry.mask` (which letters a word has) skips most words before the edit distance.
- A word in the dictionary is never fixed (except on one row), so misspellings must stay out of it: "teh" was in (`NOT_WORDS` in `tools/build_dictionary.py`).

## Changing the decoder

- `RecordedSwipesTest` re-decodes the real swipes in `app/src/test/recordings/` on every test run and fails below `MIN_TOP1`. It's the main guard: real thumbs cross the middle, drift and mistime in ways the simulator doesn't. Each line has a `label` (the intended word, or null to skip). Check in only files from the collection screen (Settings → Collect test swipes, `CollectActivity`): they're labeled from the prompted phrase and hold nothing personal. The repo is public, so everyday recordings stay out. To add one: drop it in the folder and reset `MIN_TOP1` to just below the new combined score. Files so far: `collected-2026-12-04.jsonl` (137 swipes, 76.6% top-1) and `-2` (19, 94.7%). Check a new file's labels before adding it: where the top candidate equals the next or previous phrase word for several swipes in a row, the labels have slipped (see `RecordedSwipesTest.MIN_TOP1`).
- Also measure with `DecoderAccuracyTest` (simulated noisy swipes from `GestureSimulator`). The accuracy table below comes from it; update the table if the numbers move.
- Grid search over `Params`: `./gradlew :app:testDebugUnitTest --tests '*DecoderAccuracyTest.tune' -Dtune=true -Dgrid='sigma=0.3;lm=1.2|sigma=0.4' -i`. The `tune`, breakdown, timing and retrace helpers are skipped unless `-Dtune=true`.
- Real swipes with other settings: `ReplayTest` re-decodes a recording file or folder (`-Dreplay=/path/to/butterfly-swipes.jsonl`, or `-Dreplay=src/test/recordings` for the checked-in ones; relative paths start at `app/`) and takes `-Dgrid` like the tuner. Prefer real recordings over the simulator. It also prints what the phone showed (the top word kept), split by app version, layout and model, for recordings that say (`app`, `lm`, `ctx`, since 0.14.4).
- `ReplayTest -Dexplain='37:currency,chevy;90:chou'` prints each word's spatial cost, timing, and which stroke typed each letter, for recorded swipes by line number (or the `idx` field).
- Unlabeled recordings are noisy: for `deleted`, "retyped" is just the next word written within 30 s, which may be unrelated (a failed "the" was labeled "around"). That's why checked-in recordings carry a `label`.
- Decoding should stay a few ms per word on a desktop JVM.
- With the language model: `DecoderAccuracyTest.withContext` (the collection phrases, simulated, each word with the phrase before it) and `RecordedSwipesTest.recordedSwipesWithContext`. Both are skipped without the model package. `TuneLmTest` (`-Dtune=true`) grid-searches λ and the prior weight with the model.

## What real swipes showed (Dec 2026 recording, folded, 200 swipes)

- The owner's thumbs cross the middle a lot in folded mode: one thumb swipes T→H while the other taps E ("the"), or the right thumb reaches over for T ("that", H→T). The old fixed-half model made those words impossible, so only all-left-letter junk ("gte", "tge", "gta") was left. Letting strokes take other-half letters they pass (and dropping junk from the dictionary) took the hand-relabeled replay from 60% to 80% top-1 with no loss on simulated swipes.
- Timing is sloppy: a tap can land 40+ ms after the other thumb finished all its letters ("chou": C tapped after H-O-U). Keep the hard order check loose (`orderSlackMs` 400); the soft timing penalty does the ranking.
- Drift: a thumb rests on its last letter, then slides 0.5-2.5 keys toward the next letter before lifting, because the other thumb typed it ("of", "box", "per"). `driftCuts` offers the stroke cut at its last rest. Without restrictions this stole real final letters ("seems" -> "seem", "they" -> "the"), so a cut costs `driftFixed` + `driftWeight` per dropped key and is only allowed when the tail heads toward the next letter and another stroke types it. Trying the last 3 rests instead of 1 cost 0.6% on the simulator and fixed nothing real.
- Most remaining misses have letters missing from the strokes entirely (a thumb never reached the key), which no model can fix.

## Accuracy

Simulated noisy swipes (`DecoderAccuracyTest`), without the language model:

| | top-1 | top-3 |
|---|---|---|
| Two thumbs, split, common words | 93% | 98% |
| Two thumbs, split, random words from the top 10k | 86% | 96% |
| One finger, full layout, common words | 88% | 96% |
| One row, two thumbs, split, common words | 76% | 88% |
| One row, two thumbs, split, random words from the top 10k | 53% | 77% |
| One row, one finger, folded, common words | 68% | 83% |
| One row, two thumbs, folded, common words | 73% | 88% |

One-row numbers rest on 400 words each, so they move by 2 to 4 points when the dictionary changes which words are drawn. To judge a dictionary change, decode the same swipes with both: the 343 words added in 0.20 changed no top word in 6,000 swipes.

Tapped words on one row are corrected right 97% of the time in simulation (taps aimed within 0.2 key widths). Decoding takes about 3 ms per word on a desktop JVM, two to three times that on one row. Real recordings: see `RecordedSwipesTest` above; with the model, `lm/CLAUDE.md`.

## Margin and pruning (Dec 12 2026)

- The owner: thumbs aim at a region, often the edge of a key or past it, not its center. The start/end masks were the hard limit on that. A key counts only if it is at most `endpointMargin` further than the nearest key. On the 2026-12-11 split swipes, the key meant wasn't even considered for 9% of stroke starts and ends.
- `endpointMargin` 0.75 → 0.9. Collected recordings with lm-3: 82.9 → 84.5%, and with learned offsets (`TouchOffsets`) 87.8 → 89.4%. At 1.0: 86.7% and 89.6%. The simulator moved by ±0.5 point everywhere.
- The owner's everyday recording (labels from outcomes, no context): 78.0 → 78.2%, and 79.4% with offsets (78.7% with offsets at 0.75).
- Decode time is held down by pruning that changes no result (`Params.prune`, checked by `DecoderAccuracyTest.pruningChangesNothing`):
  - One-stroke words keep only the results asked for, since they get no timing re-rank. A word is then dropped once a lower bound on its spatial cost reaches its prior less the list's worst score (`budget`).
  - The bounds: the endpoint term first, then the DTW stops at a row whose cheapest cell is already over.
  - Two-thumb assignments are cut against the same budget.
- Desktop JVM, 8 results, as the keyboard asks:

  | Swipe | Before | After |
  |---|---|---|
  | Split, two thumbs | 1.45 ms | 2.17 ms |
  | Folded, one finger | 2.88 ms | 3.53 ms |

  Margin 1.0 with pruning took 3.47 ms and 4.87 ms.
- Things tried for "fuzzy" swipes that did nothing or hurt, on the collected recordings with offsets:
  - Speed. In the recordings, thumbs pass keys they don't mean at a median 2.0× the stroke's median speed, against 0.9× at letters they mean. Still:
    - Charging for slowdowns far from the word's keys, like corners: −1 to −4 points.
    - Charging for middle letters the thumb went over fast: ±1 swipe.
    - Resampling strokes partly by time, so slow parts weigh more: +0.1.
  - Per-swipe translation, a whole stroke shifted: weak signal. Start and end offsets within a stroke correlate only 0.25 in x and 0.10 in y, so per-key learned offsets carry the aim.
  - `endpointWeight` 0.6 and `sigma` 0.42: each about +0.7 with offsets at the 0.75 margin. On top of 0.9–1.0 they hurt the simulator's one-finger score, so they stay.

## Everyday recording (Dec 9 2026, 472 swipes, not checked in)

- Exported from the owner's phone ("Record swipes"); it holds their own words, so it stays out of the repo (`~/.cache/butterfly-recordings/` on their machine). Labels come from outcomes (kept or picked, else retyped). Replayed without the words before them (the recording has no text), so the model can't help here; on the phone 76% were kept.
- Split is the weak spot: 64% top-1 on 212 split swipes against 82% on 258 folded. Many split misses are the same word retried, and many have the right word second or third.
- `cornerWeight` 1.5 → 1: split 64.2 → 67.9%, folded 82.2 → 82.6%, the collected recordings unchanged (78.8%; with the model 85.3 → 85.9%), the simulator within noise. 0.5 and 0.75 scored like 1.
- `endpointMargin` 1.0 (from 0.75) added 1–2 points on both recordings but doubled decode time (two thumbs 1.7 → 3.7 ms, one finger 3.4 → 9.2 ms per word on a desktop JVM, and decoding runs on the main thread), so it stayed 0.75. It is now 0.9 (Dec 12, see "Margin and pruning").
- The other knobs (lm, sigma, ew, xw, tscale, lw, cr) each moved it by a point or less.

## Measured, not built (Dec 30 2026)

Recorded swipes are the 556 collected ones, with lm-3 and learned offsets.

- Room left in ranking: 500 of 556 right, 17 more in the top three, none at 4 to 8, 39 not found or far down (mostly letters the thumbs never reached). Better ranking alone can win at most about 3 points.
- Word use counts don't hurt over time: after 1k to 100k words of simulated use, 88.7–89.9% against 89.9% with none. Capping the boost at 2 nats scored about 0.5 point higher, within noise.
- Revising the previous swiped word once the next one is known (381 pairs): first word 92.7 → 93.4% (3 fixed, 0 broken at a margin of 1 nat).
