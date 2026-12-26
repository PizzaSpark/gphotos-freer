# Photos Freer for Android

Backs up photos from your phone to Google Photos without using storage, with no ReVanced app needed.
You keep using the normal Google Photos app to look at your photos (turn its own backup off).

**Last tested and working: December 25, 2026.** An old date doesn't mean it stopped working, only that
nobody has written down a newer test. The app checks by itself before it uploads.

> [!WARNING]
> Unofficial, not made or approved by Google, and it comes with no guarantee. Pretending to be a Pixel goes against
> Google's terms: they could block it at any time, or act on your account. **You use it at your own risk.**

**Early test version.** What it does:

- Backs up the folders you choose by itself, every few hours on Wi-Fi. Each Google account has its own folders. Turn off backup in Google Photos first.
- Uploads photos and videos you pick, also while the app is closed.
- Checks that uploads are still free before it uploads, and shows how full your storage is.
- Swaps old items that use storage for free copies, all in one go. If Wi-Fi drops, it waits for it. You review the copies
  before anything goes to Trash. Tested with 300 pictures and with a 2.2 GB video, but not with thousands of items.
- Switches between Google accounts.

It needs access to all your photos: without it, Android removes the place, date and name from what's uploaded.
If the phone shows battery options, pick **No restrictions**, or automatic backup may stop.

Items moved this way keep their albums and favorites, but not their place in shared albums: the app doesn't add to
those, because the other people would see it. Edits, comments, captions and places added in Google Photos can be lost too. Live Photos, HEIC motion photos, unusual file types, and items
whose date was changed are left as they are.

## Install

Needs Android 8 or newer.

1. On your phone, open the [Releases page](https://github.com/PizzaSpark/gphotos-freer/releases) and download the
   file ending in **`.apk`**.
2. Open it. If your phone says it can't install apps from this source, tap **Settings**, allow it, and go back.
   Play Protect may warn that it doesn't know the app: only go on if you trust where you got it.
3. Open **Photos Freer**, tap **Choose Google account**, and sign in on Google's page.
4. In the Google Photos app, turn **Backup** off, or it can use your storage.
5. Back in Photos Freer, tap **Choose folders** to turn on automatic backup.

The app looks for a newer version on GitHub once a day and tells you when there is one (from version 1.1.0 on). Tap
**Download update** and open the file. Your sign-ins stay.

## Build

Needs JDK 17+ and the Android SDK (put its path in `local.properties` as `sdk.dir=...`).

```bash
./gradlew :shared:jvmTest :androidApp:assembleDebug
```

The APK lands in `androidApp/build/outputs/apk/debug/`.

For a release, raise `versionCode` and `versionName`, then run `./gradlew :androidApp:assembleRelease`. It's signed with
`keystore/release.jks`, which isn't in git. Keep a copy of the `keystore` folder: updates only install if they're signed
with the same key.

- `shared/`: sign-in, uploads and the screens, in Kotlin Multiplatform so an iPhone app could reuse them.
- `androidApp/`: the Android parts (sign-in page, photo picker, encrypted sign-ins, background work, the hidden Google Photos page).
- The website helpers come from the PC tool (`../gphotos_freer/webapi.js`), so both get fixed together.
