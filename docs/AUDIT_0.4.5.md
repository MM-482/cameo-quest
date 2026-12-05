# Cameo 0.4.5 release audit

## Candidate

Cameo 0.4.5 uses Android package `dev.pov.tv`, version code 13, compile SDK 36, minimum SDK 26 and target SDK 35. The `distribution` build packages the four Android ABIs `arm64-v8a`, `armeabi-v7a`, `x86_64` and `x86` in one APK. Cameo selects its television or touch interface on the device. The distribution is configured for the same signing key as the 0.4.0 preview.

The default third-party stream add-on URL remains editable. Discovery, local files, direct links and configured services have separate playback paths. Automatic source selection can submit a magnet to a linked TorBox account when Play is pressed. The [privacy notice](PRIVACY.md) explains network and account behavior.

## Source, assets and attribution

- The publication snapshot uses the Windows public-source allowlist, which checks resolved paths and rejects private, generated and runtime files. The source ZIP is checked against the same staged tree, and the distribution files are listed in `SHA256SUMS.txt`.
- The 16 Android TV and mobile images in the [design gallery](DESIGN_0.4.5.md) are fixture renders with sample titles and geometric artwork. Every reviewed PNG matched a fresh render from the final source byte for byte and contains only standard image chunks.
- Earlier theme concepts are generated artwork. The five old mobile theme concepts are currently retained in the assets and the mobile interface offers one dark appearance. The distributed fonts are Inter, Cormorant Garamond and Instrument Serif. Apple design resources informed layout and appearance.
- The bundled notices cover the applicable project, engine, QR library, font and demonstration-art credits. A reproducible synthesized startup cue replaces the earlier recording of unverified origin. The [LibVLC distribution notes](LIBVLC.md) identify the exact 3.7.7 source companion previously distributed with 0.4.0.
- Cinemeta billing supplies cast order, character names, directors and TMDb image links. Photo credits identify TMDb for its headshots. For eligible Wikimedia Commons portraits they show the title, creator credit, source and license and identify the thumbnail crop. A missing or unsupported attribution record leaves the initials visible. [Commons reuse guidance](https://commons.wikimedia.org/wiki/Commons:Reusing_content_outside_Wikimedia)

## Build verification

- The universal build and Android release lint checks passed. APK signature, archive integrity, 16 KB ZIP alignment, four ABIs, both launchers, and required notices passed inspection. The signing certificate matches 0.4.0, and the embedded LibVLC and LibVLCJNI files match its files across all four ABIs.
- The final source suite ran 1,039 cases across 145 classes. It passed 1,030 and skipped six. Windows loopback permissions blocked three tests covering local device sharing and the TV phone keyboard.
- The source-policy test completed 14 checks before Windows denied creation of its synthetic junction. `SHA256SUMS.txt` identifies the release archives. The private review records the exact artifact scans and hashes.

## December 5 changes

| Feature | Where it applies | Evidence to carry into release verification |
| --- | --- | --- |
| Group seasons by show | Phone and foldable Anime grid | Exercise the production metadata allowlist for batched Kitsu story links and check a multi-season show. |
| Keep recaps in Specials | Shared anime relationship logic on TV and mobile | Check that a recap between seasons stays under Specials and a story-continuing special stays in season order. |
| Switch cached Anime views | Phone and foldable | Open Series, Movies and Specials after background loading, then tap the active choice. The cached results should stay visible through the switch. |
| Present billed cast and photo credits | TV and mobile | Check casting order, character names, director and filmography matching, and both TMDb and Wikimedia credit paths. |
| Pull on a title page, remove a Continue Watching card, step back and swipe | Phone and foldable | Check artwork behind the system status bar during a pull, control taps, the last card in a shelf, Back from Settings and browsing, and poster edges during a page swipe. |

## Device coverage

Earlier development builds were exercised on one Android TV and one foldable. Fold development observations cover the tab lens, finger-following swipes, the anime season picker, the anime view selector and edge-to-edge title art. The latest phone-specific development APK was installed on the Fold. Its installation and source checks are distinct from a device pass through the December 5 changes. The older TV development APK predates those changes.

The universal distribution still needs installation and a smoke pass. The prior Windows test environment blocked Android Debug Bridge startup before either device could be enumerated.

| Area | Coverage to complete |
| --- | --- |
| Android TV | Check installation over the previous release, cold startup, focus navigation, both player engines and returning to the Android TV launcher. A development build sometimes continued to play after Home was pressed. |
| Android TV features | Exercise InSight, the credits corner, launch profile selection and Kids Home. Real-Debrid code sign-in and an end-to-end automatic play flow remain unverified with real accounts. |
| Portrait credits | Open Photo credits for both sources on TV and mobile. Verify a long Commons credit wraps, its source and license open, and the paused TV cast strip points to the exact credits in InSight. |
| Phone and foldable | Check cover and unfolded layouts and rotation on the universal build. Exercise grouped anime, cached view switching, title pull, full cast, Continue Watching removal, Back, swipe clipping and the drag-the-glass gesture on that build. |

Automated tests, archive scans and screenshots cover different portions of the release. Real-service and physical-device behavior still requires direct verification.
