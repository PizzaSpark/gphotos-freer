"""Find, download and trash Google Photos items through the photos.google.com web API.

Runs in the tool's own Chrome window, as the account that `work` belongs to (see accounts.py).
"""
from __future__ import annotations

import contextlib
import datetime as dt
import hashlib
import html
import json
import mmap
import os
import re
import shutil
import time

from . import accounts, deleter
from .prepare import ExifTool, MARKER, _unique_path

JS = os.path.join(os.path.dirname(__file__), "webapi.js")
VIDEO_EXTS = (".mp4", ".mov", ".m4v", ".3gp", ".mkv", ".webm", ".avi")


READY = "window.WIZ_global_data && window.WIZ_global_data.SNlM0e"


def _reloaded(e: Exception) -> bool:
    """Google Photos sometimes reloads its own page, which drops our helpers mid-call."""
    return any(t in str(e) for t in ("gpf is not defined", "Execution context was destroyed", "Cannot find context"))


def _helpers() -> str:
    with open(JS, encoding="utf-8") as f:
        return f.read()


def _check_account(work: str, shown: str | None) -> None:
    email = accounts.email_of(work)
    if email and not accounts.same(shown, email):
        raise SystemExit(f"Chrome isn't showing {email} any more, so this stopped. Run it again to carry on.")


def call(page, work: str, js: str, arg=None):
    """Run a gpf helper; if the page reloaded itself, load the helpers again and retry."""
    for attempt in range(4):
        try:
            return page.evaluate(js, arg)
        except Exception as e:
            if attempt == 3 or not _reloaded(e):
                raise
            page.wait_for_function(READY)
            _check_account(work, page.evaluate("window.WIZ_global_data.oPEP7c"))
            page.evaluate(_helpers())


async def _acall(page, work: str, js: str, arg=None):
    """call(), for the async downloader."""
    for attempt in range(4):
        try:
            return await page.evaluate(js, arg)
        except Exception as e:
            if attempt == 3 or not _reloaded(e):
                raise
            await page.wait_for_function(READY)
            _check_account(work, await page.evaluate("window.WIZ_global_data.oPEP7c"))
            await page.evaluate(_helpers())


@contextlib.contextmanager
def session(work: str):
    """Yield (context, page) with the gpf helpers loaded in a signed-in photos.google.com page."""
    from playwright.sync_api import sync_playwright
    print("Using the tool's own Chrome window (separate profile, not your normal Chrome).")
    deleter.start_chrome(accounts.profile_dir(work))
    with sync_playwright() as p:
        browser = p.chromium.connect_over_cdp(f"http://127.0.0.1:{deleter.PORT}")
        ctx = browser.contexts[0]
        page = ctx.new_page()
        page.set_default_timeout(60000)
        try:
            deleter.wait_for_sign_in(ctx, page)
            accounts.open_account(page, work)
            page.wait_for_function(READY)
            page.evaluate(_helpers())
            yield ctx, page
        finally:
            page.close()


def _kind(x: dict) -> str:
    if (x.get("name") or "").lower().endswith(VIDEO_EXTS):
        return "video"
    return "shared" if x.get("owned") is False else "own"


# ---------------------------------------------------------------- scan

def scan(work: str) -> list[dict]:
    with session(work) as (ctx, page):
        print("Scanning your library (read-only)...")
        page.evaluate("window.__gpfProgress = null")
        res = call(page, work, "async () => await gpf.scan()")
    found = res["found"]
    path = os.path.join(work, "space-scan.json")
    os.makedirs(work, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump({"scanned": time.strftime("%Y-%m-%d %H:%M:%S"), "items": res["items"], "found": found}, f)
    total = sum(int(x.get("spaceTaken") or 0) for x in found)
    print(f"Checked {res['items']} items. {len(found)} take up space: {total/1e9:.2f} GB.")
    groups: dict[str, list] = {}
    for x in found:
        groups.setdefault(_kind(x), []).append(x)
    names = {"shared": "saved from someone's shared album", "own": "your own uploads", "video": "videos"}
    for k, xs in groups.items():
        print(f"  {len(xs):6} {names[k]:36} {sum(int(x.get('spaceTaken') or 0) for x in xs)/1e6:8.0f} MB")
    print(f"Saved: {path}")
    return found


# ---------------------------------------------------------------- motion photos and Live Photos

# Google marks both as "live". A motion photo (Pixel, Samsung) has its video inside the photo file, so copying the file
# copies everything. An iPhone's Live Photo has it in a second file, and only one of the two could be copied.
LIVE_PHOTO = "it's a Live Photo with its video in a second file"
_VIDEO_START = re.compile(rb"ftyp(?:mp4[12]|iso[m2456]|avc1|qt  |M4V |3gp[45]|MSNV)")


def _video_inside(path: str) -> int:
    """How many bytes at the end of a photo are its video, or 0 without one."""
    size = os.path.getsize(path)
    if size < 16:
        return 0
    with open(path, "rb") as f, mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ) as m:
        found = _VIDEO_START.search(m, 8)  # a HEIC photo starts with "ftyp" too, but at 4
        return size - (found.start() - 4) if found else 0


def _end_hash(path: str, count: int) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        f.seek(-count, os.SEEK_END)
        while part := f.read(1 << 20):
            h.update(part)
    return h.hexdigest()


def live_photos(work: str) -> set[str]:
    """Media keys that turned out to be Live Photos, so they aren't downloaded again every time."""
    try:
        with open(os.path.join(work, "live-photos.json"), encoding="utf-8") as f:
            return set(json.load(f))
    except (OSError, ValueError):
        return set()


# ---------------------------------------------------------------- download

def _taken_dt(x: dict) -> dt.datetime | None:
    if not x.get("taken"):
        return None
    tz = dt.timezone(dt.timedelta(milliseconds=int(x.get("tzOffset") or 0)))
    return dt.datetime.fromtimestamp(int(x["taken"]) / 1000, tz)


def _zip_groups(items: list[dict], max_items: int = 20, max_bytes: int = 500_000_000) -> list[list[dict]]:
    """Split items into zips: not too big, and never two files with the same name in one."""
    groups: list[list[dict]] = []
    size, names = 0, set()
    for x in items:
        sz, name = int(x.get("size") or 0), (x.get("name") or "").lower()
        if not groups or len(groups[-1]) >= max_items or size + sz > max_bytes or name in names:
            groups.append([])
            size, names = 0, set()
        groups[-1].append(x)
        size += sz
        names.add(name)
    return groups


def _stream(url: str, cookies: list[dict], path: str):
    """Download a big file straight to disk with Chrome's Google sign-in."""
    import requests
    with requests.Session() as s:
        for c in cookies:
            s.cookies.set(c["name"], c["value"], domain=c["domain"], path=c["path"])
        with s.get(url, stream=True, timeout=120) as r:
            r.raise_for_status()
            if r.headers.get("content-type", "").startswith("text/"):
                raise RuntimeError("got a web page instead of the file")
            with open(path, "wb") as f:
                for chunk in r.iter_content(1 << 20):
                    f.write(chunk)


async def _download_async(work: str, todo: list[dict], workers: int, on_file, index: int = 0):
    """Fetch originals concurrently with the signed-in Chrome context (keeps Google's cookies)."""
    import asyncio
    from playwright.async_api import async_playwright
    async with async_playwright() as p:
        browser = await p.chromium.connect_over_cdp(f"http://127.0.0.1:{deleter.PORT}")
        ctx = browser.contexts[0]
        page = await ctx.new_page()
        try:
            await page.goto(f"{accounts.HOME}u/{index}/", wait_until="domcontentloaded")
            await page.wait_for_function(READY)
            _check_account(work, await page.evaluate("window.WIZ_global_data.oPEP7c"))
            await page.evaluate(_helpers())
            sem = asyncio.Semaphore(workers)

            async def one(x, url):
                async with sem:
                    for attempt in range(3):
                        try:
                            r = await ctx.request.get(url, timeout=600000)
                            ctype = r.headers.get("content-type", "")
                            if r.status == 200 and not ctype.startswith("text/"):
                                on_file(x, await r.body(), None)
                                return
                            err = f"HTTP {r.status} {ctype}"
                        except Exception as e:
                            err = str(e)[:100]
                        await asyncio.sleep(2 * (attempt + 1))
                    on_file(x, None, err)

            no_link = []
            for s in range(0, len(todo), 100):
                chunk = todo[s:s + 100]
                urls = await _acall(page, work, "mks => gpf.originalUrls(mks)", [x["mediaKey"] for x in chunk])
                no_link += [x for x in chunk if not urls.get(x["mediaKey"])]
                await asyncio.gather(*[one(x, urls[x["mediaKey"]]) for x in chunk if urls.get(x["mediaKey"])])
            # Videos etc.: use the website's zip download. Straight to disk: videos can be bigger than memory.
            import zipfile
            tmp = os.path.join(work, "staged", "download.tmp")
            for group in _zip_groups([x for x in no_link if not x.get("live")]) + [[x] for x in no_link if x.get("live")]:
                try:
                    z = await _acall(page, work, "ks => gpf.zipUrl(ks)", [x["mediaKey"] for x in group])
                    if not z:
                        raise RuntimeError("Google didn't make the zip")
                    await asyncio.to_thread(_stream, accounts.as_user(z["url"], index), await ctx.cookies(), tmp)
                    if not zipfile.is_zipfile(tmp):  # a single item can come back as the plain file
                        if len(group) != 1:
                            raise RuntimeError("not a zip")
                        with open(tmp, "rb") as f:
                            on_file(group[0], f, None)
                        continue
                    with zipfile.ZipFile(tmp) as zf:
                        if len(zf.namelist()) > len(group):  # a Live Photo is a photo plus a video
                            if group[0].get("live"):
                                on_file(group[0], None, LIVE_PHOTO)
                                continue
                            raise RuntimeError("an item has more than one file")
                        by_name = {os.path.basename(n).lower(): n for n in zf.namelist()}
                        for x in group:
                            n = by_name.get((x.get("name") or "").lower())
                            if n:
                                with zf.open(n) as f:
                                    on_file(x, f, None)
                            else:
                                on_file(x, None, "not in zip")
                except Exception as e:
                    for x in group:
                        on_file(x, None, f"zip download failed: {e.__class__.__name__}: {str(e)[:80]}")
                finally:
                    if os.path.exists(tmp):
                        os.remove(tmp)
        finally:
            await page.close()


def download(work: str, batch: str, which: str = "all", limit: int | None = None, workers: int = 8,
             max_bytes: int | None = None, exclude: set | None = None) -> int:
    import asyncio
    with open(os.path.join(work, "space-scan.json"), encoding="utf-8") as f:
        found = json.load(f)["found"]
    sel = [x for x in found if (which == "all" or _kind(x) == which) and x["mediaKey"] not in (exclude or set())]
    live = live_photos(work)
    known = sum(1 for x in sel if x["mediaKey"] in live)
    if known:
        print(f"Leaving {known} Live Photos as they are: only half of each could be copied.")
        sel = [x for x in sel if x["mediaKey"] not in live]
    if limit:
        sel = sel[:limit]
    if max_bytes:  # take items (oldest first in scan order) until the chunk is full
        picked, total = [], 0
        for x in sel:
            sz = int(x.get("size") or 0)
            if picked and total + sz > max_bytes:
                break
            picked.append(x)
            total += sz
        sel = picked
    out = os.path.join(work, "staged", batch)
    os.makedirs(out, exist_ok=True)
    man_path = os.path.join(out, "manifest.json")
    manifest = json.load(open(man_path, encoding="utf-8")) if os.path.exists(man_path) else []
    have = {m["mediaKey"] for m in manifest}
    in_manifest = {m["file"] for m in manifest}
    for f in os.listdir(out):  # leftovers from an interrupted run
        if f != "manifest.json" and f not in in_manifest:
            os.remove(os.path.join(out, f))
    todo = [x for x in sel if x["mediaKey"] not in have]
    print(f"Downloading {len(todo)} originals into {out} ({len(have)} already there), {workers} at a time...")

    def save():
        with open(man_path, "w", encoding="utf-8") as f:
            json.dump(manifest, f, indent=1)
        with open(os.path.join(work, "live-photos.json"), "w", encoding="utf-8") as f:
            json.dump(sorted(live), f)

    et = ExifTool()
    stats = {"ok": 0, "failed": 0, "live": 0}

    def on_file(x, body, err):
        """body: bytes, or an open file to copy from."""
        if err == LIVE_PHOTO:
            live.add(x["mediaKey"])
            stats["live"] += 1
            return
        if body is None:
            stats["failed"] += 1
            print(f"  failed: {x.get('name')} ({err})")
            return
        name = x.get("name") or x["mediaKey"]
        path = _unique_path(out, name)
        with open(path, "wb") as f:
            f.write(body) if isinstance(body, bytes) else shutil.copyfileobj(body, f, 1 << 20)
        video = _video_inside(path) if x.get("live") else 0
        if x.get("live") and not video:
            os.remove(path)
            return on_file(x, None, LIVE_PHOTO)
        got, want = os.path.getsize(path), int(x.get("size") or 0)
        if want and got != want:  # never replace an original with something else
            os.remove(path)
            stats["failed"] += 1
            print(f"  failed: {name} (got {got} bytes, expected {want})")
            return
        try:
            before = _end_hash(path, video) if video else None
            _mark(et, path, _taken_dt(x))
            if video and _end_hash(path, video) != before:
                raise ValueError("its video changed while preparing it, so it stays as it is")
        except ValueError as e:
            os.remove(path)
            stats["failed"] += 1
            print(f"  skipped: {name} ({e})")
            return
        manifest.append({"file": os.path.basename(path), "name": name, "mediaKey": x["mediaKey"],
                         "dedupKey": x["dedupKey"], "url": f"https://photos.google.com/photo/{x['mediaKey']}",
                         "taken": _taken_dt(x).isoformat() if x.get("taken") else "",
                         "size": os.path.getsize(path), "spaceTaken": x.get("spaceTaken"), "kind": _kind(x)})
        stats["ok"] += 1
        if stats["ok"] % 50 == 0:
            save()
            print(f"  {stats['ok']}/{len(todo)}")

    try:
        with session(work) as (ctx, page):
            index = accounts.url_index(page.url)
        asyncio.run(_download_async(work, todo, workers, on_file, index))
    finally:
        et.close()
        save()
    if stats["live"]:
        print(f"Left {stats['live']} Live Photos as they are: only half of each could be copied.")
    print(f"Done: {len(manifest)} files, {sum(m['size'] for m in manifest)/1e6:.0f} MB in {out}. "
          f"Failed: {stats['failed']} (re-run to retry).")
    return 0


def _mark(et: ExifTool, path: str, taken: dt.datetime | None):
    """Add the marker tag (so Google doesn't skip it as a duplicate), fill in a missing date,
    and set the file time to the date taken."""
    is_video = path.lower().endswith(VIDEO_EXTS)
    args = ["-overwrite_original", "-m", f"-XMP-xmp:CreatorTool={MARKER}"]
    if taken:
        has = et.run("-s3", "-DateTimeOriginal" if not is_video else "-QuickTime:CreateDate", path).strip()
        if not has or has.startswith("0000"):
            if is_video:
                u = taken.astimezone(dt.timezone.utc).strftime("%Y:%m:%d %H:%M:%S")
                args += [f"-QuickTime:CreateDate={u}", f"-QuickTime:ModifyDate={u}"]
            else:
                off = taken.strftime("%z")
                args += [f"-DateTimeOriginal={taken.strftime('%Y:%m:%d %H:%M:%S')}",
                         f"-OffsetTimeOriginal={off[:3]}:{off[3:]}"]
    et.run(*args, path)
    if et.run("-s3", "-XMP-xmp:CreatorTool", path).strip() != MARKER:
        raise ValueError("this kind of file can't be marked, so it stays as it is")
    if taken:
        os.utime(path, (taken.timestamp(), taken.timestamp()))


# ---------------------------------------------------------------- verify + trash

def _load_manifest(work: str, batch: str) -> list[dict]:
    with open(os.path.join(work, "staged", batch, "manifest.json"), encoding="utf-8") as f:
        return json.load(f)


def trash(work: str, batch: str, since_hours: float = 48, yes: bool = False) -> int:
    """Check every new copy arrived (free), then move the old copies that still take space to Trash."""
    man = [m for m in _load_manifest(work, batch) if m.get("mediaKey") and m.get("dedupKey")]
    if not man:
        print("This batch has no items with Google IDs (was it made by `download`?).")
        return 1
    with session(work) as (ctx, page):
        since = int((time.time() - since_hours * 3600) * 1000)
        print("Checking the new copies arrived...")
        recent = call(page, work, "s => gpf.recentUploads(s)", since)
        uploaded = _upload_keys(work, batch)
        new = {r["mediaKey"]: r for r in recent}
        new.update(call(page, work, "ks => gpf.spaceInfo(ks)", list(uploaded.values())))
        old = call(page, work, "ks => gpf.spaceInfo(ks)", [m["mediaKey"] for m in man])
        ready, missing, already = _match(man, old, new, uploaded)
        print(f"  ready to trash: {len(ready)} (new free copy found)")
        trash.last = {"ready": len(ready), "missing": len(missing), "already": len(already)}
        print(f"  waiting: {len(missing)} (no new copy found yet - NOT touched)")
        print(f"  nothing to do: {len(already)} (already trashed or no longer counts)")
        if missing[:5]:
            print("  e.g. waiting:", ", ".join(m["file"] for m in missing[:5]))
        if not ready:
            return 0 if not missing else 2

        print("Looking up their albums and favourites...")
        has = call(page, work, "ks => gpf.belongings(ks)", [m["mediaKey"] for m in ready])
        _print_belongings(ready, has)
        review = os.path.join(work, f"review-{batch}.html")
        _write_review(ready, review, accounts.url_index(page.url), has)
        mb = sum(int(m.get("spaceTaken") or 0) for m in ready) / 1e6
        print(f"\nReview: {os.path.abspath(review)}")
        print(f"{len(ready)} old copies ({mb:.0f} MB) will be moved to Trash (not deleted forever).")
        if not yes and input(f"Type DELETE {len(ready)} to continue: ").strip() != f"DELETE {len(ready)}":
            print("Cancelled. Nothing was trashed.")
            return 1
        n, kept_back = 0, []
        for i in range(0, len(ready), 100):  # small steps, each logged, so a cut-off run can simply be repeated
            step, failed = _put_back(page, work, ready[i:i + 100], has)
            kept_back += failed
            if not step:
                continue
            n += call(page, work, "dks => gpf.trash(dks)", [m["dedupKey"] for m in step])
            with open(os.path.join(work, f"trash-log-{batch}.json"), "a", encoding="utf-8") as f:
                f.write(json.dumps({"time": time.strftime("%Y-%m-%d %H:%M:%S"), "trashed": [m["mediaKey"] for m in step]}) + "\n")
            print(f"  {n}/{len(ready)}", flush=True)
        gone = [m for m in ready if m not in kept_back]
        after = call(page, work, "ks => gpf.spaceInfo(ks)", [m["mediaKey"] for m in gone])
        left = sum(1 for m in gone if after.get(m["mediaKey"], {}).get("takesUpSpace"))
    print(f"Moved {n} to Trash. Still taking space afterwards: {left}.")
    print("You can restore them from Trash for 60 days. If your storage hasn't gone down, empty the Trash in Google Photos.")
    if kept_back:
        trash.last["missing"] += len(kept_back)
        print(f"{len(kept_back)} old copies were NOT trashed, because their albums or favourites couldn't be copied to the "
              "new ones: " + ", ".join(m["file"] for m in kept_back[:5]) + ("..." if len(kept_back) > 5 else ""))
        return 2
    return 0


def _own_albums(info: dict) -> dict[str, str]:
    """{album key: title}, without shared ones: adding there would show up for the other people in it."""
    return {a["key"]: a["title"] for a in info["albums"] if not a["shared"]}


def _print_belongings(ready: list[dict], has: dict) -> None:
    infos = [has[m["mediaKey"]] for m in ready if m["mediaKey"] in has]
    albums = {k for i in infos for k in _own_albums(i)}
    in_albums, favs = sum(1 for i in infos if _own_albums(i)), sum(1 for i in infos if i["favorite"])
    shared = sum(1 for i in infos if any(a["shared"] for a in i["albums"]))
    if in_albums or favs:
        print(f"  to carry over: {in_albums} items in {len(albums)} album(s), {favs} favourites")
    if shared:
        print(f"  in shared albums: {shared} (the new copies are NOT added there, because the other people would see it)")


def _put_back(page, work: str, items: list[dict], has: dict) -> tuple[list[dict], list[dict]]:
    """Put new copies in the old ones' albums and favourites, then ask Google whether it worked.
    Returns (ok, failed); only the ok ones may be trashed."""
    known = [m for m in items if m["mediaKey"] in has]
    need = [m for m in known if _own_albums(has[m["mediaKey"]]) or has[m["mediaKey"]]["favorite"]]
    bad = {m["mediaKey"] for m in items} - {m["mediaKey"] for m in known}
    if need:
        now = call(page, work, "ks => gpf.belongings(ks)", [m["newKey"] for m in need])
        albums: dict[str, list[str]] = {}
        for m in need:
            for a in _own_albums(has[m["mediaKey"]]):
                albums.setdefault(a, []).append(m["newKey"])
        favs = [now[m["newKey"]]["dedupKey"] for m in need if has[m["mediaKey"]]["favorite"] and m["newKey"] in now]
        try:
            for a, keys in albums.items():
                call(page, work, "([a, ks]) => gpf.addToAlbum(a, ks)", [a, keys])
            if favs:
                call(page, work, "ds => gpf.favorite(ds)", favs)
        except Exception as e:
            print(f"  problem copying albums or favourites: {str(e).splitlines()[0][:150]}")

        def done(m: dict) -> bool:
            old, new = has[m["mediaKey"]], now.get(m["newKey"])
            return bool(new) and set(_own_albums(old)) <= {a["key"] for a in new["albums"]} and (new["favorite"] or not old["favorite"])
        left = need
        for attempt in range(5):  # it can take Google a few seconds to show
            now = call(page, work, "ks => gpf.belongings(ks)", [m["newKey"] for m in left])
            left = [m for m in left if not done(m)]
            if not left:
                break
            time.sleep(3)
        bad |= {m["mediaKey"] for m in left}
    return [m for m in items if m["mediaKey"] not in bad], [m for m in items if m["mediaKey"] in bad]


def _upload_keys(work: str, batch: str) -> dict[str, str]:
    """{file name: key of the new copy}, as Google answered the upload. Empty for emulator uploads."""
    path = os.path.join(work, "staged", f"{batch}-upload.json")
    if not os.path.exists(path):
        return {}
    with open(path, encoding="utf-8") as f:
        return {os.path.basename(p): key for p, key in json.load(f).items()}


def _match(man: list[dict], old: dict, new: dict, uploaded: dict[str, str]) -> tuple[list, list, list]:
    """Split a batch into (ready, missing, already). Ready: its own new copy is there, free, original
    quality, complete, and has the same date. Anything unclear counts as missing and isn't touched."""
    ready, missing, already, used = [], [], [], set()

    def good(m: dict, key: str) -> bool:
        n = new.get(key) or {}
        o = old[m["mediaKey"]]
        return (key != m["mediaKey"] and key not in used and n.get("takesUpSpace") is False and n.get("original") is True
                and n.get("size") == m["size"]
                and abs((n.get("taken") or 0) - (o.get("taken") or 0)) < 120_000)

    for m in man:
        o = old.get(m["mediaKey"])
        if not o or o.get("takesUpSpace") is False:
            already.append(m)  # already trashed / no longer counts
            continue
        if uploaded:
            keys = [uploaded[m["file"]]] if m["file"] in uploaded else []
        else:
            keys = [k for k, n in new.items() if (n.get("name") or "").lower() == m["file"].lower()]
        key = next((k for k in keys if o.get("takesUpSpace") and good(m, k)), None)
        if key:
            used.add(key)
            m["newKey"] = key
            ready.append(m)
        else:
            missing.append(m)
    return ready, missing, already


def _write_review(items: list[dict], path: str, index: int = 0, has: dict | None = None):
    def keeps(m: dict) -> str:
        info = (has or {}).get(m["mediaKey"])
        if not info:
            return "couldn't be read, so this one stays"
        lost = [a["title"] + " (shared, not kept)" for a in info["albums"] if a["shared"]]
        return html.escape(", ".join((["Favourite"] if info["favorite"] else []) + list(_own_albums(info).values()) + lost))
    rows = "".join(f"<tr><td>{i}</td><td><a href='{html.escape(accounts.with_index(m['url'], index))}' target=_blank>{html.escape(m['name'])}</a></td>"
                   f"<td>{m.get('taken','')[:10]}</td><td>{m.get('kind','')}</td><td>{keeps(m)}</td>"
                   f"<td class=n>{int(m.get('spaceTaken') or 0)/1e6:.2f}</td></tr>" for i, m in enumerate(items, 1))
    with open(path, "w", encoding="utf-8") as f:
        f.write("<!doctype html><meta charset=utf-8><title>Review: old copies to trash</title>"
                "<style>body{font:15px system-ui;margin:24px;max-width:900px}td,th{padding:4px 10px;text-align:left}"
                "tr:nth-child(even){background:#f3f3f3}.n{text-align:right}</style>"
                f"<h1>{len(items)} old copies to move to Trash</h1><p>Each has a new free copy already uploaded. "
                "Links open the <b>old</b> copy.</p><table><tr><th>#</th><th>Name</th><th>Taken</th><th>Kind</th><th>Albums</th>"
                f"<th class=n>MB</th></tr>{rows}</table>")
