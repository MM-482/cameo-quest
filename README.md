<p align="center">
  <img src="docs/quest/icon.png" width="128" alt="Cameo icon: a gold C with a play triangle on a dark square">
</p>

<h1 align="center">Cameo for Meta Quest 3</h1>

<p align="center">
  Movies, shows and anime in a window inspired by visionOS: glass, ornaments, a dark room and a curved cinema screen.
</p>

<p align="center">
  <a href="https://github.com/MM-482/cameo-quest/releases/latest/download/Cameo-Quest3.apk"><img src="https://img.shields.io/badge/Download-Cameo%20for%20Quest%203-1F1F22?style=for-the-badge&logo=meta&logoColor=white&labelColor=0A0A0C" height="56" alt="Download Cameo for Quest 3"></a>
</p>

<p align="center">
  <a href="#install-in-four-steps">Install</a> ·
  <a href="https://github.com/MM-482/cameo-quest/releases/latest">Release notes</a> ·
  <a href="#build-from-source">Build from source</a> ·
  <a href="docs/PRIVACY.md">Privacy</a> ·
  <a href="https://github.com/MM-482/cameo-android">Cameo for Android TV and phones</a>
</p>

<p align="center">
  <img src="docs/quest/headset-movies.jpg" width="900" alt="Cameo's Movies page in a curved glass window floating in a dark room on a Meta Quest 3, with the tab bar on its left and the space switches on its right">
</p>

Cameo is a standalone app by Mark Mateo, based on the original POV Kodi add-on ([kodifitzwell's POV project](https://github.com/kodifitzwell/repo)). This is its Meta Quest version: the same library, sources and player, set in your room as a visionOS window. Bring your own media, compatible add-ons and service accounts; Cameo supplies no media, subscriptions or account credentials.

## In the headset

| Cast and crew on a title page | A show's seasons as tabs, its episodes in a row |
| --- | --- |
| <img src="docs/quest/headset-cast.jpg" width="440" alt="A documentary's title page with round cast portraits and a row of similar titles"> | <img src="docs/quest/headset-seasons.jpg" width="440" alt="A fantasy series' page with Season 1, 2, 3 and Specials tabs over a row of episode stills"> |
| **Dark Room and Curved Screen switches** | **The tab bar, opened by pointing at it** |
| <img src="docs/quest/headset-switches.jpg" width="440" alt="The curved window with the Dark Room and Curved Screen switches open and on beside it"> | <img src="docs/quest/headset-tab-bar.jpg" width="440" alt="A series title page with the tab bar open: Home, Movies, TV Shows, Anime, Library, Search and Settings"> |

<p align="center">
  <img src="docs/quest/headset-shows.jpg" width="900" alt="The TV Shows page: a wall of series posters in the curved window">
</p>

- **A window you can place.** A rounded glass window at eye height. Hold the bar under it to move it, drag its corners to resize it, and point at the bar to see Cameo's name. The tab bar stands beside the window and opens out when you point at it.
- **Dark room from the start.** Everything around the window goes black the moment Cameo opens. The switches beside the window bring the room back or bend the screen into a **curved** cinema screen, and Cameo remembers both choices.
- **Theater.** One press grows the window into a 2.8 metre screen where it stands and keeps the room dark.
- **A visionOS-style player.** A glass video bar with 15-second skips, a scrubber, subtitles and audio. Episodes and chapters open in glass panels, the cast appears when you pause, and **Up Next** offers Play or Stop at the end of an episode. A press on the picture shows or hides the controls.
- **Smooth and sharp.** Cameo asks the Quest 3 for 120 Hz. 4K plays on the headset's own HEVC, AV1 and H.264 decoders, and Play prefers versions your connection can keep up with.
- **All of Cameo.** Movies, shows and anime (every season of a show as tabs, as on TV), search by title or person, your library and playlists, Stremio add-ons, debrid services, Plex, Jellyfin and Emby, and Trakt, MDBList and Simkl.

## Install in four steps

1. **Turn on Developer Mode.** In the Meta Horizon app on your phone: *Devices*, your headset, *Headset settings*, *Developer Mode*. Meta asks for a free developer organization the first time.
2. **Download** [`Cameo-Quest3.apk`](https://github.com/MM-482/cameo-quest/releases/latest/download/Cameo-Quest3.apk) on your computer.
3. **Install it** with [SideQuest](https://sidequestvr.com/) (drag the APK onto it) or with adb while the headset is connected:
   ```
   adb install -r Cameo-Quest3.apk
   ```
4. **Open it** in the headset: *Library*, then the *Unknown Sources* filter, then **Cameo**.

To update, install the newer APK the same way. Your sign-ins, library and settings stay.

**Needs:** Meta Quest 3 or 3S with Horizon OS v69 or later (built for Quest 2 and Pro as well, tested on Quest 3).

## Build from source

From the project folder in PowerShell on Windows:

```powershell
.\scripts\bootstrap.ps1
.\scripts\build.ps1 -Tasks assembleQuest, testQuestUnitTest
```

The Quest build type (`quest`) adds the Meta Spatial SDK and the code in `app/src/quest`. The other build types make Cameo for Android TV, phones and foldables, as in [cameo-android](https://github.com/MM-482/cameo-android). Android only updates an installed app from an APK signed with the same key.

## Credits and licenses

Cameo's source is distributed under the [GNU GPL version 3](LICENSE). Original POV assets keep their upstream credit. Cameo includes VideoLAN LibVLC, AndroidX Media3, ZXing and the Inter, Instrument Serif and Cormorant Garamond fonts ([application notices](app/src/main/assets/NOTICE.txt), [font notices](app/src/main/assets/FONT_NOTICES.md)). The Quest build uses the Meta Spatial SDK under Meta's own SDK license; Gradle downloads it, and it is not part of this repository.

The design is inspired by Apple's visionOS. Cameo is not affiliated with or endorsed by Apple or Meta. The pictures on this page were captured on a Meta Quest 3 with Dark Room and Curved Screen on; posters and photos come from the public catalogs Cameo browses.
