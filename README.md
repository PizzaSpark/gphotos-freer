# gphotos-freer

Make your Google Photos library stop using your Google storage, without losing anything.

Original Pixel phones get free, unlimited Google Photos backup. A ReVanced-patched Google Photos
app makes Google think you're on one. This tool uses that to:

- **Find** every photo and video that's using your storage (it asks Google directly, so no Takeout download).
- **Move them onto free storage:** download each one, re-upload it the free way, check the new copy
  arrived, then move the old copy to Trash. Your library looks the same; it just stops counting.
- **Upload new photos and videos from your PC** for free, without your phone.
- **Check every month** whether the trick still works, and refuse to upload if it doesn't.

**Last tested and working: December 25, 2026.** An old date doesn't mean it stopped working, only that
nobody has written down a newer test. To see if it works today, run the tool's check: it uploads one tiny
picture and asks Google whether it takes up space.

> [!WARNING]
> **Read this first.**
> - This is an unofficial hobby project, not made or approved by Google. It comes with no guarantee: if something
>   goes wrong with your photos or your account, that's **on you, not on the people who made it**.
> - Pretending to be a Pixel goes against Google's terms of service. Google could close the trick
>   at any time, and in the worst case could act on your account. Use it at your own risk.
> - The tool uses Google Photos' **undocumented** website and mobile-app functions. If Google
>   changes them, the tool breaks until it's updated.
> - The PC tool keeps dates, quality, **your albums and favourites**. Re-uploaded items still **lose comments and their
>   place in shared albums**: the tool doesn't add to those, because the other people would see it.
>   If an album has its own order or cover photo, check it afterwards.
>   Face groups are recalculated by Google. Edits, captions and places you added in Google Photos can be lost too,
>   because the original file is what gets copied. Motion photos (Pixel, Samsung) are copied with their video. iPhone Live Photos
>   keep it in a second file, so they're left as they are.
> - Old copies are only ever moved to **Trash** (restorable for 60 days). The tool never empties
>   Trash; you do that yourself once you're happy.

## Which one do you need?

| You have | Get |
|---|---|
| A Windows PC | The computer tool: follow [The easy way](#the-easy-way-windows) below. It moves old photos onto free storage and uploads new ones. |
| A Mac | The same tool: follow [On a Mac](#on-a-mac) below. New, and not yet tried on a real library from a Mac. |
| An Android phone | The [Android app](android/README.md#install). It backs up new photos by itself and frees up space. Still an early test version. |

They work on their own; you only need the one you want.

## The easy way (Windows)

Open **PowerShell** from the Start menu, paste this and press Enter:

```powershell
irm https://raw.githubusercontent.com/PizzaSpark/gphotos-freer/main/install.ps1 | iex
```

It installs the tool, lists any free programs that are missing (Python, ExifTool, Chrome), asks before installing
them, then opens a menu where you just pick numbers. Start with **1**, Set up.

- **Next time:** open **gphotos-freer** from the Start menu.
- **To update:** the menu tells you when there's a new version; pick **Update**. Running the same command again works
  too. Your sign-ins and progress stay.
- **Already have the zip version?** Run the command too. It looks for your old copy and offers to copy your sign-ins
  and progress over. The old copy isn't changed.

It lives in `%LOCALAPPDATA%\gphotos-freer`. To remove it, delete that folder and the Start menu shortcut.

### Or with the zip

1. On the GitHub page, click **Code -> Download ZIP**, then right-click the zip and pick **Extract All**.
2. Open the extracted folder and double-click **`Start.bat`**. If Windows shows a blue warning, that's because
   the file came from the internet: click **More info -> Run anyway** if you trust where you got it.
3. It lists any free programs that are missing (Python, ExifTool, Chrome), asks before installing them,
   then opens a menu where you just pick numbers. Start with **1**, Set up.

Next time, double-click `Start.bat` again and it goes straight to the menu.

To update a zip copy, use the command above, or extract the new zip and copy what's inside over your old folder,
replacing the files. Keep the `work` folder: your sign-ins and progress are in it.

## On a Mac

Open **Terminal** (press Cmd+Space, type `Terminal`), paste this and press Enter:

```bash
/bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/PizzaSpark/gphotos-freer/main/install.sh)"
```

It asks before downloading the free programs it needs (Python and ExifTool). Those go into the tool's own folder, so
it needs no admin password and changes nothing else on your Mac. If Google Chrome is missing, it opens Chrome's
download page. Then it opens the same menu; start with **1**, Set up.

- **Next time:** open **gphotos-freer** with Spotlight (Cmd+Space).
- **To update:** pick **Update** in the menu when there's a new version, or run the same command again.
- **If macOS asks** whether Terminal may open your Desktop, Documents or Downloads, allow it if your photos are there.
- **Photos in Apple's Photos app:** select them, pick **File > Export > Export Unmodified Originals**, and upload that folder.
- The Mac stays awake while the tool is open, but closing the lid still puts it to sleep.

It lives in the `gphotos-freer` folder in your home folder. To remove it, delete that folder and
`gphotos-freer` in the Applications folder inside your home folder.

### Signing in

Setup opens a Google sign-in page in the tool's own Chrome window. You type your email and password there
yourself and click **I agree**. If Google asks whether the account is for you or a child, pick the first
option (for yourself). No phone, emulator or patched app needed.

## What you need

`Start.bat` and the Mac command take care of the first two.


- A Windows PC or a Mac with **Python 3.11+** and **Google Chrome** (or Edge)
- **ExifTool**: `winget install OliverBetz.ExifTool` (or `scoop install exiftool`), on a Mac `brew install exiftool`
- **Only if signing in with the browser fails:** an Android device running a **ReVanced-patched Google Photos** + **ReVanced GmsCore**,
  to get your sign-in token. Either:
  - your own Android phone with USB debugging on (setup downloads adb for you, ~10 MB), or
  - an emulator on your PC (setup downloads it for you, ~4 GB, no Android Studio needed).

  Setup can only prepare these on Windows. On a Mac, install adb and the two apps yourself.

  If you pick the Android way, `gphotos-freer setup` asks which one you want and only downloads what that choice needs.

  You have to patch Google Photos yourself (this repo doesn't include it): use
  [ReVanced Manager](https://revanced.app) / its CLI with the Google Photos patches, or another
  ReVanced builder. Install [ReVanced GmsCore](https://github.com/ReVanced/GmsCore/releases)
  (the `-signed.apk`, not `-hw-signed`) alongside it.

## Install by hand

```bash
git clone https://github.com/PizzaSpark/gphotos-freer
cd gphotos-freer
pip install -e .
```

That gives you the `gphotos-freer` command. Run it with nothing after it to get a menu where you
just pick numbers (set up, see what takes space, free up space, upload, check). Everything below
can also be typed as a command.

## One-time setup

**1. Get your sign-in token.**

```bash
gphotos-freer setup
```

Pick **In a browser window**, type your email, then sign in on the Google page that opens and click **I agree**
(if the page keeps loading after that, that's fine). To do only this step: `gphotos-freer auth --browser`.

The Android way, if the browser way fails: setup asks whether you're using your phone or an emulator, downloads and installs what's needed,
then waits while you open the patched Photos and sign in (you type your Google password yourself).
It also asks for the path to your patched Photos `.apk` (press Enter if it's already installed).

Already have a device ready? Open the patched Photos, sign in, and run `gphotos-freer auth` instead.

It saves the token to `gp_auth.txt` in that account's folder in `work/accounts/`. **That file is like a password for your Google account:
never share it or commit it** (it's already in `.gitignore`). If it doesn't find the token, it
tells you how to re-trigger the sign-in.

If you used a phone or emulator, it isn't needed anymore: uploads go straight from your PC.

**2. Sign in to the tool's browser window.** (`setup` offers to do this and step 3 for you.)
The first command that needs it opens a **separate Chrome window** with its own profile (not your
normal Chrome). Sign in to Google there once; it remembers you.

**3. Check the trick works for your account:**

```bash
gphotos-freer check
```

`STILL FREE` = good to go. `NOT FREE ANYMORE` = stop.

## More than one Google account

The menu lists your accounts when you have more than one; pick a number. **Switch or add an account** in the
menu finds the ones signed in to the tool's Chrome window, or lets you sign in to another.

With commands, add `--account`:

```bash
gphotos-freer scan --account second@gmail.com
```

Without it, the last account you used is used again (its email is printed first).

Each account needs its own one-time setup (`gphotos-freer setup --account second@gmail.com`) before it can
upload or free up space; scanning works without it. Each keeps its own token, scans and progress in
`work/accounts/<email>/`. The tool stops if Chrome isn't signed in to the account you picked.

## Free up your storage

See what's using space (read-only):

```bash
gphotos-freer scan
```

Then do it all in one go (needs free disk of about the total size + 20%):

```bash
gphotos-freer run --all
```

Or in rounds of up to 10 GB, so you never need more than ~12 GB free disk (this is the default):

```bash
gphotos-freer run
```

Each round: download → upload free → check every new copy arrived → show you a review page and ask
you to type `DELETE <n>` → move the old copies to Trash → delete the round's files from your PC.
Stop any time; run it again to carry on.

When it's done, check [one.google.com/storage](https://one.google.com/storage). You can restore the old copies from
Trash for 60 days. If your storage hasn't gone down after a few hours, empty the Trash in Google Photos.

Options: `--all` (one round with everything), `--chunk-gb 5` (smaller rounds), `--rounds 1` (just one round),
`--which shared|own|video` (only that kind), `--yes` (don't ask before trashing each round).

## Upload new photos and videos for free

```bash
gphotos-freer upload "D:\Photos\Trip 2026"
```

Files or folders. Your files aren't changed (it works on copies). Big folders go up in parts of about 2 GB, so you need
3-5 GB of free disk (more if a single video is bigger than 2 GB). If it stops, run it again to carry on.
Missing dates are filled in
from file names like `IMG_20250107_154557.jpg` or `Screenshot_20200512-130051.jpg`.

## Monthly check

Run `gphotos-freer check` now and then. `run` and `upload` also run it first and refuse to
continue if uploads would count toward your storage. Results are logged in `check-history.jsonl` in the account's folder.

## Other commands

| Command | What it does |
|---|---|
| `setup` | Guided one-time setup (sign-in, check) |
| `auth` | Just get the sign-in token (`--browser`, or from an already signed-in device) |
| `storage` | Show how full the account is: Drive, Gmail and Photos |
| `scan` | List what takes up space (`space-scan.json`) |
| `download --batch NAME` | Download originals of what takes up space |
| `trash --batch NAME` | Verify new copies, then trash the old ones (with review) |
| `audit TAKEOUT_FOLDER` | Older method: estimate from a Google Takeout export |
| `push` / `delete` | Older method: upload via the emulator / trash by clicking in the browser |

Everything the tool creates lives in `work/` (photos, logs, token, browser profile) and is
git-ignored.

## Credits

Built on the work of [xob0t](https://github.com/xob0t):
[gpmc](https://github.com/xob0t/google_photos_mobile_client) (mobile upload protocol) and
[Google Photos Toolkit](https://github.com/xob0t/Google-Photos-Toolkit) (web API), plus
[ReVanced](https://revanced.app).
