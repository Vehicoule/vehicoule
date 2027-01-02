# Vehicoule: scope

A local-first library for music, video and books. No account, no server of ours. Online content comes only from plugins.

This page says what the app does and what it does not do. Anything missing here is not built until this list is finished.

## Targets

1. Android and macOS.
2. Windows and Linux, once those two are done.
3. iPhone, maybe later, as a native app installed through AltStore. Not the App Store. Nothing is built for it now.

## Everywhere

- **Universes:** music, video, books. Each has Home, Explore and Library. Switching keeps the tab and the scroll position.
  Anime is a section of video; manga and comics are sections of books.
- **Home:** resume, recent, suggestions built from simple rules on what the user has, and rows from the plugins.
  A song keeps no position, so on the music home the resume row is the last songs played, each once, and there is no other recent row.
- **Explore:** categories and charts from the plugins.
- **Library:** likes, lists, downloads, history, most played, every artist and author of the user's files, and those followed.
- **Search:** one box, no source picker. Local results as you type, online on submit. Two results become one only when they are
  surely the same.
- **Files:** pick folders, scan, read tags and covers, notice moved and deleted files.
- **First launch:** recommended plugins, ready to install in one tap, or skipped. Folders to scan.
- **Plugins:** add other catalogues, install, update, remove, see the hosts each may contact, return to the previous version if an update fails, or when the user asks.
- **Downloads:** anything a plugin can play or open, kept in the app's own folder. A song comes with its cover and its lyrics.
  - Resume after a cut. On Wi-Fi only, unless a setting allows mobile data.
  - At the storage limit they stop and say so. Nothing is ever erased to make room.
  - A downloaded list stays complete: what is added to it is downloaded, what leaves it loses its file unless something else
    keeps it. Songs already in a folder of the user are not downloaded again.
- **Settings, licences.**
- **Backup and restore:** the library, with the plugin and the ID of each item there, the list of plugins and the addresses of
  the catalogues. Not the settings, nor any file.
  - Restoring adds, never erases, and installs nothing. Twice adds nothing more.
  - After it, a local file that is surely the same song takes back its likes and its history.
    An album of local files takes back its like when its title and its artist are the same, an artist when the name is the same.
    If several could be the one, none is chosen.
- French and English, light and dark, screen readers, large text, keyboard on desktop.

## Any provider

- The app never names a provider or relies on how one works. It only knows what a plugin says it can do.
- What a plugin cannot do is hidden or explained, never broken. Categories and rows are shown as the plugin gives them.
- Likes, lists, history and progress belong to the app, not to the plugin. Each saved item keeps what identifies it
  anywhere: title, authors, duration, and public codes such as ISRC or ISBN when known.
- After a change of provider, saved items are found again in the new one. A sure match is automatic, a doubtful one asks
  the user, a missing one stays in the library as unavailable.
- A doubtful match is never played: the next item plays and the question waits. A missing one is looked for again after 30 days, or
  when a plugin is added or updated.
- Several plugins can work side by side, in an order the user chooses.

## Sharing

- Anything can be shared as a link: track, album, artist, playlist, film, series, episode, book, comic.
- Always a Vehicoule link, never a provider's. It describes the item itself and names no provider or plugin.
  The receiver opens it with their own plugins.
- The content is inside the link, in the part browsers do not send to the site. No server of ours stores it.
- A small static page on free hosting (`vehicoule.github.io`) opens the app, or shows what was shared when the app is
  missing. If a domain is bought later, old links keep working.
- A shared playlist is a copy, an online one too: its titles are sent. Above about 2,000 characters it is shared as a
  `.vehicoule` file.
- Local files are never sent and their paths never appear: only the description is shared.

## Music

- Local files and streams, in the background, with lock screen, headset and media keys.
- Queue: reorder, remove, play next, shuffle, repeat. Resumes at the same second after the app is killed.
  Shuffling a list without choosing a song starts anywhere in it. The network back within 10 minutes, the music goes on by itself.
- Talk or noise around a song is skipped by itself when its plugin says where it is, in a downloaded song too. No setting, no
  button: seeking into it by hand plays it.
- Next track prepared in advance. Radio from the plugin. Sleep timer.
- Albums, artists, playlists, personal top. Synced and plain lyrics.

## Video

- Films, series with seasons and episodes, anime. Local files and streams, including HLS and DASH.
- Audio track, subtitle and quality choice. Styled subtitles (ASS). Resume, next episode, skip intro when known.
- Full screen, picture in picture on Android.

## Books

- EPUB: font, size, margins, theme, contents, search in the book.
- PDF.
- Comics and manga (CBZ): both reading directions, vertical strip, double page.
- Bookmarks, and resume at the same place even after changing the font size.

## Rules

1. Music keeps playing while reading or browsing. Starting a video pauses it and keeps its queue. The end of a video never restarts it.
2. Losing a file or a plugin changes availability only. Likes, lists and progress stay.
3. Removing something from the library keeps its likes, lists, progress and downloads.
4. Downloaded files stay when their plugin is removed, and are always preferred to the network.
5. No network at all until the user accepts plugins, at first launch or later.
6. A failing source says so without hiding the others. "Offline" is shown only when the device is offline.

## After everything else

Sync between devices. It never delays or shapes the rest. The only thing done for it now is free: every item and list
entry has a globally unique ID.

## Maybe later

A web version. Nothing is built for it now, but the engine is common Kotlin code and plugins are already TypeScript. Known
obstacle: browsers block direct requests to some sources, and no language changes that.

## Out

Accounts, a server, the App Store, social features, a recommendation engine, crossfade, equaliser, casting, CBR, CB7, MOBI.

## To prove early

- Video inside the Mac window.
- EPUB on the Mac.
- Changing provider: a real library found again in a second music source, with the match rate measured.
