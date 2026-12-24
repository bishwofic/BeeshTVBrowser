# BEESH Browser

A web browser made for the TV remote. A pointer moves over everything with the arrow keys, like a
mouse: OK clicks, pushing past an edge scrolls. The bar above the page has back, forward, reload, home,
the address, voice search, ad blocking, desktop site and zoom.

Built on the TV's own Android System WebView (Chromium), so pages render like they do in Chrome. It
pairs with [BEESH Launcher](https://github.com/bishwofic/BeeshTVLauncher) but works on its own.

![Home page](docs/home.jpg)

| First run | Keyboard |
|---|---|
| ![First-run setup](docs/setup.jpg) | ![The on-screen keyboard](docs/keyboard.jpg) |

| A website | Settings, over the website |
|---|---|
| ![Cricbuzz in BEESH Browser](docs/site.jpg) | ![Settings as a frosted card](docs/settings.jpg) |

## Features

- **A home page** with the weather and time, a big search box and your shortcuts (hold OK on one
  to remove it). It's plain dark to start with; **Settings → Appearance → Background → Frosted TV
  Home** puts your TV's Home screen behind it instead (from BEESH Launcher), heavily blurred with a
  fine grain so text stays easy to read.
- **A pointer for the D-pad that jumps.** A tap on an arrow takes it straight to the next link,
  button, field or video that way, scrolling it into view if it's just off screen, like a games
  console. It goes into video players too, onto their play, volume and fullscreen buttons, even when
  the player is a frame from another site, on sites you've zoomed, and where
  the site lays an invisible sheet over the player to catch the first tap; on the browser's own bar it steps along its buttons. Hold the arrow to move it freely instead: it starts slow for precise aim and speeds up.
  Jumping can be turned off under **Settings → Sites**. OK clicks (hold for a long press), hovering opens menus, and pushing the pointer against
  any edge scrolls whatever is under it, inner panes included. Page Up / Down and Channel Up / Down
  scroll a screen at a time.
- **Type with your phone**: the phone key on the keyboard hands the field to the TV's own keyboard, so
  the Google TV app on a phone, or any keyboard paired with the TV, types into it.
- **Change part of an address** without retyping it: the ◀ ▶ keys either side of space clear the
  selection and move the cursor a letter at a time. With a mouse, click the address again to put the
  cursor where you click.
- **Suggestions from history** in a strip above the keys as you type an address; Up, then OK, opens one.
- **One box for everything.** Type a web address to open it, or anything else to search Google,
  DuckDuckGo, Bing or Brave. The microphone button searches by voice.
- **DNS protection**, AdGuard by default: every site is checked with the DNS service you pick (AdGuard,
  AdGuard Family, Cloudflare, Cloudflare Family, OpenDNS, OpenDNS FamilyShield, Quad9, or off) over
  encrypted DNS, and what it blocks doesn't load. Android doesn't let an app change the DNS server
  the page engine uses, so the TV's own DNS still does the lookups (`install.sh` in BEESH Launcher
  sets that to AdGuard too).
- **Ad and tracker blocking**, on by default. It starts with a built-in list and switches to
  [Steven Black's hosts list](https://github.com/StevenBlack/hosts) (about 80,000 ad and malware hosts),
  refreshed weekly. The bar shows how many requests were blocked on the page, and the shield turns
  blocking off for one site that won't work with it.
- **No "turn off your ad blocker" walls**, on every site. Sites test for an ad blocker by loading a
  well-known ad script; that test passes here (with nothing loaded, so still no ads), even when it's
  the TV's own DNS doing the blocking. The usual detector scripts are told there's no ad blocker, and
  a wall that shows anyway is taken off the page, with its dimmed backdrop, so you can scroll again.
- **Video players that just play.** Players inside frames often stop with "sandboxed iframe" or
  "disable your popup blocker" messages. Frames are never sandboxed, pop-ups get a harmless stand-in
  instead of a window, and the browser doesn't tell sites it's an app (no X-Requested-With header).
- **Streams from far-away servers keep up.** A live stream comes in pieces of a few seconds each, and
  from a server on the other side of the world one connection carries less than a 1080p stream
  needs, so it plays, stops for more, and the player reloads. Each piece is fetched over four
  connections at once instead, which together keep ahead of the picture.
- **Pop-ups blocked**: a link you click opens in the tab, anything a page tries to open on its own
  doesn't.
- **Desktop site** per site, for the odd site that still needs a Windows browser; every site already
  opens in its full desktop layout, fitted to the screen. Fitted to whichever screen it's on: a TV
  with room for more lays pages out at its own width, at 100%, instead of enlarging a smaller one.
- **Zoom** per site, from 50% to 200%, remembered for next time.
- **Full-screen video** with Back to leave it. When a video with sound starts, a small **Full screen**
  button appears at the bottom for a few seconds. The screen stays on while a video plays, so the TV's
  screensaver and display timer wait, and with **Lighter pages** on the page behind it drops its blur
  and looping animations until the video stops. Lighter pages also stops stream players sharing
  video with other viewers (peer-to-peer over WebRTC), which costs a TV a core and stalls the stream,
  and mends a stream that has turned into a slide show: one dropping most of its frames is put back in
  step, and if that doesn't help its player is loaded again.
- **Downloads**, under History: files from websites are saved by the TV's own download service to its
  Downloads folder, with progress, and a button to open them when they're done. Apps (APKs) open in
  the TV's installer; pictures, videos and music with no app to open them open in a tab.
- **Back where you left off**: opening the browser again brings back the tab you were on, at the page
  you were on (stream pages that change without loading included), not the home page.
- **Opens web links from other apps**: choose BEESH Browser and Always when the TV asks.
- **Updates itself** from this repo's GitHub releases, like BEESH Launcher.
- Small: about 500 KB, since the page engine is the TV's own.

## Using it

| Remote | |
|---|---|
| Arrows | Jump the pointer to the next link that way; hold to move it freely; push past an edge to scroll |
| OK | Click; hold for a long press |
| Menu | Type in the address |
| Back | Previous page; from the first page, the home page; there, twice to close |
| Page Up / Down, Channel Up / Down | Scroll a screen at a time |

In the bar, from the left: back, forward, reload, home, the address, voice search, ad blocking on
this site (with the number blocked), desktop site, zoom out, zoom in, and settings. The site-only
buttons are hidden on the home page. Menu puts the D-pad in the bar for typing; Down or Back leaves it.

**Settings** has the search engine, the home page background, DNS protection, pop-up blocking, ad
blocking and its list, desktop sites by default, clearing cookies and history, and updates.

## Install

You need a computer with `adb` on the same Wi-Fi as the TV (`brew install android-platform-tools` on
a Mac). Works on Android TV and Google TV running Android 9 or newer.

1. On the TV, open **Settings → System → About** and press OK on **Android TV OS build** seven times.
   Go back to **Settings → System → Developer options** and turn on **USB debugging**.
2. Find the TV's IP address in **Settings → Network & Internet** (select your Wi-Fi network).
3. Download this repo (or just `dist/BeeshTV-Browser-2.14.apk` and `install.sh`) and run:

   ```bash
   ./install.sh 192.168.1.20
   ```

`install.sh` installs the APK, lets it install its own updates, and opens it. To remove it:
`./install.sh 192.168.1.20 --undo`.

Without a computer, download `BeeshTV-Browser-2.14.apk` from the
[latest release](https://github.com/bishwofic/BeeshTVBrowser/releases/latest), copy it to the TV (a USB
stick, LocalSend, or a downloader app) and open it.

## Updates

New versions are published as [GitHub releases](https://github.com/bishwofic/BeeshTVBrowser/releases).
The browser looks for one every six hours, downloads it in the background, and shows **Update** in
the bar when it's ready. The TV asks you to confirm before it installs.

To publish one: bump `android:versionCode` and `android:versionName` in `browser/AndroidManifest.xml`,
then run `./release.sh`, which builds the APK and publishes it as release `v<versionName>` with the
GitHub CLI. Keep `browser/debug.keystore`: an update signed with a different key won't install over
the old one.

## Build it yourself

No Gradle, just the SDK command-line tools:

```bash
brew install openjdk@17 android-commandlinetools
yes | JAVA_HOME=/opt/homebrew/opt/openjdk@17 sdkmanager \
  --sdk_root=/opt/homebrew/share/android-commandlinetools "platforms;android-34" "build-tools;34.0.0"

browser/build.sh                 # builds dist/BeeshTV-Browser-<version>.apk
browser/build.sh 192.168.1.20    # builds and installs
```

The APK is signed with `browser/debug.keystore`, created on the first build (it isn't in the repo).

## Google Play build

Google Play doesn't allow an app to update itself, so the Play build leaves that out:

```bash
brew install bundletool
browser/build.sh --play          # builds dist/play/BeeshTV-Browser-<version>.aab
```

- `src-play/` has an `Updater` that never checks GitHub, compiled in place of the one in `src/`;
  `Updater.PLAY` hides the GitHub-only rows in Settings and the first-run setup.
- The Play manifest has no installer receiver. It keeps `REQUEST_INSTALL_PACKAGES` so downloaded
  APKs still open in the TV's installer; declare that in the Play Console as a browser's core use.
- The bundle is signed with an upload key, `browser/upload.keystore`, created on the first `--play`
  build with a password you choose (`BEESH_UPLOAD_PASS` skips the prompt). Back it up and never
  publish it. To let TVs that sideloaded the GitHub APK update from Play, give Play `debug.keystore`
  as the app signing key when you set up Play App Signing.

The Play Console also needs a privacy policy and the Data safety form (the microphone for voice
typing, the ad-block list from GitHub).

## Credits

- Page engine: the TV's Android System WebView (Chromium), with
  [AndroidX WebKit](https://developer.android.com/jetpack/androidx/releases/webkit) (Apache 2.0) in `browser/libs/`.
- Site icons on the home page: Google's favicon service.
- Ad and tracker list: [StevenBlack/hosts](https://github.com/StevenBlack/hosts) (MIT).
- Typeface: [Schibsted Grotesk](https://github.com/schibsted/schibsted-grotesk) by Schibsted (SIL Open Font License).
- Icons are in the style of Google's Material Symbols (Apache 2.0).

Licences for bundled work are in `browser/licenses/`.

## License

MIT, see [LICENSE](LICENSE). Made by [Bishwo Bhusal](https://github.com/bishwofic).
