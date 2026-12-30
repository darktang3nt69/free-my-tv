# Free My TV: watched-history edition

A personal fork of [Free My TV](https://github.com/simbasjungles/free-my-tv), a home screen for Google TV and Android TV that replaces the stock one, with no ads. This fork turns it into a wall of what you have watched: the pictures behind the home screen and on the screensaver come from your [Trakt](https://trakt.tv) history, in a neon look.

It is built and tested on one TV, a Xiaomi Mi TV with Android 11 and 2 GB of memory.

## What is different from Free My TV

- **Your history as the background.** A new title every 5 minutes (or 1, 10, 15 or 30), shuffled, one per franchise, with its name and the date you watched it in the top corner. *New background* on the top bar skips to the next.
- **The same on the screensaver**, newest first, when *Screensaver: watched* is on.
- **On this day.** On the full-screen background: if you watched something on today's date in an earlier year, it shows for 10 minutes, once a day.
- **Your numbers.** Once a day the background makes way for the movies, shows and episodes you have watched.
- **Cards.** With *Top of the screen* set to *Picks*, your latest watched titles sit on the home screen, and OK opens one in the app that streams it.
- **Neon look.** Smaller shelf, glow on the focused app, scanlines, a vignette, weather effects, a slow zoom on the picture and the Orbitron font. Most effects can be turned off.
- **Gentle on the network.** Trakt is read once a day. TMDB is asked about a title the first time it comes up. Both are kept on the TV, so a restart asks for neither.
- **Removed:** the trending, Plex and Jellyfin picks of the Android app.

## What you need

- A Google TV or Android TV with Android 8 or newer, and a computer on the same Wi-Fi.
- A free [TMDB](https://www.themoviedb.org/settings/api) API key, for the pictures and details.
- A free [Trakt](https://trakt.tv/oauth/applications) API app, for your history. Create it with the redirect URI `urn:ietf:wg:oauth:2.0:oob`; only its Client ID is needed, so no secret goes into the app.
- A JDK 17 or newer, the Android SDK command-line tools (build-tools 34, platform android-34) and adb.

There is no ready APK for this fork: you build your own.

## Install

1. **On the TV**, turn on developer mode (Settings → System → About → press *Android TV OS build* 7 times), then turn on **USB debugging** in Developer options. Note the TV's IP address.
2. **Build.** The first run creates `config.properties`; put your city, `tmdb_key` and `trakt_client_id` in it, then run it again. It finds the Android SDK through `ANDROID_HOME`. On Windows, run `tools\build.ps1` from PowerShell instead: it finds the SDK, Java and Git Bash itself.
   ```bash
   ./build.sh
   ```
3. **Install**, accepting *Allow USB debugging?* on the TV. If you had the original Free My TV installed, switch it to *Original* and uninstall it first: it is signed with another key.
   ```bash
   adb connect <TV IP>:5555
   adb install -r FreeMyTV.apk
   ```
4. **On the TV**, open *Free My TV* → *Home Screen* → *Free My TV*, and allow debugging once more.
5. **Sign in to Trakt:** *Home Settings* → *Picks* → *Trakt*, then type the code at trakt.tv/activate on your phone. Turn on *Screensaver: watched* on the same screen.
6. **For the full-screen background,** set *Home Settings* → *Top of the screen* to *Clock*. With *Picks* (the default) you get the cards instead.

Keep `freemytv.keystore`: updates must be signed with the same key. Some brands need one more step (TCL blocks background work, Chromecast closes port 5555); [CLAUDE.md](CLAUDE.md) has the notes per TV.

## Settings

On the TV, under *Home Settings* → *Picks*: background timing, zoom, vignette, glow, weather effects, how many cards, and which streaming services a title may open in.

In `config.properties` (never committed), the main lines are below; [config.example.properties](config.example.properties) explains all of them.

| Key | What it does |
|---|---|
| `tmdb_key`, `tmdb_region` | Your TMDB key, and your country (which app has which title) |
| `trakt_client_id` | Your Trakt app's Client ID |
| `latitude`, `longitude`, `city` | Weather and sunset |
| `watchmode_key` | Optional: a card opens the title's own page in its app |
| `show_crypto`, `currency`, `temperature`, `theme` | The drawer and the look |
| `home_assistant_url`, `home_assistant_entities` | Optional: [Home Assistant buttons](#home-assistant-buttons-optional) |
| `immich_server` | Optional: [your own photos](#your-own-photos-optional) from your Immich server |

### Home Assistant buttons (optional)

On Google TV and Android TV, the bottom drawer can hold buttons for your own [Home Assistant](https://www.home-assistant.io/): a light, a scene for movie night, a fan. In `config.properties`:

```properties
home_assistant_url=http://homeassistant.local:8123
home_assistant_entities=light.living_room, scene.movie_night, switch.fan
```

Build and install again: *Home Settings* gets a *Home Assistant* row (only builds with an address have it). Then send the token from the computer, a long-lived access token (in Home Assistant: your profile → Security → Long-lived access tokens):

```bash
python3 tools/send_key.py 192.168.1.50 home_assistant_token
```

It asks for the token without showing it, checks it with your server, lists what each entity becomes, sends it over adb into the app's private files, and asks the TV whether it arrived (Android 9 and newer). It never goes into the APK or `config.properties`, since any app on the TV can read an installed APK, and a Home Assistant token reaches every service, locks included. A Home Assistant user of its own that isn't an administrator is still safest. `--remove` takes it off the TV again.

Then turn on *Home Settings* → *Home Assistant* on the TV: it starts off. A group of buttons joins Inputs and Shortcuts, one per entity (up to 8, in your order), with its name from Home Assistant; every tile in the drawer shares one width, so more buttons make them all narrower. OK toggles a light, switch, fan or cover, turns on a scene or script, runs an automation or presses a button; one that is off shows dimmed. Locks and alarms are never offered, since anyone in the room can press a TV remote, and covers only when they shade a window (awning, blind, curtain, shade or shutter): not garage doors, gates or doors, nor a cover without a class, as many garage doors are. A script, scene, automation or button runs whatever it's set to do, so don't list one that unlocks a door, opens the garage or turns off an alarm: the same promise as no locks. The address can be `http://` only on your own network (a private address like `192.168.1.20`, or a `.local`, `.lan` or `.home.arpa` name); anything else needs `https://`, and redirects aren't followed.

### Your own photos (optional)

On Google TV and Android TV, with the TV connected over adb (see *Install*), send photos or whole folders from your computer:

```bash
python3 tools/photos.py <TV IP> beach.jpg hills.jpg Holidays/
```

They land in the app's own folder on the TV (no permission needed); on Android 11, which keeps adb out of other apps' folders, they go through Free My TV itself. The next time the home screen, the screensaver or Free My TV's settings open, the app imports each one: turned upright, kept whole (never cropped) at the TV's size and saved without its GPS and other tags; what was sent is then deleted. The screensaver shows them in the order you sent them, instead of the picks' photos: most fill the screen with a slow zoom, as the picks' do (a 3:2 or 4:3 photo loses a little of its height), and those that would lose more than about 30% of their height or width, like portraits and panoramas, show whole and still, on black; without a TMDB key, one of them is the home screen's background, a new one every hour. *Home Settings* → *My Photos*: the arrows turn them on or off, OK removes them. Up to 100; JPEG, PNG and WebP, and HEIC on Android 9 and newer.

#### From an Immich server

With an [Immich](https://immich.app) server, the TV can fetch them by itself. In `config.properties`, set `immich_server` to its address (`http://192.168.1.20:2283` on your network, or its `https://` address), then build and install again. Then make a key in Immich → *Account Settings* → *API Keys* (`asset.read`, `asset.view`, `asset.download` and `album.read` are enough) and send it to each TV that should show your photos (Android 9 and newer):

```bash
python3 tools/send_key.py <TV IP> immich_api_key
```

It asks for the key without showing it, checks it with your server (a search, a preview and an original, as the TV does), puts it in the app's private storage on the TV over adb, and asks the TV whether it arrived. It never goes into the APK, which any app on the TV can read, nor into `config.properties`; `--remove` takes it off the TV. A TV without the key keeps *My Photos* as above.

Every 6 hours, when the home screen opens, a new random choice of up to 40 photos comes in (at least 1080 pixels on their short side), one at a time, through the same import. Nothing goes before something new has come: at 100 the oldest of Immich's make room, and the photos you sent with `tools/photos.py` always stay. *Home Settings* → *My Photos* then chooses where they come from: *Default* (none of yours: the picks' photos), *Immich: all photos* or one of its albums; after a change, the previous ones go as the new ones arrive. TVs with little memory or a 720p screen take Immich's preview of each photo instead of the original.

A server given as `http://` must be on your own network (a private address like `192.168.1.20`, or a `.local`, `.lan` or `.home.arpa` name; the build stops otherwise), and only its address may be reached without HTTPS; anything else needs `https://` (over Tailscale, the server's `https://<machine>.<tailnet>.ts.net` address, which Tailscale can serve with a certificate). The app never follows a redirect from it, so the key only goes to that address.

## Going back

On the TV: *Free My TV* → *Home Screen* → *Original*. The factory home screen, screensaver and every app come back exactly as they were. If the new home screen ever crashes three times in five minutes, it switches back by itself.

To remove it for good, switch to *Original* first, then uninstall *Free My TV* (Settings → Apps). Uninstalled it while it was on? Install it again and pick *Original*: the list of what it turned off is kept in the TV's settings, so everything comes back.

## What it changes

- It becomes the home screen and, unless `screensaver=false`, the screensaver.
- Picking Continue Watching in Home Settings grants `READ_TV_LISTINGS` with `pm grant` through the TV's own ADB; *Original* takes it back with `pm revoke`. Pictures come from the TV (`content://`, `android.resource://`) and from the picture addresses the apps themselves left there (Netflix, for one): `https` only, never an address on your home network, pictures only, with a size and a time limit.
- It turns off, without uninstalling:
  - the stock home screen and screensaver (the screensaver stays with `screensaver=false`);
  - Google TV's recovery home, Play Games and YouTube Music;
  - on TCL TVs, messages, store demo, hotel menu, manuals, mirroring and logging apps;
  - on Philco TVs, AI PONT (promo channels and app downloads) and the manual;
  - on Multilaser TVs, Anoki's screen-content recognition (ACR), the store demo and the manual;
  - on KTC-made TVs (NextStar), Anoki's screen-content recognition (ACR), the store demo and the manual;
  - Google Assistant, only with `disable_assistant=true`.
- On Google TV, the Assistant's results for films and shows come from Google TV's home app, which is off in Free My TV mode: asking it to play a show can end in "Sorry, I don't understand", and a search can show only YouTube videos. Opening apps, questions and apps' own voice search (YouTube's, for one) still work; *Original* brings it all back.
- On TCL TVs, the remote's Netflix, YouTube and Prime buttons keep working through a small accessibility service that only reads those buttons. Pick what each one opens in *Free My TV* → *Remote Buttons*; *Original* turns the service off. The Settings button opens TV Settings; in *Remote Buttons* it can open *Quick Settings* instead, a panel over what's playing (Inputs, Display, Sound, Network, Bluetooth, Accessibility and all settings) in place of Google TV's, which is part of its home screen. On TCL TVs with Android 11 the service stays off, since with it the TV moved the volume two steps per press: there the buttons work on Free My TV's home screen. On Vestel-made TVs (F&U and other store brands) and Xiaomi (Formovie) projectors the same goes for the Netflix button, and on KTC-made TVs (NextStar) for the Tabii button. On Sony TVs, the BRAVIA CORE, Netflix, Disney+, Prime Video, YouTube and Crunchyroll buttons (and Google Play or SonyLIV, on remotes that have them) can each open the app you pick, or keep Sony's default. On Sony's Google TV models, where those buttons went through Google TV's home screen, they open their own apps unless you pick otherwise. There the gear (Settings) button, which opened Google TV's panel, opens TV Settings. On Xiaomi TVs whose remote has a Mi button instead of Home, that button opens Free My TV instead of PatchWall (or, if you pick it, PatchWall as before, or another app). On Xiaomi TVs, the YouTube button opens YouTube again (Google TV's home screen answered it), and the PatchWall button can open the app you pick. On Xiaomi's MiTV-AFKR0, the buttons marked Mi TV+, Netflix, Prime Video and YouTube can each open the app you pick (Mi TV+ keeps PatchWall until you do). On Xiaomi TVs sold in Russia, the same goes for the Okko, VK, Rutube, KION, Wink and IVI buttons, which keep Xiaomi's default until you pick another app. On Hisense TVs, the Prime Video, YouTube, Disney+, All Apps, Settings and profile buttons, which Google TV's home screen answered, open what you pick (All Apps opens Free My TV's own; Netflix stays with the TV). The Input button, which only Google TV's home screen answered there, opens Free My TV's inputs. On Chromecast with Google TV, the YouTube button opens YouTube again (Google TV's home screen answered it), or the app you pick; Netflix stays with Google. On the Google TV Streamer, the YouTube, Netflix and ★ buttons can each open the app you pick or Free My TV's All Apps: YouTube opens YouTube (Google TV's home screen answered it, and ★ too), and Netflix and ★ keep Google's default until you pick something, so ★ does nothing in Free My TV mode until then. On onn streamers, the YouTube, Netflix, Disney+, Paramount+ and Free TV buttons can each open the app you pick, Free My TV or its All Apps: YouTube opens YouTube (Google TV's home screen answered it, and Free TV too), and the others keep onn's default until you pick something, so Free TV does nothing in Free My TV mode until then. On the JVC G24 (Skyworth), whose Inputs and Settings buttons need Google TV's home screen, Inputs opens the TV's list of inputs and Settings a small Quick Settings panel (Picture, Sound, Inputs, Wi-Fi, Bluetooth and TV Settings). On Philips' Google TV models, the Settings and apps buttons, which Google TV's home screen answered, open TV Settings (or *Quick Settings*) and Free My TV's All Apps, and the Netflix, YouTube, Prime Video and TV Guide buttons keep Philips' default until you pick an app. On any of these TVs, setting every button to *Nothing* (or the brand's default) turns the service off (on Hisense it stays on for the Input button).
- With *Home Settings* → *Now Playing widget* on (it starts off), what an app is playing shows in place of the prices while it plays, on the home screen and the screensaver. Android hands that only to a notification listener, so turning the widget on allows ours through the TV's ADB; turning it off, *Original* and the switch back after crashes take it away. Where the TV refuses it, the row says so.
- On HY300 projectors, whose stock home screen was the only way to them, the bottom drawer gets *Keystone* (keystone, zoom and projection mode) and *Screen Mirroring* (the projector's Miracast receiver), and HDMI opens through the projector's own player.
- Where *TV Settings* opens the TV maker's own menu instead of Android's (older Philips TVs, whose menu has no Apps), the bottom drawer gets *App Settings*: Android's list of apps, to force-stop one, clear its data or uninstall it.
- *Home Settings* → *Recent Apps* (off by default, Google TV and Android TV) puts *Recent Apps* in the bottom drawer, and on the remote's app-switch key where it has one; *Drawer and Home twice* also opens it with two quick presses of Home (not on Xiaomi TVs, whose remote sends one press as several), and *Top Buttons* can add it as a round button. It shows the open apps over the blurred home screen: OK opens one, ▲ closes it. Closing stops the app (`am force-stop`), so it starts from scratch next time; the TV's own pieces, what its inputs and remote need, apps whose accessibility service is on, and the keyboard can't be closed. It reads the list only while it's open, with `dumpsys activity recents` and `ps -A` through the TV's ADB.
- On Google TV, Android TV and Fire TV, hold OK on a top button or shelf app to move it directly on Home: ◀ ▶ changes its position, OK saves, and Back cancels. Leaving Home also cancels an unfinished move. A short press still opens the item; the Shelf and Top Buttons editors in Settings remain available.
- *Free My TV* → *Top Buttons* → *App Store* (Google TV, Android TV and Fire TV) adds a shopping-bag shortcut to the top of the home screen. It opens Google Play or, on Fire TV, Amazon Appstore. OK adds or removes it; ◀ ▶ moves it next to Live TV or wherever you prefer. It starts off, and is unavailable when neither supported store can be opened.
- *Home Settings* → *At power-on* (Google TV and Android TV, where the TV has live TV) decides what shows after the TV starts from off; waking from standby is left alone. Some TVs (TCL's Google TVs among them) start in standby after a power cut: there it acts when the screen first comes on. *TV's choice* (the default) changes nothing. *Home screen* gives the screen back to Free My TV when the TV's live TV app puts itself on top during the start, as some MediaTek TVs do, but only if no key has been pressed since the home screen came up. *Live TV* opens live TV about 10 seconds after the home screen comes up, unless a key was pressed first (on Sony, Sony's TV app, which remembers the last input and channel).
- *Free My TV* → *Sleep Timer* turns the TV off after 5 minutes to 4 hours, with the minutes left over any app (top center, or the corner you pick). It presses the remote's Sleep key through the TV's own ADB, so it works in Free My TV mode; *Original* stops it.
- Picture, sound, inputs, remote pairing, Google services and the Play Store are on a protected list, checked before every change, and so are Android's own pieces and factory menus. Before anything goes off, the TV is asked whether its inputs or its remote's Input key depend on it; those stay on.
- On Google TV, the setup app goes off before the stock home screen and comes back after it, so its recovery screen never takes over the Home button in between.
- Apps that saved a Wi-Fi network are never turned off, since Android would erase the network. If the TV's first setup (or its own home screen) saved yours, the switch asks you to forget the network and connect again in Settings first (saved networks out of range don't show there; Claude Code can remove them).

## LG and Samsung

The web app in [`web/`](web) is as it came from Free My TV: it shows trending picks, not your history, and none of the changes above were made or tested there. Build notes are in [CLAUDE.md](CLAUDE.md). The website in `docs/` is the original project's too.

## Privacy

No accounts of its own, no analytics, no tracking. The app talks to TMDB, Trakt (once you sign in), Open-Meteo (weather for the coordinates you set), Binance only with `show_crypto=true`, GitHub only to check for the original project's releases, and, only if you set them up, Watchmode, your Immich server and your Home Assistant. Your watched list is stored on the TV and deleted when you sign out.

## Credits

- [Free My TV](https://github.com/simbasjungles/free-my-tv) by its contributors: the home screen this is built on.
- The LG version builds on what [@danielthejoker18](https://github.com/danielthejoker18) found in [FreeMyTvWebOS](https://github.com/danielthejoker18/FreeMyTvWebOS) (MIT): installing through Developer Mode and opening apps through the TV's service bus.
- Watched history from [Trakt](https://trakt.tv). Display font: [Orbitron](app/assets/fonts/Orbitron-OFL.txt) (SIL OFL 1.1).
- This product uses the TMDB API but is not endorsed or certified by [TMDB](https://www.themoviedb.org/).
- Links to the titles in the streaming apps by [Watchmode](https://api.watchmode.com/).
- Weather data by [Open-Meteo.com](https://open-meteo.com/) (CC BY 4.0). Prices from the [Binance](https://www.binance.com/) public API.
- Icons: [Material Symbols](https://fonts.google.com/icons) (Apache 2.0). Font: [Inter](https://rsms.me/inter/) (SIL OFL 1.1). Coin logos: [cryptocurrency-icons](https://github.com/spothq/cryptocurrency-icons) (CC0). Samsung app logos: [Simple Icons](https://simpleicons.org) (CC0).
- The QR code encoder follows Project Nayuki's [QR Code generator](https://www.nayuki.io/page/qr-code-generator-library) (MIT).
- Not affiliated with Google, TCL, LG, Samsung or any streaming service. App names and logos belong to their owners.

## License

[MIT](LICENSE), as the original.
