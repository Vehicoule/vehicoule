# Vehicoule: UI

The HTML boards say what each screen shows and the spirit of it. Official Material 3 Expressive says how it is made.
When a board and this page disagree, this page wins. The boards also say what each page is for: start there.

## Method

1. Official components first, with our tokens, and always in their expressive version: the one that takes `shapes`,
   `FilledIconToggleButton` for play, `DropdownMenuPopup` with its groups, the search bars "with gap" and "contained". A custom part
   needs the owner's agreement and a reason, and is listed below.
2. Before a component is used, its page on `m3.material.io/components` is read, guidelines included: the code does not say how it is
   meant to be used. Before a screen is coded, its components are named. After, the owner tries it on the Xiaomi 17. Not before that is it done.
3. One block at a time. Phone first, then the same block on the Mac.
4. Screens are built on the real engine with made-up plugins and folders, then tried on a real library.
5. Each block is measured against the budgets of `ARCHITECTURE.md` before the next one starts.

## Tokens

- **Colour:** pure black and white, swapped by the theme, through the official colour scheme. Colour comes from images only.
  The contrast pairs of the boards are kept as a test. What is chosen or playing is ink, everywhere: the official "secondary
  container" is ink. So a quiet button takes our quiet colours, and a progress track always gets its own colour. An error is said
  with words and an icon, never with a colour.
- **Type:** Google Sans Flex, and Bricolage Grotesque for titles from 22 sp up. Official sizes; the spacing is ours, because the
  official one was made for another font. A name, of a track or of a button, has the weight of the boards, 570: the official 500 is too
  close to the text around it.
- **Shape:** the official sizes with continuous (G2) corners, on everything from 12 dp up. They are given to the theme, so the official
  components take them by themselves. Everything that is tapped has one same shape, `Controls` in `design`: buttons, icon buttons,
  chips, search, text fields, sidebar lines, ends of joined buttons. Its corners are 38 % of the height, a little squarer than a
  pill, as on the boards. Only play is round, at rest. The switch and the marks of the navigation bars stay round: Material 3 does
  not let them change.
- **Shapes one inside the other**, 8 dp apart or less, have parallel edges: the inner corner is the outer one less that space,
  except the white pages of a window. A menu is 4 dp away from what opens it, over or under it (`menuPlace`), where there is room.
- **Motion:** the official expressive scheme, unchanged. No hand-written duration or curve. Only a page closed by the finger goes at the
  speed of the finger.
- **Icons:** Material Symbols Rounded, one official drawing per icon, filled when it is on. An icon stands alone only if everyone knows it, otherwise a word.

## Components

| Need | Official component |
| --- | --- |
| Tabs on the phone / on the Mac | `ShortNavigationBar` / `WideNavigationRail` |
| Rows of tracks, episodes, chapters | `SegmentedListItem` |
| Rows of covers | lazy row, or the official carousel for featured items |
| Page title and actions | flexible top app bar |
| Universe and fixed filters / filters that scroll | joined `ToggleButton` / `FilterChip` |
| A universe with sections: video, books | `SplitButtonLayout`: the name, and an arrow that opens the sections |
| Play / previous and next | filled icon button / joined icon buttons |
| Actions of an album or a playlist | `ButtonGroup` |
| Seek bar | `Slider`, with `LinearWavyProgressIndicator` in its track slot: 5 dp played, 3 dp left, flat when paused |
| Menus and choices | `ModalBottomSheet` on the phone, `DropdownMenuPopup` on the Mac |
| Search | `SearchBar` |
| Swipe a row | `SwipeToDismissBox` |
| Loading | `LoadingIndicator` |
| Add, sort, settings | official buttons, switches, text fields |

**From the guidelines,** what is easy to forget:

- An icon alone says its name under the pointer.
- What is chosen is filled, its icon too. A page has one filled button at most.
- No name of a button is cut. No bar at the bottom of a computer.
- The arrow of a split button turns, and its menu is on the edge of the arrow.
- A loading of 0.2 to 5 s is a `LoadingIndicator`; longer, or known, it is a progress. One for a group, never one per row.
- What a swipe does is also in the menu of the row. Only a finger swipes: a wide page has the menu alone. A carousel leads to a page that shows all of it.
- A sheet opens at half the height. A dialog only for what cannot be undone, with the verb on its button.

**Player buttons:** play is the official button at the size of the boards, 72 dp, on every page: the official large one, 96 dp, was heavier
than all that is around it. Previous and next are joined, 48 dp high, 12 dp under the cover. Play goes from round to soft square with the
official shape change. Its icon is half the button, as on the boards: the official one looks lost in it.

## Custom parts

Only these, in `design`:

1. **Player sheet.** No official one grows from a mini player. One movement led by the finger: cover, title and button fly from
   small to full. Same feel as Blood (stiffness 360, damping 37).
2. **Cover cut around the play button** on full-width images. The button itself is official.
3. **Progress around the play button.** It follows the button's shape, round then soft square, which the official ring cannot do.
   It takes the thickness, round ends and gap of the official indicator, 2 dp for what is left, but no wave: the owner does not want one there. It is around
   the small button of the mini player; the full player has the seek bar instead.
4. **Closing edge**, with the effects at the very end: what leaves a list closes with an ellipse that follows, on both sides, the shape
   of the component it cuts. Nothing of it is written before.
5. **Handle** that moves a row, and **letter** shown while dragging along a long list. Nothing official does either.

**Effects come last.** The closing edge and curves that match the screen's corners wait until every useful screen works. One version of each, in one place: improving an effect replaces it, never adds a second.

Dropped: hand-made buttons, tab bar, groups and rows; clipping of anything other than covers.

## Already chosen by the owner

- The sheet has three heights: resting with the page above it, queue, lyrics. For the queue the cover folds to a strip that keeps
  the title and the button. For the lyrics it grows instead, and they are on it.
- Like and add to playlist sit on the cover. Swiping the cover changes track. No overflow menu and no Stop button in the player:
  sliding the mini player down ends playback and keeps the queue.
- The play button is half on, half off the edge of the cover. It is the only thing allowed to straddle an edge.
- Nothing scrolls under the mini player or the top controls, except a full-width cover. No shadow on the mini player.
- One curve everywhere, the continuous (G2) one of the components. On a phone the page has it at the top, where it separates what
  scrolls from the controls. At the bottom, and under the controls of a computer, what scrolls is cut in a straight line until the effects.
- Above an image that goes up to the top, the buttons are black at rest and white when chosen, in both themes: the image is dark in both.
- A row lies on the page with nothing behind it, except the one that plays, in ink. Grey blocks are for settings and for doors to other pages.
- One heart everywhere. Episodes and chapters are ticked as seen; only works get a heart.
- Rows always show cover, title, creator, duration. Categories are full-image tiles, any number, any name.
- The bottom bar shows icons only, each with a spoken label, and its slots never move. The folded sidebar too: icons alone, their names
  under the pointer. Google asks for names there; the owner prefers his boards.
- Actions that go together are joined, whether they can be chosen or not: search and settings, back and forward.
- On the Mac, the folded sidebar keeps pinned items reachable, and the folded player shows the whole cover with the name along it.

- **Moving around.** Each tab of each universe keeps its open pages and its scroll position. Changing universe stays on the same tab, so
  the bar never moves. Touching the current tab closes its pages, then goes back to the top. Back closes the page, then goes to
  Home, then leaves the app. On the phone a page slides in and follows the finger back; a tab, and any page of the Mac, fades in
  over the one before.
- **At the top of every page:** the universes, on the left, then search on the right. A computer has back and forward before them; a phone
  has the settings after search, and a page opened over a tab shows the back arrow instead.
- **Sidebar of the Mac:** the official rail and its official lines. A menu button at its top, then tabs, pinned items, and settings at the
  bottom. It folds as in the first version of the app: only its width changes and the names fade, every icon stays where it is. The
  title of the pins becomes a line. Pinning is offered while the page of an album or a list is open; a right click removes a pin.
  The menu of each of them pins and unpins too, for who has no right click.
- **Keyboard:** ⌘1, ⌘2, ⌘3 change universe, ⌘[ and ⌘] go back and forward, ⌘K searches.

## Performance rules

- Position, scroll and sheet movement are read when drawing, never in composition.
- No live blur. A blurred cover is a small image made once.
- No extra layer per row. Covers are decoded at the size shown, and their corners are cut once, in the picture.
- Nothing that scrolls is cut by a curve: the corners of a page are drawn over it in the colour behind.
- Lists use stable keys and light rows.

## Layout

| Width | Navigation | Player |
| --- | --- | --- |
| under 600 dp, never on a computer | bottom bar | mini player, then sheet |
| 600 to 840 dp | rail | mini player, then sheet |
| over 840 dp | rail or full sidebar | its own pane, which can fold |

Same pages everywhere. Keyboard, right click and hover are added on the Mac.

**On the phone**, the title is on grey and the page is a white sheet with round upper corners, as on the boards. The bar is official.

**The Mac window** has no title bar. It is grey, with the navigation on it, and the page is a white sheet with round corners. The system's
own three buttons lie on top, and an empty place of that band moves the window. It opens at 1200 by 800 dp, then as large as it was left. Back, forward, the universes and search are at
the top of the white page, in grey; what scrolls stops under them, and only a large image goes up behind them. The page and the player
have our curve at their four corners, 32 dp, and do not follow the smaller one macOS gives the window. The lines of the sidebar are 20 dp from its edges and 4 dp from each other. Folded, it has the
official 96 dp: the system's buttons fit in it, in line with the icons.
It is judged on the native app only: on the regular JVM, macOS draws the buttons of an older system.

## Lists and details

What each place shows, from the boards. The same parts serve the three universes later.

- **Margins:** titles, covers and blocks start 16 dp from the edge, 24 on a computer. A row goes 8 dp further on both sides, so that
  the ink of the one that plays stands around its cover.
  Doors, joined buttons and the rows of the tools are never wider than 720 dp. In a computer page under 440 dp, the controls above it are
  closer together and the chosen universe has its word alone: search keeps its place.
- **Row:** 64 dp high, as on the boards: the cover and 8 dp around it, less than the 72 of the official one. Cover or number, title,
  creator, duration, heart, menu. Touching it plays the whole list from there. A long press opens its
  menu, as a right click does on a computer, and so does a cover. One that nothing can open now is greyed, and touching a greyed cover opens its menu. In very large text the
  length goes under the title.
- **Library:** the title; the door of the likes, a tall image, beside three joined doors: offline, history, most played; the joined
  filter albums, tracks, playlists, artists; then one line with the order on the left, and on the right rows or covers, or shuffle for the
  tracks, and a new playlist. Covers are two in a row on a phone, as many as fit elsewhere. The choices of each filter are kept.
- **Album and playlist, phone:** the cover fills the width up to the top of the screen, title, creator and "2013, 12 tracks, 55 min" on its
  dark lower part, play half on its edge. Under it, joined: shuffle, heart, add to a playlist, download. Once it has been downloaded, the last one
  says so and opens the menu, where it can be removed. What is in a folder of the user has neither. On a phone, a track of a playlist
  pushed towards the start goes out of it, and can be put back. A playlist shows its first four covers. **Computer:** the cover alone at the left, on itself blurred and darkened, the words beside it. In a page under 600 dp it is smaller, and the words are above the button. Its joined buttons end with the
  menu of the page, which a phone has above it. A long online playlist goes on as one scrolls.
- **Play on an album, a playlist or a person:** when one of its tracks is the one in the player, it goes on from where it was. If it was
  played alone, what comes after it here follows. A long online playlist only knows the tracks it has read: of another one, it starts
  from the top.
- **Editing a playlist:** the pencil opens a page with its name in a field, then its tracks with a handle at the start and a button to take
  them out at the end. Each change is written at once, so there is no "Done" as on the board, and leaving loses nothing. A track taken out
  can be put back from the snackbar. Held near an edge, a row makes the list go on. A screen reader moves a row up or down,
  and a keyboard does with Alt and an arrow on the handle.
- **Person:** always round, on their own picture blurred, on the phone too. The heart follows. First tracks, then albums. Without a
  picture, the official icon of a person is on the grey, everywhere. The tracks are "Popular" when a source gave them, and only
  "Tracks" when the library did: nothing says then which ones are.
- **When it scrolls:** the large image goes away. Once it has passed the controls, the band behind them is back, with the title
  and a small play button on the phone. Nothing folds.
- **Menu of a track:** play next, add to the queue, add to a playlist, download, start a radio, go to the album, go to the artist,
  remove from the library. A sheet on the phone, a menu on a computer. An album, a playlist and a person have the same one, less what
  makes no sense for them. A radio is offered when a plugin can make one. Choosing a playlist takes the place of the menu, and a new one is named there.
- **History:** by day. **Most played:** numbered. **Offline:** see Tools.
- **Before it is known:** a page keeps its shape, with a plain grey where a cover will be. The official loading shape only comes after
  300 ms. When a source fails, what the device knows stays, and one line under it says why there is no more, with a
  button to ask again.
- What an action did, when nothing on the screen shows it, is said in an official `Snackbar`. A whole sentence ends with a
  full stop there, a few words do not.

## Player

- **Small, phone:** above the tabs. A grey bar with the cover, the title, the creator and the heart; beside it, play with its progress
  around it. Touched or pushed up, it opens. Pushed down, it goes away: playback stops, the queue is kept, and the official `Snackbar`
  offers to go on from the same second. A screen reader has the same action by name.
- **Large, phone:** a sheet that leaves the top of the page visible, darkened. The cover fills its width, title and creator on its dark lower
  part, play half on its edge. On the image: close, heart, add to a playlist. Under it: previous and next joined, the seek bar with both
  times (the first says where the finger is, while it is there), then shuffle, repeat and sleep timer joined.
- **Between them:** one number, from 0 to 1, led by the finger and only read when drawing: only its start and its end compose
  something. One finger at a time; what it does, open or push away, is decided when it starts to move. The bar becomes the sheet, the cover and play go
  from their small place to their large one, the words change. Let go, it finishes at the speed of the finger. Back closes it.
- **Another track:** the cover follows the finger sideways, the next or the previous one beside it. What plays changes when the finger leaves.
  Repeating the whole queue, the first one is beside the last. Time and its buttons go to the right in every language.
- **Queue:** "Up next", under the controls, with how many tracks are left and how long they last. Scrolling, the sheet first goes up to the
  top of the screen, then the cover gets shorter, down to a strip of 112 dp under the clock: the buttons, the title, play on its edge. Previous
  and next stay under it, the seek bar and its options go away with the page. Pulled down from its start, the sheet closes. It never rests
  half way up, unless the queue ends there. Touching a row jumps to it, its handle moves it, its menu takes it out: a long press, a right
  click, or a button if it cannot play. Pushed towards the start, it goes too, as in a playlist.
- **Lyrics:** a button with its word beside the options, an icon alone when large text leaves no room, there when a plugin can find them. On a phone the cover grows
  down to the seek bar, blurred and darker, and the lines are on it, over a smaller title; the queue leaves. Beside a pane they take the
  place of the page, on the same colours, and the player does not move; another page, back or the cross closes them.
  - The line that is sung is in full white, the others at 60 %. When the source says when each word is sung, the words light up one after
    the other. It stays a third of the way down, except the first ones, which start at the top. Touching a line goes there; moved by hand,
    they follow again after 4 seconds.
  - Without times, nothing lights up: the lines are further apart than the rows of a long one, and the verses more.
  - Two buttons, in the place of shuffle, repeat and sleep on a phone, at the top of the page elsewhere: the size of the lines (three), and
    what corrects them. That one moves them by half a second, offers the other versions found, or opens an LRC or text file. The lines stay
    in sight and follow at once: the sheet of a phone darkens nothing, and a page has it beside them, or under them when it is narrow.
  - None found: a button to look among the versions, one to open a file.
- **Sleep timer:** 15, 30, 45 or 60 minutes, or the end of the track. A choice starts it at once.
- **What does not play** is said in the official `Snackbar`, with its title and why, also when the next one plays already.
- **Middle widths:** the same two, and the small one lies on the grey under the page.
- **Its own pane:** 312 dp at the end of a window of at least 840 by 480 dp, there as long as something plays, open or folded. The cover goes up to the top with fold, heart and add to a playlist on it;
  under it, the same controls and the queue, which folds it in the same way. When nothing plays, the page has its place.
  Folded or not, it is found as it was left at the next launch, as the sidebar is.
- **Folded pane:** 112 dp. The whole cover, its own colours blurred under it, the title written along it as large as it fits, play on its
  lower edge with the progress around the button, then previous, next, heart and unfold.
- The sidebar only opens when the page keeps 480 dp beside it and the player, folded or not. The keyboard covers the player, it does not move it.
- The large player is ready before it is opened, but not placed: nothing of it is drawn or can be touched.

## Home, Explore, Search

- **Home** answers "what do I play?", and each block says why it is there, in grey under its title. From the top:
  1. one album of the user, as the large image of an album page, with play on its edge; touching the image opens it;
  2. the last tracks played, four at most, as joined grey doors: one touch plays;
  3. the mixes of the day, in the official carousel: around an artist, a decade, what is liked, what was never played. A touch opens the
     mix, a page like that of a playlist, which can be kept as one;
  4. the other albums of whom was heard last, four tracks for now, the albums added last, the artists played most in smaller circles, four
     tracks not heard for six months, the playlists. Two neighbours look different as long as it is possible, and a block with too little
     in it is left out;
  5. the rows of the plugins, and more of them at the end of the page as long as there are. Without a plugin, a button to add one.

  What comes from the library follows the rules of `ARCHITECTURE.md` and stays the same all day, and a page opened from it still has that day's tracks after a night. With no album, the page starts with its title.
- **Explore** answers "what is there?". The categories as full-image tiles, in ink without an image, eight at first, or the
  full lines nearest to it, and an arrow to all of them. Then the rows of the plugins: charts, new releases. When no source
  gives anything, it says so, with a button to add sources, or to those there are.
- **A row:** tracks are lines, four at most when the row goes on; anything else is covers that go on beyond the edge. An arrow opens the
  whole of it. The carousel is for the mixes alone: nothing says what a source puts forward.
- **A category, or the whole of a row:** its title, its own categories, then its rows. A single row shows all it holds, and goes on.
- **A silent source:** what came stays, and one line says which one did not answer, with a button to ask again. A page is
  said to be empty only when every source answered.
- **Search** is a page with the official field in ink at its top, ready to type: beside the back arrow on a phone, in place of the search
  button on a computer, where ⌘K selects its words. Explore has no field of its own, whatever its board says. Empty: the last tracks played.
  - As one types, the library answers: the best four, of which two playlists of the user at most, a line that asks all the sources, then the rest. Enter or that line: "Yours", four
    and an arrow to all, then "From your sources", which goes on. Chips keep one kind and ask for it. A track touched plays alone.
    Without a source to ask, Enter only closes the keyboard of a phone.
  - The boards make Enter open the best answer and give the Mac a window with a preview. `SCOPE.md` wins, and the Mac has this page.

## Tools

Pages opened over a tab, from the settings button. Their rows are official and stand on the page as joined grey blocks; a small title
names each group. What a row opens is said by an arrow at its end, what it changes at once by a switch.

- **Settings:** appearance; then "Content": sources, downloads; then "Your data": backup; then about. Each row says its state under its
  name: "theme of the phone, French", "3 plugins, 2 folders".
- **Appearance:** the theme as three joined buttons, device, light or dark, and not the drawn tiles of the board, which nothing official
  does. The languages are rows with a mark on the chosen one. Both change at once.
- **Sources** has two groups, and an action at the end of each title: look for updates, scan again.
  - **Plugins**, in the order they are asked, moved by their handle when there are several. A row: name, what it says of itself or what is
    wrong with it, a switch. Touched, it opens its sheet. The last row leads to those that can be added.
  - **Folders**, with their number of tracks, or how far the scan is, or that access was lost. They are read again each time the app opens. Touched, a menu: choose it again, or remove it. The
    last row adds one.
- **Add a plugin:** what the catalogues offer, asked for when this page opens and not before, then the catalogues, one more by its address, and a
  plugin from a file.
- **Sheet of a plugin,** a dialog on a computer: name, version, where it comes from, what it can do, every host it contacts, and that it sees
  neither the files nor the library. Its filled button installs, or accepts an update that asks for more hosts, those marked as new. Under it: go
  back to the version before, remove. Nothing is installed without this sheet, except at first launch, which shows the hosts itself.
- **Offline,** the door of the library: a bar with what is used and what is left, then what is coming, with its progress and one button to pause or
  go on, then what is ready, tracks, albums or playlists. Its settings are a page of their own: Wi-Fi only on a phone, the limit, remove everything.
- **Backup:** when the last one was made, a filled button to make one, a row to restore. The sheet that restores says what is inside and the
  plugins to install again. It adds to the library, whatever the board says.
- **History** can be cleared, after a dialog.
- **First launch:** two doors, a folder or the sources, and "Later" past both. Only an app with neither sees it. The sources are ticked when they
  are recommended, each with its hosts; one button installs them, and nothing asks the network before that page. An empty Home shows
  the same two doors. The first time folders are read, Home says how far it is, and fills itself.
- **Share** is in the menu of every item and playlist. The phone shows its own sheet, the Mac copies the link and says so.
- **Received by link:** a sheet with the cover, title and creator, play, keep. A playlist can be added to one's own. Nothing is kept or played
  by itself.
- **Doubtful matches:** a line at the top of the library says how many. It opens one question at a time: the track, what was found, and
  "none of these". For a moment after each answer nothing is taken, so that a fast second touch does not answer the next one.
- **About:** the version, one sentence, the source code in the browser, the licences. Each part others made has its row and opens the whole text
  of its licence. The report to copy of the board is left out: nothing writes one.
- **Left out** of the boards because the engine does not do it: a switch for the whole network or for the history, the playback page, the page
  shown first, less motion (the system says it), a weekly backup, the place of the files, a search among the settings.

## Screens

The same list for the three universes, with the presentation adapted: square covers, posters and wide images, book covers.

- **Main:** Home, Explore, Library, Search.
- **Detail:** album, playlist, artist or author, film, series, book, category, chart.
- **Playing:** mini player, full player, queue, lyrics, video, reader.
- **Tools:** downloads, plugins, settings, backup, sleep timer, history, first launch.

Every page has its empty, loading, offline and error state. A missing ability of a plugin hides its part of the page.

## Order

1. **Catalogue:** every component above with our tokens, in families, each under its official name; our own parts are in a family of
   their own. Nothing else starts before it is right. It is not in the app any more.
2. Tabs, universes and movement between pages.
3. Lists, library, detail pages.
4. Mini player, full player, queue, lyrics.
5. Home, Explore, Search.
6. Tools and first launch.
7. Video, then reader.
8. Effects.

## Always

Touch targets of 48 dp, TalkBack labels, text at 200 %, reduced motion respected, French and English, light and dark.
