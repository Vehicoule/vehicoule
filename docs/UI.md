# Vehicoule: UI

The HTML boards say what each screen shows and the spirit of it. Official Material 3 Expressive says how it is made.
When a board and this page disagree, this page wins. The boards also say what each page is for: start there.

## Method

1. Official components first, with our tokens. A custom part needs the owner's agreement and a reason, and is listed below.
2. Before a screen is coded, its components are named. After, the owner tries it on the Xiaomi 17. Not before that is it done.
3. One block at a time. Phone first, then the same block on the Mac.
4. Screens are built on the demo engine, then connected.
5. Each block is measured against the budgets of `ARCHITECTURE.md` before the next one starts.

## Tokens

- **Colour:** pure black and white, swapped by the theme, through the official colour scheme. Colour comes from images only.
  The contrast pairs of the boards are kept as a test.
- **Type:** Google Sans Flex, and Bricolage Grotesque for large titles.
- **Shape and motion:** the official expressive shapes and motion scheme, unchanged. No hand-written duration or curve.
- **Icons:** Material Symbols Rounded. An icon stands alone only if everyone knows it, otherwise a word.

## Components

| Need | Official component |
| --- | --- |
| Tabs on the phone / on the Mac | `ShortNavigationBar` / `WideNavigationRail` |
| Rows of tracks, episodes, chapters | `SegmentedListItem` |
| Rows of covers | lazy row, or the official carousel for featured items |
| Page title and actions | flexible top app bar |
| Universe and filters | connected `ButtonGroup` |
| Play, previous, next | `ButtonGroup` of icon buttons |
| Seek bar | `Slider` with the wavy progress track: 5 dp played, 3 dp left, flat when paused |
| Menus and choices | `ModalBottomSheet` on the phone, `DropdownMenu` on the Mac |
| Search | `SearchBar` |
| Swipe a row | `SwipeToDismissBox` |
| Loading | `LoadingIndicator` |
| Add, sort, settings | official buttons, switches, text fields |

**Player buttons:** play is an official large button (96 dp), previous and next medium ones (56 dp), all resting on the same
bottom line. Play goes from round to soft square with the official shape change.

## Custom parts

Only these, in `design`:

1. **Player sheet.** No official one grows from a mini player. One movement led by the finger: cover, title and button fly from
   small to full. Same feel as Blood (stiffness 360, damping 37).
2. **Cover cut around the play button** on full-width images. The button itself is official.
3. **Progress around the play button.** It follows the button's shape, round then soft square, which the official ring cannot do.
   It takes the look of the official indicator: same thickness, round ends, gap between played and left, wave while playing,
   flat when paused. Drawn on the button's own official shape, moved outwards by a constant gap.
4. **Edge effect** on covers only, never on tabs, tiles or rows.

**Effects come last.** Edge effect, continuous (G2) curves and curves that match the screen's corners wait until every
useful screen works. One version of each, in one place: improving an effect replaces it, never adds a second.

Dropped: hand-made buttons, tab bar, groups and rows; clipping of anything other than covers.

## Already chosen by the owner

- The sheet has three heights: resting with the page above it, queue, lyrics. In the last two the cover folds to a strip that keeps
  the title and the button.
- Like and add to playlist sit on the cover. Swiping the cover changes track. No overflow menu and no Stop button in the player:
  sliding the mini player down ends playback and keeps the queue.
- The play button is half on, half off the edge of the cover. It is the only thing allowed to straddle an edge.
- Nothing scrolls under the mini player or the top controls, except a full-width cover. No shadow on the mini player.
- One heart everywhere. Episodes and chapters are ticked as seen; only works get a heart.
- Rows always show cover, title, creator, duration. Categories are full-image tiles, any number, any name.
- The bottom bar shows icons only, each with a spoken label, and its slots never move.
- On the Mac, the folded sidebar keeps pinned items reachable, and the folded player shows the whole cover with the name along it.

## Performance rules

- Position, scroll and sheet movement are read when drawing, never in composition.
- No live blur. A blurred cover is a small image made once.
- No extra layer per row. Covers are decoded at the size shown.
- Lists use stable keys and light rows.

## Layout

| Width | Navigation | Player |
| --- | --- | --- |
| under 600 dp | bottom bar | mini player, then sheet |
| 600 to 840 dp | rail | mini player, then sheet |
| over 840 dp | rail or full sidebar | its own pane, which can fold |

Same pages everywhere. Keyboard, right click and hover are added on the Mac.

## Screens

The same list for the three universes, with the presentation adapted: square covers, posters and wide images, book covers.

- **Main:** Home, Explore, Library, Search.
- **Detail:** album, playlist, artist or author, film, series, book, category, chart.
- **Playing:** mini player, full player, queue, lyrics, video, reader.
- **Tools:** downloads, plugins, settings, backup, sleep timer, history, first launch.
- **Not drawn yet:** recommended plugins at first launch, an item received by link, doubtful matches after a change of provider.

Every page has its empty, loading, offline and error state. A missing ability of a plugin hides its part of the page.

## Order

1. **Sample page:** every component above with our tokens, on one page, on the phone. Nothing else starts before it is right.
2. Tabs, universes and movement between pages.
3. Lists, library, detail pages.
4. Mini player, full player, queue, lyrics.
5. Home, Explore, Search.
6. Tools and first launch.
7. Video, then reader.
8. Effects.

## Always

Touch targets of 48 dp, TalkBack labels, text at 200 %, reduced motion respected, French and English, light and dark.
