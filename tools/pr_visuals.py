#!/usr/bin/env python3
"""Pictures for a PR's description (see the root CLAUDE.md). Nothing runs this on its own: whoever
writes the PR decides what its change needs (a before/after of the one screen it changes, a GIF
of new motion, a phone screenshot, or nothing) and puts that in the description.

  diff     compare two screenshot folders (main's app/build/screenshots and the branch's) and
           list what changed; writes before/after copies, and GIFs of changed frame folders, to
           --out, to look at and pick from
  gif      a GIF of a folder of numbered frames (000.png, 001.png, ...)
  publish  push a folder to the `pr-visuals` branch under pr-<N>/<dest>/ and print the URLs of
           its files for the description (raw.githubusercontent.com)

Needs Pillow (`pip install pillow`). A folder of numbered frames is an animation, played at the
frame rate in its fps.txt (30 without one).
"""
import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path

BRANCH = "pr-visuals"
GIF_WIDTH = 480
FRAME = re.compile(r"^\d+\.png$")


def scan(root):
    """Stills (relative path -> file) and animations (relative folder -> sorted frame files)."""
    stills, anims = {}, {}
    if not root or not root.is_dir():
        return stills, anims
    for d in [root, *sorted(p for p in root.rglob("*") if p.is_dir())]:
        pngs = sorted(p for p in d.glob("*.png"))
        frames = [p for p in pngs if FRAME.match(p.name)]
        rel = d.relative_to(root).as_posix()
        if d != root and len(frames) >= 2:
            anims[rel] = frames
            pngs = [p for p in pngs if p not in frames]
        for p in pngs:
            stills[p.relative_to(root).as_posix()] = p
    return stills, anims


def differs(a, b):
    """True if the two PNGs differ visibly (size, or any pixel by more than 2 in a channel)."""
    from PIL import Image, ImageChops

    ia, ib = Image.open(a).convert("RGBA"), Image.open(b).convert("RGBA")
    if ia.size != ib.size:
        return True
    diff = ImageChops.difference(ia, ib)
    return any(hi > 2 for _, hi in diff.getextrema())


def fps(folder):
    f = folder / "fps.txt"
    try:
        return max(1, float(f.read_text().strip()))
    except (OSError, ValueError):
        return 30.0


def gif(frames, dest, rate):
    """A GIF of the frames at about their rate. Browsers slow down GIF delays under 20 ms (and
    GIFs count in 10 ms steps), so faster frame folders keep every second or third frame."""
    from PIL import Image

    step = max(1, round(rate / 30))
    delay = max(20, round(step * 100 / rate) * 10)
    imgs = []
    for p in frames[::step]:
        im = Image.open(p).convert("RGB")
        if im.width > GIF_WIDTH:
            im = im.resize((GIF_WIDTH, round(im.height * GIF_WIDTH / im.width)), Image.LANCZOS)
        imgs.append(im.quantize(colors=128, method=Image.Quantize.MEDIANCUT))
    dest.parent.mkdir(parents=True, exist_ok=True)
    imgs[0].save(dest, save_all=True, append_images=imgs[1:], duration=delay, loop=0, optimize=True)


def flat(rel):
    return rel.replace("/", "__")


def diff(args):
    import shutil

    before_dir, after_dir, out = Path(args.before), Path(args.after), Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    b_stills, b_anims = scan(before_dir)
    a_stills, a_anims = scan(after_dir)
    changed = [r for r in sorted(a_stills) if r in b_stills and differs(b_stills[r], a_stills[r])]
    added = [r for r in sorted(a_stills) if r not in b_stills]
    removed = sorted(set(b_stills) - set(a_stills)) + [r + "/" for r in sorted(set(b_anims) - set(a_anims))]
    for rel in changed:
        shutil.copyfile(b_stills[rel], out / ("before__" + flat(rel)))
    for rel in changed + added:
        shutil.copyfile(a_stills[rel], out / ("after__" + flat(rel)))
    anim_changed, anim_added = [], []
    for rel, frames in sorted(a_anims.items()):
        old = b_anims.get(rel)
        if old is None:
            anim_added.append(rel)
        elif len(old) != len(frames) or any(differs(x, y) for x, y in zip(old, frames)):
            anim_changed.append(rel)
            gif(old, out / ("before__" + flat(rel) + ".gif"), fps(before_dir / rel))
        else:
            continue
        gif(frames, out / ("after__" + flat(rel) + ".gif"), fps(after_dir / rel))
    for name, items in (("changed", changed), ("new", added), ("animation changed", anim_changed),
                        ("animation new", anim_added), ("no longer rendered", removed)):
        for rel in items:
            print(f"{name}: {rel}")
    same = len(a_stills) - len(changed) - len(added) + len(a_anims) - len(anim_changed) - len(anim_added)
    print(f"{same} the same; copies and GIFs in {out}")


def gif_cmd(args):
    folder = Path(args.dir)
    frames = sorted(p for p in folder.glob("*.png") if FRAME.match(p.name))
    if len(frames) < 2:
        sys.exit(f"no numbered frames in {folder}")
    gif(frames, Path(args.out), args.fps or fps(folder))
    print(args.out)


def git(*a, env=None, check=True):
    return subprocess.run(["git", *a], check=check, capture_output=True, text=True, env=env).stdout.strip()


def open_prs(repo, token):
    nums, page = set(), 1
    while True:
        data = api(f"/repos/{repo}/pulls?state=open&per_page=100&page={page}", token)
        nums |= {p["number"] for p in data}
        if len(data) < 100:
            return nums
        page += 1


def publish(args):
    """Puts --dir at pr-<N>/<dest>/ on the pr-visuals branch, as a single commit with no history
    (the branch only serves files), replacing what was at that path. Everything else stays,
    except the folders of closed PRs."""
    src = Path(args.dir)
    files = sorted(p for p in src.rglob("*") if p.is_file())
    prefix = f"pr-{args.pr}/{args.dest}"
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if not token:
        got = subprocess.run(["gh", "auth", "token"], capture_output=True, text=True)
        token = got.stdout.strip() if got.returncode == 0 else None
    try:  # without the list, closed PRs' folders just stay until a later run
        keep_prs = open_prs(args.repo, token) | {args.pr} if token else None
    except OSError as e:
        print(f"couldn't list open PRs: {e}", file=sys.stderr)
        keep_prs = None
    for attempt in range(3):
        fetched = subprocess.run(["git", "fetch", "-q", "--depth=1", "origin", BRANCH], capture_output=True)
        base = git("rev-parse", "FETCH_HEAD") if fetched.returncode == 0 else ""
        with tempfile.TemporaryDirectory() as tmp:
            env = dict(os.environ, GIT_INDEX_FILE=os.path.join(tmp, "index"))
            if base:
                git("read-tree", base, env=env)
            for path in git("ls-files", env=env).splitlines():
                top, _, rest = path.partition("/")
                m = re.fullmatch(r"pr-(\d+)", top)
                if not m:
                    continue
                pr = int(m.group(1))
                closed = keep_prs is not None and pr not in keep_prs
                if closed or path.startswith(prefix + "/"):
                    git("rm", "-q", "--cached", path, env=env)
            for p in files:
                sha = git("hash-object", "-w", str(p))
                git("update-index", "--add", "--cacheinfo", f"100644,{sha},{prefix}/{p.relative_to(src).as_posix()}", env=env)
            tree = git("write-tree", env=env)
        who = {}  # by hand without a git identity: the commit only serves files, any name will do
        if not git("config", "user.email", check=False):
            who = {k: v for n in ("AUTHOR", "COMMITTER") for k, v in
                   ((f"GIT_{n}_NAME", "pr-visuals"), (f"GIT_{n}_EMAIL", "pr-visuals@users.noreply.github.com"))}
        commit = git("commit-tree", tree, "-m", f"Visuals for PR #{args.pr} ({args.dest})", env=dict(os.environ, **who))
        pushed = subprocess.run(
            ["git", "push", "-q", f"--force-with-lease=refs/heads/{BRANCH}:{base}", "origin", f"{commit}:refs/heads/{BRANCH}"],
            capture_output=True, text=True)
        if pushed.returncode == 0:
            for p in files:
                print(f"https://raw.githubusercontent.com/{args.repo}/{BRANCH}/{prefix}/{p.relative_to(src).as_posix()}")
            return
        print(f"push failed (attempt {attempt + 1}): {pushed.stderr.strip()}", file=sys.stderr)
    sys.exit(1)


def api(path, token, method="GET", body=None):
    req = urllib.request.Request(
        os.environ.get("GITHUB_API_URL", "https://api.github.com") + path,
        method=method,
        data=json.dumps(body).encode() if body is not None else None,
        headers={"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json"},
    )
    with urllib.request.urlopen(req) as r:
        return json.load(r)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    d = sub.add_parser("diff")
    d.add_argument("--before", required=True, help="main's screenshots folder")
    d.add_argument("--after", required=True, help="the branch's screenshots folder")
    d.add_argument("--out", required=True, help="where to write the copies and GIFs")
    g = sub.add_parser("gif")
    g.add_argument("--dir", required=True, help="folder of numbered frames")
    g.add_argument("--out", required=True, help="the GIF to write")
    g.add_argument("--fps", type=float, default=0, help="frame rate (default: fps.txt, else 30)")
    p = sub.add_parser("publish")
    p.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", "theepicflyer/butterfly"))
    p.add_argument("--pr", type=int, required=True)
    p.add_argument("--dir", required=True)
    p.add_argument("--dest", required=True, help="subfolder under pr-<N>/, e.g. settings or phone")
    args = ap.parse_args()
    {"diff": diff, "gif": gif_cmd, "publish": publish}[args.cmd](args)


if __name__ == "__main__":
    main()
