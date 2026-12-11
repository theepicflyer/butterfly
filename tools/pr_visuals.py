#!/usr/bin/env python3
"""Screenshots and clips of a PR's change, for its description (see the root CLAUDE.md).

CI (the `visuals` job in .github/workflows/build.yml) runs the three steps on every PR:

  render   compare the PR's screenshots (app/build/screenshots from the tests) with main's,
           write the changed ones (before/after PNGs, and GIFs of changed frame folders) to
           --out, and print the description section as Markdown
  publish  push a folder to the `pr-visuals` branch under pr-<N>/<dest>/, where the
           description's images are served from (raw.githubusercontent.com)
  body     put the section into the PR description, between the markers below

A session can run them by hand too, for example to add a phone screenshot:
  python3 tools/pr_visuals.py publish --pr 35 --dir shots --dest manual
prints the image URLs; pr-<N>/manual/ is kept when CI publishes a new run.

Needs Pillow (`pip install pillow`). Stills are app/build/screenshots/*.png (and in subfolders
that aren't frame folders); a folder of numbered frames (000.png, 001.png, ...) is an animation,
played at the frame rate in its fps.txt (30 without one).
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
START = "<!-- butterfly-visuals:start -->"
END = "<!-- butterfly-visuals:end -->"
# Shown on every PR, so a reviewer always sees the keyboard as this PR renders it.
OVERVIEW = ["keyboard-unfolded.png", "keyboard-folded.png"]
MAX_STILLS = 10
MAX_ANIMATIONS = 4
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


def render(args):
    import shutil

    before_dir, after_dir, out = Path(args.before), Path(args.after), Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    have_before = before_dir.is_dir() and any(before_dir.rglob("*.png"))
    b_stills, b_anims = scan(before_dir if have_before else None)
    a_stills, a_anims = scan(after_dir)
    url = args.base_url.rstrip("/")

    def img(name, width=None):
        w = f' width="{width}"' if width else ""
        return f'<img src="{url}/{name}"{w} alt="{name}">'

    def copy(src, name):
        shutil.copyfile(src, out / name)
        return name

    lines = [START, "## Screenshots", ""]
    head = f"Rendered by the tests in CI for {args.sha[:7]}" if args.sha else "Rendered by the tests"
    if not a_stills and not a_anims:
        lines += [f"_{head}, but this run made no screenshots (did the tests fail?)._", END]
        return "\n".join(lines)
    lines += [f"_{head}{', compared with main' if have_before else ''}. CI rewrites this section on every push._", ""]

    changed, added = [], []
    if have_before:
        for rel, p in sorted(a_stills.items()):
            if rel not in b_stills:
                added.append(rel)
            elif differs(b_stills[rel], p):
                changed.append(rel)
        removed = sorted(set(b_stills) - set(a_stills)) + sorted(set(b_anims) - set(a_anims))
        anim_changed, anim_added = [], []
        for rel, frames in sorted(a_anims.items()):
            old = b_anims.get(rel)
            if old is None:
                anim_added.append(rel)
            elif len(old) != len(frames) or any(differs(x, y) for x, y in zip(old, frames)):
                anim_changed.append(rel)

        shown = 0
        for rel in changed + added:
            if shown == MAX_STILLS:
                break
            shown += 1
            a = copy(a_stills[rel], "after__" + flat(rel))
            if rel in b_stills:
                b = copy(b_stills[rel], "before__" + flat(rel))
                lines += [f"**{rel}** (changed)", "", "| Before | After |", "|---|---|", f"| {img(b, 400)} | {img(a, 400)} |", ""]
            else:
                lines += [f"**{rel}** (new)", "", img(a, 400), ""]
        rest = (changed + added)[shown:]
        if rest:
            lines += ["Also changed: " + ", ".join(f"`{r}`" for r in rest), ""]

        for i, rel in enumerate(anim_changed + anim_added):
            if i == MAX_ANIMATIONS:
                lines += ["Also changed: " + ", ".join(f"`{r}/`" for r in (anim_changed + anim_added)[i:]), ""]
                break
            folder = after_dir / rel
            a = "after__" + flat(rel) + ".gif"
            gif(a_anims[rel], out / a, fps(folder))
            if rel in b_anims:
                b = "before__" + flat(rel) + ".gif"
                gif(b_anims[rel], out / b, fps(before_dir / rel))
                lines += [f"**{rel}/** (animation, changed)", "", "| Before | After |", "|---|---|", f"| {img(b)} | {img(a)} |", ""]
            else:
                lines += [f"**{rel}/** (animation, new)", "", img(a), ""]

        if removed:
            lines += ["No longer rendered: " + ", ".join(f"`{r}`" for r in removed), ""]
        if not (changed or added or anim_changed or anim_added or removed):
            lines += ["No rendered screen changed compared with main.", ""]
        n = len(a_stills) - len(changed) - len(added)
        m = len(a_anims) - len(anim_changed) - len(anim_added)
        lines += [f"{n} other screenshot{'s' * (n != 1)} and {m} animation{'s' * (m != 1)} are the same as on main.", ""]
    else:
        lines += ["Main's screenshots weren't available for a comparison, so nothing is marked as changed.", ""]

    overview = [r for r in OVERVIEW if r in a_stills]
    if overview:
        lines += ["<details><summary>The keyboard as this PR renders it</summary>", ""]
        for rel in overview:
            lines += [img(copy(a_stills[rel], "now__" + flat(rel)), 640), ""]
        lines += ["</details>", ""]
    lines.append(END)
    return "\n".join(lines)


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
    (the branch only serves files), keeping other PRs' files and this PR's `manual` folder, and
    dropping this PR's older runs and the folders of closed PRs."""
    src = Path(args.dir)
    files = sorted(p for p in src.rglob("*") if p.is_file())
    prefix = f"pr-{args.pr}/{args.dest}"
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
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
                sub = rest.split("/", 1)[0]
                stale_run = pr == args.pr and sub not in ("manual", args.dest)
                closed = keep_prs is not None and pr not in keep_prs
                if stale_run or closed or path.startswith(prefix + "/"):
                    git("rm", "-q", "--cached", path, env=env)
            for p in files:
                sha = git("hash-object", "-w", str(p))
                git("update-index", "--add", "--cacheinfo", f"100644,{sha},{prefix}/{p.relative_to(src).as_posix()}", env=env)
            tree = git("write-tree", env=env)
        commit = git("commit-tree", tree, "-m", f"Visuals for PR #{args.pr} ({args.dest})")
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


def body(args):
    token = os.environ["GH_TOKEN"]
    section = Path(args.section).read_text().strip()
    path = f"/repos/{args.repo}/pulls/{args.pr}"
    old = api(path, token).get("body") or ""
    if START in old and END in old:
        new = old[: old.index(START)] + section + old[old.index(END) + len(END):]
    else:
        new = old.rstrip() + ("\n\n" if old.strip() else "") + section + "\n"
    if new != old:
        api(path, token, "PATCH", {"body": new})


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("render")
    r.add_argument("--before", required=True, help="main's screenshots folder (may be missing)")
    r.add_argument("--after", required=True, help="the PR's screenshots folder")
    r.add_argument("--out", required=True, help="where to write the images to publish")
    r.add_argument("--base-url", required=True, help="URL the --out folder will be served at")
    r.add_argument("--sha", default="")
    p = sub.add_parser("publish")
    p.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", "theepicflyer/butterfly"))
    p.add_argument("--pr", type=int, required=True)
    p.add_argument("--dir", required=True)
    p.add_argument("--dest", required=True, help="subfolder under pr-<N>/, e.g. run-123 or manual")
    b = sub.add_parser("body")
    b.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", "theepicflyer/butterfly"))
    b.add_argument("--pr", type=int, required=True)
    b.add_argument("--section", required=True, help="file with the Markdown from render")
    args = ap.parse_args()
    if args.cmd == "render":
        print(render(args))
    elif args.cmd == "publish":
        publish(args)
    else:
        body(args)


if __name__ == "__main__":
    main()
