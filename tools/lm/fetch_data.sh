#!/bin/sh
# Downloads the fine-tuning sources for prep_data.py into DATA_DIR (about 24 GB: WildChat 15, FineWeb 8).
# Usage: tools/lm/fetch_data.sh DATA_DIR
# Files already there are kept, so it can be rerun after a failure.
set -e
[ -n "$1" ] || { echo "usage: $0 DATA_DIR" >&2; exit 2; }
cd "$1"
hf=https://huggingface.co/datasets
get() { [ -s "$2" ] || { mkdir -p "$(dirname "$2")" && curl -sfL -o "$2.part" "$1" && mv "$2.part" "$2"; }; }

seq -f "%05g" 0 85 | while read i; do
    get $hf/allenai/WildChat-4.8M/resolve/main/data/train-$i-of-00086.parquet wildchat/train-$i-of-00086.parquet
done
for i in 000_00000 001_00000 002_00000 003_00000; do
    get $hf/HuggingFaceFW/fineweb/resolve/main/data/CC-MAIN-2025-26/$i.parquet fineweb/2025-26_$i.parquet
done
get $hf/allenai/soda/resolve/main/train.parquet soda/train.parquet
get $hf/OpenAssistant/oasst2/resolve/main/2023-11-05_oasst2_ready.messages.jsonl.gz oasst2/ready.messages.jsonl.gz
for s in helpful-base helpful-online helpful-rejection-sampled; do
    get $hf/Anthropic/hh-rlhf/resolve/main/$s/train.jsonl.gz hh/$s/train.jsonl.gz
done
tm=https://raw.githubusercontent.com/google-research-datasets/Taskmaster/master
for f in TM-1-2019/self-dialogs.json TM-1-2019/woz-dialogs.json \
    $(for d in flights food-ordering hotels movies music restaurant-search sports; do echo TM-2-2020/data/$d.json; done) \
    $(seq -f "TM-3-2020/data/data_%02g.json" 0 19); do
    get $tm/$f taskmaster/$f
done
du -sh *
