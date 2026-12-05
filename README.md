# Cameo for Android

Standalone app made by Mark Mateo. Based on the original POV Kodi add-on. [kodifitzwell's POV project](https://github.com/kodifitzwell/repo)

Cameo brings POV to Android TV, phones, foldables and tablets as a standalone app. **0.4.5** (version code 13) brings a tvOS-inspired remote interface to Android TV and an iOS and iPadOS 27-inspired touch interface to phones and foldables. One APK runs on compatible Android 8.0 and later devices.

Bring your own media, compatible add-ons and optional service accounts. Cameo supplies no media, subscriptions or account credentials.

[GitHub releases](https://github.com/MM-482/cameo-android/releases) � [Install and update](docs/INSTALL_0.4.5.md) � [0.4.5 release notes](docs/RELEASE_NOTES_0.4.5.md) � [Validation](docs/AUDIT_0.4.5.md) � [Privacy](docs/PRIVACY.md)

## The 0.4.5 design

| Movies on Hisense Android TV | The Mosquito Bowl on Galaxy Z Fold |
| --- | --- |
| <a href="https://github.com/user-attachments/assets/2cade2c4-6171-45ae-881d-7680740e551a"><img src="https://github.com/user-attachments/assets/2cade2c4-6171-45ae-881d-7680740e551a" width="510" alt="Hisense Movies catalog with The Mosquito Bowl, The Odyssey and more 2026 movie posters"></a> | <a href="https://github.com/user-attachments/assets/900cd7ce-b124-49d9-bedf-9e9166b4a3ef"><img src="https://github.com/user-attachments/assets/900cd7ce-b124-49d9-bedf-9e9166b4a3ef" width="210" alt="The Mosquito Bowl film detail and glass actions on the Galaxy Z Fold cover display"></a> |

**Movies on the unfolded display**

<a href="https://github.com/user-attachments/assets/356d4428-2bd3-489c-8b1e-f7c4a0b90c2b"><img src="https://github.com/user-attachments/assets/356d4428-2bd3-489c-8b1e-f7c4a0b90c2b" width="720" alt="Unfolded Movies catalog with The Mosquito Bowl, The Odyssey and other 2026 film posters"></a>

[See all 24 images on GitHub](https://github.com/MM-482/cameo-android/releases/tag/v0.4.5#galaxy-z-fold-screenshots) · [Cast and crew](https://github.com/MM-482/cameo-android/releases/tag/v0.4.5#cast-and-crew) · [Hisense Android TV](https://github.com/MM-482/cameo-android/releases/tag/v0.4.5#hisense-android-tv-screenshots) · [Design gallery](docs/DESIGN_0.4.5.md)

## Android TV

A centered glass tab bar, artwork that follows remote focus and season tabs give browsing a tvOS feel. The player puts D-pad transport, scrub previews, track menus, scene browsing and Up Next on the timeline. Quick settings, the Library sidebar, profiles and a full-screen keyboard keep common tasks accessible from the remote. TV Search can also accept text from your phone's browser on the same local network.

TV appearances include After Hours, Print Edition, Signal, Marquee and Stillwater. Glass and Motion adds Clear, Frosted and High Contrast materials, reduced motion, navigation sounds and text controls.

## Phones and foldables

The touch interface uses one dark appearance with blue actions, an edge-to-edge featured carousel and glass tab bars. Swipe between browsing pages and each page keeps its poster rows within its own edges. The tab selection takes on a lens effect on supported Android versions. Search has a dedicated button. As the screen opens, more posters fit across the grid. In a wide, landscape window, the navigation bar moves to the side.

Pull down at the top of a title page and the artwork stretches behind the status bar, then settles back when you release. Press Back to return from Settings to where you opened it, or from a browsing destination to Home. On Home, removing a Continue Watching poster closes the gap in that row. The row and heading collapse when you remove the last poster, and your resume point stays available.

## What you can do

- Browse movies, shows and anime, search by title or person, and save titles or follow releases. On phones and foldables, the Anime grid groups seasons under one show and keeps Series, Movies and Specials ready as their posters load. Recaps appear under Specials on TV and mobile.
- Explore billed cast, character names and directors where the catalog provides them. Matched Wikidata entries open filmographies. **Photo credits** identifies headshots from TMDb and shows the creator, source and license for available Wikimedia Commons portraits.
- Add local files and folders, open a stream URL, install compatible Stremio add-ons, and connect Plex, Jellyfin, Emby or WebDAV.
- Connect TorBox, Real-Debrid, AllDebrid, Premiumize, Offcloud, Debrid-Link, put.io, Easynews or eligible Seedr plans. Switch saved playback accounts where supported.
- Pick a source and file, or let Cameo rank a ready version. Play through Media3 or embedded LibVLC with track selection, subtitles, speed, a sleep timer and resumable playback. Cast through VLC or use picture-in-picture where supported.
- Manage a watchlist, named playlists, explicit file downloads, a release calendar and personal channels. Link Trakt, MDBList or Simkl for supported list and tracking actions, and AniList, MyAnimeList or Kitsu for anime lists.
- Set up household viewing profiles and approved titles for children, pair two devices for local library sync, or sync playback timing with one guest through Watch Together.

See the [0.4.5 release notes](docs/RELEASE_NOTES_0.4.5.md) for the complete feature list and [setup](docs/INSTALL_0.4.5.md) for service and device requirements.

## Build from source

From the project directory in PowerShell on Windows, run:

```powershell
.\scripts\bootstrap.ps1
.\scripts\build.ps1
```

The default build assembles a debug APK, runs unit tests and runs Android lint. Use the `assembleDistribution` Gradle task to build the universal, non-debuggable variant. Android in-place updates require the same signing identity as the installed app. The versioned source archive accompanies the published APK, and the LibVLC companion contains the native source inputs and build instructions. [LibVLC provenance and rebuilding](docs/LIBVLC.md)

## Credits and licenses

Cameo's Android source is distributed under GNU GPL version 3. Original POV assets retain their upstream credit. Cameo includes VideoLAN LibVLC, AndroidX Media3, ZXing, and the Inter, Instrument Serif and Cormorant Garamond font families. [License](LICENSE) � [Application notices](app/src/main/assets/NOTICE.txt) � [Font notices](app/src/main/assets/FONT_NOTICES.md)

> This product uses the TMDb API but is not endorsed or certified by TMDb.

Cameo uses TMDb image links supplied by Cinemeta. [TMDb](https://www.themoviedb.org/)

Cameo is an independent project and is not affiliated with, endorsed by or sponsored by Apple Inc. Apple, Apple TV, tvOS, iOS, iPadOS and Liquid Glass are Apple trademarks.
