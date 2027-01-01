# Changelog

LiberAudīre's version is `versionName` / `versionCode` in `app/build.gradle.kts`. Each release gets a git tag `vX.Y.Z`; GitHub then builds the signed APK and attaches it to the release.

## 0.2.3 — 2027-01-01

- Android Auto opens on Continue listening again; "More by …" is now the second folder.
- Continue listening no longer shows books that were deleted from Plex or belong to a library you used before (unless they're downloaded). Their saved progress is kept.

## 0.2.2 — 2026-12-29

- **Mobile data fix:** LiberAudīre now asks plex.tv for your server's current addresses at every start, when the network comes back, and whenever no address answers. Before, it kept the addresses from sign-in, so after your home internet address changed, nothing worked away from home.
- Picks a working address faster, picks again whenever the phone switches between Wi-Fi and mobile data, and restarts playback by itself after a dropout.
- Clear messages on the phone and in the car when a book can't be started, instead of nothing happening.
- **Android Auto:** search, typed or spoken ("play … on LiberAudīre"). It falls back to books saved on the phone when the server can't be reached. Authors and their books now also work without a connection.
- **Covers** are saved on the phone, so Android Auto, the lock screen and the app show them straight away, even offline.
- **More by the same author:** the author's name on the book and player screens opens their other books, the book page has a "More by …" row, and Android Auto has a "More by …" folder at the top with their unfinished books first.

## 0.2.1 — 2026-12-17

- The mini player at the bottom no longer hides under the navigation buttons on phones using three-button navigation (or a tablet taskbar).

## 0.2.0 — 2026-12-11

- Now also built for Google Play. The Play build connects to Plex servers only over encrypted (https) addresses; the GitHub APK still allows plain http. Both are signed with the same key, so either one updates the other.
- Privacy policy added ([PRIVACY.md](PRIVACY.md)).

## 0.1.1 — 2026-11-24

- Settings → About shows the version, the GPL-3.0 licence notice and a link to the source code.
- LiberAudīre now reports its real version to Plex.

## 0.1.0 — 2026-11-23

The first version.

- **Plex:**
  - Sign-in through Plex's own page; servers you own or that are shared with you; Plex Home profiles with PINs.
  - Picks the best address automatically, switching between home Wi-Fi and mobile data even mid-book.
- **Library:** Continue listening (including from other Plex apps), Recently added, Authors, Downloaded, All books and search. Book pages with chapters and bookmarks, which can be browsed offline.
- **Player:**
  - −30 / +30 (amounts set in Settings) that cross chapter boundaries; hold for a custom skip.
  - Chapters, speed per book, bookmarks, smart rewind; lock-screen, Bluetooth and steering-wheel controls.
- **Offline listening:**
  - About 10 minutes cached ahead while streaming. The whole book downloads after 10 minutes of listening (Wi-Fi-only option), and any book can be downloaded in advance.
  - A storage limit, optional deletion of finished books, and clearing the streaming cache.
- **Progress syncs with Plex** and is queued while offline.
- **Android Auto:** browse and play, with skip buttons.
