# TV Guide for Google TV

A channel guide for the Google TV Streamer (and other Android TV / Google TV boxes) that shows
UK Freeview listings in a grid, plus the channels from your NOW memberships and TNT Sports
(HBO Max). Pick a programme and it opens that channel live in the right app: BBC iPlayer, ITVX,
Channel 4, Freely, NOW or HBO Max.

## How it works

- **Listings** come from the feed behind [freeview.co.uk's TV guide](https://www.freeview.co.uk/tv-guide):
  today and tomorrow for your region, cached for 6 hours. Pick your region in Settings.
  Listings for NOW and TNT Sports channels come from Sky's TV guide feed (the one behind
  sky.com's guide); pick which you subscribe to in Settings → **Subscriptions**.
- **Which app plays which channel** is set in [`app/src/main/assets/catalog.json`](app/src/main/assets/catalog.json):

  | Channels | App |
  |---|---|
  | BBC One, Two, Three, Four, CBBC, CBeebies, BBC News, Parliament, Scotland, ALBA | BBC iPlayer |
  | ITV1, ITV2, ITV3, ITV4, ITVBe | ITVX |
  | Channel 4, E4, E4 Extra, More4, Film4, 4seven | Channel 4 |
  | Everything else on Freeview (and the fallback for the above) | Freely |
  | NOW Entertainment, Cinema, Sports channels | NOW |
  | TNT Sports 1–4 | HBO Max |

- **Opening a channel**: for each channel the app tries, in order:
  1. a live-channel link (e.g. `https://www.bbc.co.uk/iplayer/live/bbcone`) sent straight to the app;
  2. the channel from the TV's shared channel database, if an app has published it there
     (the app asks for the "TV listings" permission on first start to read it);
  3. otherwise it just opens the app.

  Hold **OK** on a channel to choose a different app for it (remembered) or to hide it.

## Install on the Google TV Streamer

1. Get the APK: open the **Actions** tab of this repository, pick the latest successful
   **Build APK** run, and download the `tv-guide-apk` artifact (a zip containing the APK).
   Or build it yourself: `./gradlew assembleRelease` with the Android SDK installed
   (Android Studio does this), output in `app/build/outputs/apk/release/`.
2. On the Streamer: Settings → System → About → click **Android TV OS build** 7 times to
   enable developer options, then allow installing unknown apps for the app you'll use.
3. Install it, either:
   - with the **Downloader** app (from the Play Store): upload the APK somewhere you can reach
     by URL, or
   - with `adb` from a computer on the same Wi-Fi: enable **Network debugging** in Developer
     options, then `adb connect <streamer-ip>` and `adb install app-release.apk`.
4. Open **TV Guide** from the Apps row. Tip: put it in your favourites row.

## Updates

Every push to `main` builds a new version and publishes it as a GitHub release. The app checks
for a newer release when it opens (at most every 12 hours), and from Settings → **Check for
updates**. Choose **Install** and Android asks you to confirm; your settings are kept.

The first time, Android asks you to allow TV Guide to install apps (Settings → Apps →
Security & restrictions → Unknown sources → TV Guide).

Setup this needs, once, in the repository's **Settings → Secrets and variables → Actions**:

- `SIGNING_PASSWORD`: the password of `signing/release.p12`, the key every version is signed
  with. Android only installs an update signed with the same key as the installed app, so keep
  this password safe: if it's lost, the next install needs an uninstall first.
- While the repository is **private**, the app can't see its releases without a token: create a
  [fine-grained token](https://github.com/settings/personal-access-tokens/new) for this
  repository only, with **Contents: Read-only**, and save it as `UPDATE_TOKEN`. It's built into
  the APK. Not needed if the repository is public.

## Remote control

| Button | Action |
|---|---|
| D-pad | Move around the guide (left/right moves through time) |
| OK | Watch the channel live, or a finished programme on catch-up |
| Hold OK / Menu | Choose the app, add to / reorder favourites, watch from the start, or hide the channel |
| Left past now | Scroll back through today's earlier programmes (greyed out if not on catch-up) |
| Channel up/down | Page through channels |
| Fast-forward / rewind | Jump 2 hours |
| Up from the top row | Search and Settings |
| Search button | Search |

## Search

Press **Search** at the top of the guide (or the remote's search button) and type a programme or
film. Results show:

- **On TV**: when it's on in the next couple of days, and on which channel. Choose one to watch
  it live or jump to it in the guide.
- **On catch-up**: earlier showings today that can still be watched.
- **On demand in iPlayer, ITVX and Channel 4**: from each service's own website search. Choose
  one to open it in that app. These searches aren't official APIs, so a service can stop
  answering if its website changes; the screen says when one couldn't be searched.

## Favourites, catch-up and the home screen row

- **Favourites** (★) sit at the top of the guide, in the order you set with *Move up in favourites*.
- **Catch-up** uses the on-demand links Freeview publishes for each programme (mostly BBC, ITV
  and Channel 4). The hero shows *CATCH UP* when one is available.
- **"On now" row**: the app adds a row to the TV's home screen showing what's on now on your
  favourites (or the first channels). Google TV doesn't always show rows from other apps; if it
  doesn't appear, look under *Customise channels* on the home screen. Turn it off in Settings.

## Things still to check on a real device

These were written without access to a Streamer, so they need trying out. Settings →
**Check my apps and test channel links** shows what the app found and lets you try each link.

- **Package names.** Apps are found by package name, or failing that by their name on the home
  screen ("iPlayer", "ITV…", "Channel 4", "Freely"). The diagnostics screen lists every
  installed app with its package name.
- **Live links.** BBC iPlayer opens channels with `live.bbctvapps.co.uk/…?deeplink=tv/playback/<channel id>` (confirmed for BBC One). TV apps often ignore web links. If a channel only opens the app's home
  screen, the link in `catalog.json` needs changing; the app's accepted links can be listed
  with `adb shell dumpsys package <package.name>` (look under "Activity Resolver Table").
  ITVX and Channel 4 links are confirmed working (E4 Extra and 4seven codes are still guesses).
- **Freely, NOW and HBO Max** links aren't known yet, so these open on their home screens.
- **NOW's channel list** is a best guess at what each membership includes; hide any you don't get
  (hold OK on the channel).

## Project layout

- `FreeviewParser.kt` / `GuideRepository.kt`: download and parse listings
- `Catalog.kt` + `assets/catalog.json`: channel → app rules
- `Launching.kt`: find installed apps, read the TV channel database, open channels
- `MainActivity.kt` / `GuideAdapter.kt`: the guide grid and remote-control handling
- `SettingsActivity.kt`, `DiagnosticsActivity.kt`

Listings data belongs to Freeview and the broadcasters; this app is for personal use.
