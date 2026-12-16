# LiberAudīre privacy policy

Effective 11 December 2026. Applies to the LiberAudīre Android app (package
`ca.liberaudire`), from Google Play or from GitHub, published by cd084.

## The short version

- LiberAudīre plays audiobooks from **a Plex Media Server that you, or a friend
  who shared it with you, runs**. It talks only to Plex (plex.tv) and to that
  server. The developer never receives anything from the app.
- No ads, no analytics, no crash reporting, no tracking, and nothing is sold or
  shared.
- LiberAudīre is not made by or affiliated with Plex, Inc.

## What the app uses, and why

**Plex sign-in.** You sign in on Plex's own web page; LiberAudīre never sees
your Plex password. Plex gives the app an access token, which is kept on your
phone so you stay signed in. If you pick a Plex Home profile, its PIN goes to
plex.tv to switch to that profile and isn't stored.

**Your servers and books.** Using the token, the app asks plex.tv which servers
you can use, then asks your chosen server for its audiobook libraries, book
details, cover images and the audio itself.

**Listening progress.** While you listen, the app tells your Plex server where
you are in each book (as every Plex app does), so you can carry on in another
Plex app or on another device. If you're offline, these updates wait on the
phone and are sent when you're back online.

**Device information.** With each request to plex.tv and your server, the app
sends what all Plex apps send: the app's name and version, "Android", your
phone's model name (for example "LiberAudire (Pixel 9)") and a random
identifier made when the app is installed. Plex uses these to list your devices
under Authorized Devices and to show what's playing on the server's dashboard.

**Kept on your phone only.** Settings, bookmarks, playback speed per book,
downloaded books and the streaming cache are stored on your phone and are never
sent anywhere. They aren't included in Android backups.

**Notifications.** Used only to show playback controls and download progress.

## Where your data goes

Only to Plex, Inc. (plex.tv, for sign-in and finding your servers) and to the
Plex Media Server you choose, which is run by you or the friend who shared it.
What happens there is covered by
[Plex's privacy policy](https://www.plex.tv/about/privacy-legal/) and by
whoever runs the server. In the Google Play build, every connection is
encrypted (HTTPS).

## Deleting your data

- **Sign out** in Settings deletes the token, bookmarks and queued progress
  from your phone. Downloaded books can be deleted in Settings. **Uninstalling**
  the app deletes everything it stored.
- To remove the app's access to your Plex account, remove "LiberAudire" under
  Authorized Devices in your Plex account settings
  (<https://app.plex.tv/desktop/#!/settings/devices/all>).
- Listening progress stored by Plex is part of your Plex account and can be
  changed or removed there (for example "Mark as unplayed").
- LiberAudīre has no accounts of its own: you sign in with your Plex account.
  To delete that account and the data Plex holds, use your Plex account
  settings (<https://app.plex.tv/desktop/#!/settings/account>) or the steps in
  [Plex's privacy policy](https://www.plex.tv/about/privacy-legal/).

## Children

LiberAudīre isn't aimed at children.

## Changes and contact

Changes to this policy will be posted here, with a new date. Questions: open an
issue at <https://github.com/Cd084/LiberAudire/issues>.
