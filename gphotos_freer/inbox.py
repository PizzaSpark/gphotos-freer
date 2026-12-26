"""`upload`: send photos/videos from the PC to Google Photos for free.

Your files are never changed: they're copied to a staging folder first. In the copy, a missing
date is filled in from the file name (e.g. Screenshot_20200512-130051.jpg) so it lands on the
right day in Google Photos.
"""
from __future__ import annotations

import contextlib
import datetime as dt
import errno
import glob
import json
import os
import re
import shutil
import sys
import time

from . import device
from .prepare import ExifTool
from .takeout import MEDIA_EXTS, VIDEO_EXTS

BATCH_BYTES = 2_000_000_000
BATCH_FILES = 500
SPARE_BYTES = 1_000_000_000  # always left free on the disk
RECHECK_SECONDS = 3600       # Google could close the trick in the middle of a long upload
MAC_LIBRARY = ".photoslibrary"
PROGRESS = "upload-progress.json"  # files already sent by an upload that isn't finished

_PATTERNS = [
    # 20190915_075026, IMG_20250107_154557, VID_20241228_190846, Screenshot_20200512-130051, PXL_20230101_120000
    re.compile(r"(?<!\d)((?:19|20)\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])[-_ T.]?([01]\d|2[0-3])[-_.:]?([0-5]\d)[-_.:]?([0-5]\d)(?!\d)"),
    # date only: 2020-05-12, 20200512
    re.compile(r"(?<!\d)((?:19|20)\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])(?!\d)"),
]
_EPOCH_MS = re.compile(r"(?:FB_IMG|received|IMG)_(1[3-9]\d{11})(?!\d)")  # FB_IMG_1735052659874


def date_from_name(name: str) -> dt.datetime | None:
    """Best-effort local date/time from a file name, or None."""
    m = _EPOCH_MS.search(name)
    if m:
        return dt.datetime.fromtimestamp(int(m.group(1)) / 1000)
    for rx in _PATTERNS:
        m = rx.search(name)
        if m:
            parts = [int(g) for g in m.groups()] + [0, 0, 0]
            try:
                return dt.datetime(*parts[:6])
            except ValueError:
                continue
    return None


def collect(paths: list[str]) -> list[str]:
    files = []
    for p in paths:
        if os.path.isdir(p):
            for root, dirs, names in os.walk(p):
                if any(part.endswith(MAC_LIBRARY) for part in os.path.abspath(root).split(os.sep)):
                    print(f"Skipped the Mac's own photo library ({root}): most of it is thumbnails. To upload those photos, "
                          "open the Photos app, select them, pick File > Export > Export Unmodified Originals, "
                          "then upload that folder.")
                    dirs.clear()
                    continue
                files += [os.path.join(root, n) for n in sorted(names)]
        elif os.path.isfile(p):
            files.append(p)
    # Macs put a small "._" file next to each photo on some drives; it isn't a photo.
    return [f for f in files if os.path.splitext(f)[1].lower() in MEDIA_EXTS and not os.path.basename(f).startswith("._")]


def _batches(files: list[str]) -> list[list[str]]:
    """Split files into groups of up to BATCH_BYTES (a bigger file gets its own)."""
    groups: list[list[str]] = []
    size = 0
    for f in files:
        n = os.path.getsize(f)
        if not groups or size + n > BATCH_BYTES or len(groups[-1]) >= BATCH_FILES:
            groups.append([])
            size = 0
        groups[-1].append(f)
        size += n
    return groups


def _key(path: str) -> str:
    """Changes when the file changes, so an edited file is uploaded again."""
    st = os.stat(path)
    return f"{os.path.normcase(os.path.abspath(path))}|{st.st_size}|{st.st_mtime_ns}"


def _load_progress(work: str) -> set[str]:
    try:
        with open(os.path.join(work, PROGRESS), encoding="utf-8") as f:
            return set(json.load(f))
    except (OSError, ValueError):
        return set()


def _save_progress(work: str, done: set[str]) -> None:
    path = os.path.join(work, PROGRESS)
    if not done:
        if os.path.exists(path):
            os.remove(path)
        return
    with open(path + ".tmp", "w", encoding="utf-8") as f:
        json.dump(sorted(done), f)
    os.replace(path + ".tmp", path)


def _stage(et: ExifTool, src: str, out: str, names: set[str]) -> tuple[str, bool]:
    """Copy one file to `out` and fill in a missing date. Returns (copy, whether a date was added)."""
    base, ext = os.path.splitext(os.path.basename(src))
    name, k = base + ext, 1
    while name.lower() in names:
        name = f"{base}_{k}{ext}"
        k += 1
    names.add(name.lower())
    dst = os.path.join(out, name)
    shutil.copy2(src, dst)
    is_video = ext.lower() in VIDEO_EXTS
    tag = "-QuickTime:CreateDate" if is_video else "-DateTimeOriginal"
    has = et.run("-s3", tag, dst).strip()
    when = date_from_name(os.path.basename(src)) if not has or has.startswith("0000") else None
    if not when:
        return dst, False
    if is_video:  # QuickTime dates are stored in UTC
        u = when.astimezone(dt.timezone.utc).strftime("%Y:%m:%d %H:%M:%S")
        et.run("-overwrite_original", "-m", f"-QuickTime:CreateDate={u}", dst)
    else:
        et.run("-overwrite_original", "-m", f"-DateTimeOriginal={when.strftime('%Y:%m:%d %H:%M:%S')}", dst)
    os.utime(dst, (when.timestamp(), when.timestamp()))
    return dst, True


def _mention_leftovers(work: str) -> None:
    """Versions before 1.1.0 kept their copies when an upload failed."""
    folders = glob.glob(os.path.join(glob.escape(work), "staged", "inbox-*", ""))
    size = sum(os.path.getsize(os.path.join(d, f)) for d in folders for f in os.listdir(d))
    if size:
        print(f"Note: copies from earlier unfinished uploads still use {size/1e6:.0f} MB in "
              f"{os.path.abspath(os.path.join(work, 'staged'))} (the inbox- folders). "
              "You can delete those if you still have the originals.")


def upload(paths: list[str], work: str = "work", serial: str | None = None, keep_on_emulator: bool = False) -> int:
    """Upload in small batches, so it needs little free disk and can carry on where it stopped."""
    from . import auth
    from .check import check
    from .uploader import upload_folder
    from .web import _upload_keys
    files = collect(paths)
    if not files:
        print("No photos or videos found.")
        if sys.platform == "darwin":
            print("If there are some, your Mac may be keeping Terminal out of that folder. Allow it in System Settings > "
                  "Privacy & Security > Files and Folders, then try again.")
        return 1
    print("Safety check: is uploading still free?")
    if check(work) != 0:
        print("Stopping. Nothing was uploaded.")
        return 1
    checked = time.time()
    _mention_leftovers(work)

    done = _load_progress(work)
    keys = {f: _key(f) for f in files}
    todo = [f for f in files if keys[f] not in done]
    if len(todo) < len(files):
        print(f"Carrying on from last time: {len(files) - len(todo)} of {len(files)} files are already uploaded.")
    batches = _batches(todo)
    size = sum(os.path.getsize(f) for f in todo)
    print(f"{len(todo)} files to upload ({size/1e6:.0f} MB) in {len(batches)} part(s). Your originals are not changed.")

    direct = bool(auth.load(work))
    stamp = time.strftime("inbox-%Y%m%d-%H%M%S")
    names: set[str] = set()  # across all parts, so kept emulator copies never overwrite each other
    failed: list[str] = []
    dated, empty_parts = 0, 0
    et = ExifTool()
    try:
        for i, group in enumerate(batches, 1):
            if time.time() - checked > RECHECK_SECONDS:
                print("Checking again that uploading is still free...")
                if check(work) != 0:
                    print("Stopped. Run the same upload again later to carry on.")
                    return 1
                checked = time.time()
            sizes = [os.path.getsize(f) for f in group]
            need = sum(sizes) + max(sizes) + SPARE_BYTES  # filling in a date briefly makes a second copy
            os.makedirs(work, exist_ok=True)
            free = shutil.disk_usage(os.path.abspath(work)).free
            if free < need:
                print(f"Not enough free disk space for the next part: need {need/1e9:.1f} GB, have {free/1e9:.1f} GB. "
                      "Free up some space, then run the same upload again to carry on.")
                return 3
            print(f"\nPart {i} of {len(batches)}: {len(group)} files ({sum(sizes)/1e6:.0f} MB)")
            batch = f"{stamp}-{i:03d}"
            out = os.path.join(work, "staged", batch)
            os.makedirs(out)
            try:
                staged: dict[str, str] = {}  # copy's name -> original
                for f in group:
                    try:
                        dst, added = _stage(et, f, out, names)
                    except OSError as e:
                        if e.errno == errno.ENOSPC:
                            raise
                        print(f"  can't read {f} ({e.strerror or e})")
                        failed.append(f)
                        continue
                    staged[os.path.basename(dst)] = f
                    dated += added
                if not staged:
                    continue
                try:
                    ok = upload_folder(out, work, serial)
                except ValueError as e:  # the uploader doesn't take any of these files
                    print(f"  {e}")
                    ok = False
                sent = set(_upload_keys(work, batch)) if direct else set(staged) if ok else set()
                done |= {keys[f] for name, f in staged.items() if name in sent}
                _save_progress(work, done)
                failed += [f for name, f in staged.items() if name not in sent]
                if ok and not direct and not keep_on_emulator:
                    _remove_from_emulator(list(staged), serial)
                empty_parts = 0 if sent else empty_parts + 1
            finally:
                shutil.rmtree(out, ignore_errors=True)
                with contextlib.suppress(FileNotFoundError):
                    os.remove(os.path.join(work, "staged", f"{batch}-upload.json"))
            if empty_parts == 2:
                print("Two parts in a row failed completely, so this stopped. Check your internet, "
                      "then run the same upload again to carry on.")
                return 2
    finally:
        et.close()

    if dated:
        print(f"Filled in the date from the file name for {dated} file(s).")
    if failed:
        print(f"\n{len(failed)} file(s) weren't uploaded:")
        for f in failed[:10]:
            print(f"  {f}")
        if len(failed) > 10:
            print(f"  ...and {len(failed) - 10} more")
        print("The rest are backed up. Run the same upload again to retry only these.")
        return 2
    _save_progress(work, done - set(keys.values()))
    print("Done. Everything is backed up for free, and your own files are untouched.")
    return 0


def _remove_from_emulator(names: list[str], serial: str | None) -> None:
    for s in range(0, len(names), 50):
        quoted = " ".join("'" + device.CAMERA_DIR + "/" + n.replace("'", "'\\''") + "'" for n in names[s:s + 50])
        device.adb("shell", "rm -f " + quoted, serial=serial, check=False)
