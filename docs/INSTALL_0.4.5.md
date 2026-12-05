# Install Cameo 0.4.5 for Android

Download `Cameo-Android-0.4.5.apk` and `SHA256SUMS.txt` from the same release. Use the same universal APK on an Android TV, phone, foldable or tablet. It requires Android 8.0 or later and includes native libraries for `armeabi-v7a`, `arm64-v8a`, `x86` and `x86_64`. [GitHub releases](https://github.com/MM-482/cameo-android/releases)

Compare the APK's SHA-256 with its entry in `SHA256SUMS.txt`. In Windows PowerShell, run:

```powershell
Get-FileHash -Algorithm SHA256 -LiteralPath '.\Cameo-Android-0.4.5.apk'
```

## Install or update

1. On a phone, foldable or tablet, open the APK from a file manager. On Android TV, copy it via USB or a trusted file-transfer app and open it from a TV file manager.
2. If prompted, allow that file manager to install apps from this source, then select **Install** or **Update**. Open **Cameo** in the launcher.
3. For an in-place update, keep the existing app and its data installed. Cameo retains package ID `dev.pov.tv` and uses version code 13. Android requires a matching signing certificate and a compatible version code for updates. The non-debuggable release APK uses the existing Android debug certificate from the preview APK. Locally built APKs can use a different certificate.
4. If Android reports a signing conflict, check where the existing APK came from. Uninstalling or clearing app storage removes local viewing history, settings and account connections. Only use that path if you want a clean installation and have what you need to reconnect.

## Find your way around

- **Android TV.** Use the D-pad and OK to browse. In the player, OK on the timeline toggles play or pause, Left and Right seek, Up opens quick controls, and Down moves to player tabs. Find explicit Stop and picture-in-picture options in the player controls where supported. The TV settings include **Themes** and **Glass and motion**. **Search → Type on phone** displays a browser address and pairing code for another device on the same private network.
- **Phone, foldable or tablet.** Tap a destination or swipe across browsing pages. Back from Settings returns to the page you opened it from, and Back from another top-level browsing destination returns to Home. Tap the separate Search button to find titles or people. On a title page, pull down from the top to stretch the artwork behind the status bar. A wider window adds poster columns and a landscape window can move navigation to a side rail. The glass lens uses Android 13 or later.
- **Anime and cast.** On a phone or foldable, open **Anime** to browse show groups or use **Series**, **Movies** and **Specials**. Pick a show, then open its season list. On any device, open **Photo credits** in Cast & Crew when portraits are available for TMDb image attribution or file-specific Wikimedia Commons credit and license details.
- **Continue Watching.** On a phone, hold a poster and choose **Remove from Continue Watching** to clear it from the shelf. Your resume point and pending Trakt history stay available.
- **Library.** Add videos or folders through Android's picker, import a video shared from another app, or open a stream link. If a document provider offers temporary access, select the file again when Android asks.

## Connect your media and services

Open **Settings** and choose the relevant account or service. Cameo supplies no account keys, subscriptions or media.

- TorBox, Real-Debrid, Trakt and Simkl support device-code setup. Use the displayed link or scan the QR code. Trakt and Simkl require your own registered app Client ID. MDBList uses your own key. MDBList and Simkl automatic reporting start Off and can be enabled separately.
- Configure your own TorBox, Real-Debrid, AllDebrid, Premiumize, Offcloud, Debrid-Link, put.io or Easynews account if you use a playback service. Seedr access requires an eligible WebDAV plan. Named supported accounts can be switched in Cameo.
- Connect a reachable Plex, Jellyfin, Emby or WebDAV server using the credentials requested by its form. Remote servers and add-ons use HTTPS. HTTP is available for supported local-network connections. Server playback depends on the file and device decoder.
- Install a compatible Stremio add-on using its manifest address if you want its catalog, metadata, streams or subtitles. OpenSubtitles, SubDL and SubSource each have their own account or key settings. Quotas and languages depend on the service.
- Link AniList, MyAnimeList or Kitsu for anime list actions. Cameo can edit progress, status and scores where the linked service and media identity support them.

**Settings → App connections → Source provider address** starts with the editable Torrentio address (`torrentio.strem.fun`). Cameo uses this address when it looks up source choices through the built-in resolver. To change it, enter a compatible HTTPS base or manifest address without a query or fragment. This setting is separate from the list of installed add-ons.

## Playback and downloads

Under **Settings → Playback**, choose Media3 or VLC for the next video and set **When you press Play** to **Start the best version automatically** or **Show the source list**. Automatic start is the default. It ranks eligible ready versions using the quality limit, device support and available delivery information. Pressing Play in this mode can add a cached TorBox source to your cloud library. Transfers already submitted to TorBox remain there after you cancel in Cameo. Choose **Show the source list** for manual selection. Preferred audio and subtitle languages are configurable.

Use the player's menus for audio, subtitles, subtitle timing and appearance, speed, sleep, chapters and playback information. TV frame-rate matching, picture-in-picture and some formats depend on the device. VLC Cast discovery is user-initiated and requires a compatible receiver and stream.

Downloads ask you to pick an exact file and destination. Choose a new or empty document and keep Cameo open during the transfer. If a job is cancelled or interrupted, a partial file can remain at the destination. Start the job again to make a fresh request. Adaptive streaming manifests require a stream and cannot be saved as complete video files through this feature. Easynews NZB downloads save the selected assembled file. RAR extraction and PAR2 repair are unavailable.

## Troubleshooting

Check the connection, source and device format support if a stream fails. The player can offer another engine where available. **Settings → Troubleshooting report** saves a sanitized report for you to review. [Privacy](PRIVACY.md) · [Validation and known limits](AUDIT_0.4.5.md)
