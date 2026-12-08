"""Downloads the next-word evaluation sets: 1,500 human chat messages (Blended Skill Talk test)
and 1,500 GPT-written ones (SODA test), through the Hugging Face datasets server."""
import json, os, random, sys, urllib.request

def rows(ds, split, n):
    out = []
    for off in range(0, n, 100):
        url = f"https://datasets-server.huggingface.co/rows?dataset={ds}&config=default&split={split}&offset={off}&length=100"
        with urllib.request.urlopen(url, timeout=60) as r:
            out += [x["row"] for x in json.load(r)["rows"]]
    return out

out = sys.argv[1] if len(sys.argv) > 1 else "eval.json"
bst = []
for r in rows("ParlAI/blended_skill_talk", "test", 400):
    bst += r["free_messages"] + r["guided_messages"]
soda = []
for r in rows("allenai/soda", "test", 300):
    soda += r["dialogue"]
random.seed(1)
random.shuffle(bst); random.shuffle(soda)
json.dump({"bst": bst[:1500], "soda": soda[:1500]}, open(out, "w"))
print(len(bst), len(soda)); print(bst[:5]); print(soda[:3])
