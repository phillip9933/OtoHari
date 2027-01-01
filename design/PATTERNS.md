# OtoHari screens and flows

[Design language](../DESIGN.md) · [Foundations](FOUNDATIONS.md) · [Controls and button limits](CONTROLS.md) · [Interactive reference](index.html)

## Where a new feature belongs

Start with the object the listener wants to change. Choose the narrowest scope that fits. A task can have shortcuts, but give it one predictable home and one name.

| Scope | Place | Keep out |
| --- | --- | --- |
| Entire area | Labeled dock destination, rail or sidebar | Play, Refresh and other verbs |
| Persistent listening | Mini-player, expanded player and output selector | Page filters and editing |
| Current album or playlist | Action row near the title, then collection menu | Commands for just one track |
| Visible list | Search, sort, view, filters immediately above results | App preferences |
| One occurrence | Trailing row menu, titled with the song | Changes to every copy |
| Device or account default | Settings topic with current value and scope | Repeated controls on every page |

A destination answers “Where am I going?” A button answers “What will happen?” A switch answers “Is this on?” A fact needs no tap. If the answer depends on the icon's color, change the design.

### Navigation and layers

- **Roots.** The normal phone defaults are Home, Library, Search, Discover and Requests. Respect the listener's order, hidden tabs, start screen, available capabilities and configured shortcuts. A dock tap opens the section root. Keep the Search draft and result context across tabs. Back within a section restores the parent list, filters and scroll anchor. Re-selecting a root must never start playback.
- **Section swipes.** Slide the page and its header together. Keep one live mini-player and navigation bar in place. Change the selected tab only when the swipe completes.
- **Details.** Push stable content such as an album or artist. Keep the parent tab selected. Back retraces the actual path, even when an artist was opened from Search. Expanding the player leaves that path intact.
- **Menu.** Offer a short list of immediate, object-specific verbs. Put frequent actions first, related actions together and destructive ones last. If options need explanations or a preview, open a titled sheet. Do not bury a frequent command in successive More menus.
- **Sheet.** Give one choice or short task its own title and exit. A picker can apply immediately and close. A draft gets Cancel and Save. Use a full page for long forms, multi-step editing or comparison. A confirmation names the object and consequence.
- **Exit.** Back or Escape handles the top layer first, then selection or editing, then the detail. Collapse the player to the source. Warn only when closing would lose work. Return focus to the opener, or to the next logical row after removal.
- **Feedback.** Inline for field problems and persistent conditions, brief acknowledgment for a completed reversible action, modal only for a consequential decision. Announce changes once. Never put necessary recovery in a message that disappears.

## Screen recipes

| Screen | Reading and action order | Guardrail |
| --- | --- | --- |
| Connect | Product identity, server field, recommended sign-in, alternative methods | Keep the typed server after an error. Explain the next remedy beside the field. |
| Home / Discover | Title, configured sections, cover and caption, section link | Make the first music visible early. Show Preview explicitly where a clip is available. A preview leaves the queue intact. |
| Library | Category icon and name, optional count, disclosure | Stable category targets. Keep the count inside the parent link with no separate action. |
| Search | Query, scope, grouped results, explicit expansion of scope | Preserve query and keyboard intent. Distinguish no match from a failed lookup. |
| Album / artist | Cover or portrait, name and linked credit, Play with quiet alternatives, tracks or releases | Give edition choice a menu. Keep track sort and filter next to tracks. Use a visible cue on linked metadata. |
| Playlist | Cover, name, owner or count, Play, Shuffle, More, rows | Enter Edit before exposing drag handles or removal. Separate removing a song from deleting the list. |
| Mini-player | Artwork and title open Now Playing. Play/Pause and Next are sibling targets | Give the controls their own hit areas. Scrolling or tapping the title cannot trigger Next. |
| Now Playing | Collapse, output, artwork, title, artist, seek, transport, additional controls | Standard transport order is Repeat, Previous, Play/Pause, Next, Shuffle. Preserve customized layouts. A stylized dial retains an adjustable value and an alternative to dragging. |
| Play queue | Title and tools, named queue or mode, current occurrence, upcoming items | Stable numbers for repeated songs. Show Edit and Done in the same place. Reorder without starting playback. |
| Requests | State, release, progress, contextual recovery | “Queued” is a fact. “Review matches” opens a task. Explain permission limits. |
| Downloads | Local availability, progress or size, actions for the saved copy | “Remove download” means this device. Explain when the library copy remains. Indicate partial availability before a batch action. |
| Settings | Topic, grouped rows, current value, appropriate control | Chevron for another page, switch for immediate change, check for an exclusive choice. Avoid a switch plus chevron on the same target. |
| Theme / layout editor | Current target and orientation, preview, controls, reset, Cancel and Save | Label draft changes. Keep reset scoped to the selected variant. Make the last working selection recoverable. |

### Examples to use in review

**Short phone windows.** Pause a song, rotate to landscape and increase text size. In Requests, Back and the Activity and Downloads tabs share a row. Scroll to Previous and Next in History and in server downloads. Each page control must settle fully above the mini-player. Keep recovery actions in the scrolling content when a failed refresh would hide the list. In Find in queue, make sure the keyboard leaves a way to reach matches, load more songs and close without changing playback.

**Library → Albums → Signals → Northbound.** Tap the cover to open Signals. Tap Play to start the album. Tap the song's ⋮ to open commands headed “Northbound”. Choose Play next to insert one occurrence without interrupting the current song. Acknowledge the change. Returning from the album reveals the same cover in the same sort order.

**Settings → Themes.** The Themes row shows the current name and a chevron. A check identifies the selected theme. A preview swatch is part of that row, with no separate hit area. If the listener edits a custom palette, the editor gains Save and Cancel. A contrast issue names both roles. Cancel restores the last applied theme.

**Theme choices.** Pair each theme name with its palette in the picker. Mark the active choice with a check. Give App icon and Album artwork background their own headings. Under Custom, distinguish installed icon presets from a Home screen shortcut with listener-selected colors. Preview both logo and background before saving.

**Full-screen fireplace.** A fireplace filling the entire grid with zero padding covers the screen in either orientation. Keep the listener’s controls and labels clear of cutouts. Leave unassigned space free of playback controls. Support swipe down and an accessible way to return to browsing even when the layout omits Close.

**Back gestures.** A swipe in from the leading edge goes to the same parent as Back. Keep gestures inside the page available for paging, selecting and adjusting controls. A cancelled swipe keeps the current screen and scroll position.

**Play queue → Edit.** The playing row retains its marker while another row has keyboard focus. A grip changes order. Offer a labeled move action for non-drag input. “Remove from queue” targets that occurrence only. If the queue changes while a move is pending, refresh the affected rows and ask for a fresh choice. Never apply the old index to a different track.

## Component states

| State | Visual signal | Behavior |
| --- | --- | --- |
| Rest | Familiar face, legible verb or destination | Expose name, role and current value. Avoid generic “More” in repeated rows. |
| Pressed / hover | Native ripple, highlight or tonal change | No layout jump. Hover reveals no essential command. Activate once on release. |
| Focused | Distinct ring outside the target | Visible on every theme. Scroll into view above bars and keyboard. |
| Selected / on | Check, marker or filled glyph plus state styling | Announce current, checked, pressed or selected as appropriate. Keep the accessible name of a toggle stable. |
| Busy | Preserve width, show progress and a specific verb such as “Saving…” | Prevent duplicate writes. Keep unaffected actions available. Offer Cancel for lengthy work where supported. |
| Unavailable | Disabled treatment and nearby explanation when recoverable | No silent no-op. Omit inapplicable or unauthorized actions. Keep a path to fix temporary conditions. |
| Complete | Updated value or “Added to queue” with Undo where safe | Preserve context and focus. Avoid a success dialog for a routine edit. |
| Failed | Plain-language reason and a local action | Keep content and draft. If a write has an unknown result, reload its state before retrying. |

For lists, distinguish first load (skeleton or short status), background refresh (retain rows), empty library (explain how to add music), empty filter (Clear filters), connection trouble (show available content and Retry) and denied access (explain who can help). Distinguish a sample, local copy, server library item and catalog result with text or named icons. Keep artwork dimensions stable when images are missing.

### Labels and icons

Use verbs for actions and nouns for places. “Play next” inserts immediately after the current song. “Add to end” appends. “Preview” plays a clip. “Open album” navigates. Reserve “Delete” for loss of the underlying object. Use “Remove from playlist” or “Remove download” for narrower operations.

Allow an icon alone for familiar, frequent actions such as Play/Pause, Next, Back, Search or More in a known context. Give unfamiliar commands a visible name. Pair every icon-only control with a localized accessible name. In repeated rows include the object, such as “More actions for Northbound”. Offer the same actions without swipe, long press or drag. Do not nest an actionable button inside another button.

## Adapting the same experience

- On a narrow phone, keep the primary action and most useful secondary action. Move infrequent actions into a clearly labeled menu before shrinking targets. Let captions wrap. Keep actions in the same order across related screens.
- On a larger window, use a rail or sidebar and a list beside a detail pane when both remain readable. Keep selection on rotation. Cap reading width for prose. Allocate extra space to covers, columns or queue context.
- On TV, keep visible labels, predictable directional neighbors and a clear return path. Move focus across a shelf and down to the next shelf. Avoid focus traps and touch-only gestures. Show a control's name when focused. Check playback state and focus independently.
- For Android Auto, CarPlay, widgets, lock screen and media notifications, use the host templates, standard media semantics and supported actions. Match the in-app wording and playback state.

## Reuse before adding a variant

| Task | Svelte | Compose | SwiftUI |
| --- | --- | --- | --- |
| Header / navigation | App.svelte and existing board navigation | PhoneHeader, PhoneNavigation, DirectoryLink | PhoneHeader, PhoneNavigation, DirectoryLink |
| Lead and secondary commands | app.css `.primary`, `.secondary`, `.icon-button`, `.text-button` | PageAction, PhoneIcon, AlbumIcon, MenuAction | PageAction, PhoneAlbumButton, PhonePlayerActions |
| Player and row options (Song, Mix & DJ, Audio) | PlayerMoreMenu, TrackActions | PhonePlayerMenu | PhonePlayerActions |
| Queue | PlayerView and SavedQueues | Queue and QueueFinder | QueueView and QueueFinder |

Use the closest implementation in the current branch. If two screens need the same new behavior, define the variant alongside the shared component, document where it belongs and add an example. Keep component parameters about purpose and state. Avoid per-screen fill, radius and padding overrides.

## Output EQ on phones

Show **Output EQ** under both **Equalizer** and **Audio output**, including while idle. **Shared default** controls the curve for outputs without their own. Keep saved devices and named profiles available while disconnected. Store only listener-entered nicknames for identifying devices offline.

Open one sheet per output. Save applies only to the device the listener opened, even after a route change. Cancel or dismiss discards the draft. **This output** allows an independent curve, including a deliberate off setting. Switching back to **Shared default** removes the separate curve on Save. A headphone correction stays specific to the output. **New profile** creates a reusable copy. Copying to the shared default uses just its 10-band curve.

## Skin editing in Now Playing

On Android, **Edit player layout** opens the current screen in the grid editor. **Buttons** edits shortcut slots. **Layout library** browses built-in and saved players. **Community** opens compatible designs on demand. Show an unchanged preset once, with an **In use** badge. Retiring a preset only changes the gallery. Preserve the active layout, saved copies and imports. Use sample data for previews and leave playback alone.

On Android, **Record player** follows the Community builder’s Classic walnut layout. Use one continuous wood surface, a centered full-cover record, a slim arm and a volume knob. Keep the portrait deck clear of shortcut rows. The square silver buttons and five rating keys sit below the record. **Record artwork** switches between **Full record** and **Center label**. **Halo turntable** keeps the graphite deck and five upper shortcuts from Android 2.0. Preserve the original renderers for saved 2.0 decks, including the six-key variants. **Studio 33** remains a separate choice.

- Open a preview and swipe across it or use the arrows. **Full layout** includes the arrangement. **Finish only** uses its surface and transport finish while preserving existing media, positions, custom colors and locked sections.
- In **Buttons**, number the shortcut slots on the sample. **Apply to draft** records one undoable change. Back cancels. Picking an action already present swaps the actions. Keep the positions, button finishes and lock rules. Use the full editor to add or remove slots or change transport controls.
- When opening the library from Now Playing with a clean draft, **Apply layout** keeps a copy of a custom layout before replacing it. **Customize** opens an editable draft. In Settings or with pending edits, **Apply to draft** leaves the active player alone until the listener applies the draft.
- **Style → Sections** adjusts a whole part of the player. Locking a section protects its members during editing. Playback remains interactive. Moving a track card keeps the text, heart and scrubber together.
- **Style → Select items** lets the listener tap the canvas, pick from a list or select all unlocked items. Show the number selected and the count each control affects. Use the original item IDs for numbered text and compound controls. Store edits in the existing layout fields. The selection lasts for the editing session.
- Move selected items together only if every item fits. Adjacent LCD panels with the same tint share their edges. When an entire existing track card is selected, apply one LCD finish behind its controls. A partial selection preserves the surrounding card.
- In **Style**, keep the center key independently adjustable. A single track card finish includes paper, frosted and LCD options. Continue the display behind the heart and other controls inside it. Individual LCD colors remain overrides until cleared.
- In **Artwork**, drag the outline to choose the part of the cover that appears on the record or cassette. At minimum zoom the entire width of the image is available. Preserve the crop during export. The record label and cassette reels can move while lighting stays fixed. Provide a still version.
- **Cancel** discards the style draft. **Use changes** adds one undoable edit. **Layout library → Save a copy** keeps a named variation. Full preview uses the playback renderer without selection marks.

In **Preview**, use **Sample text** to try a long title, special characters or missing tags. Check the final line and the LCD edges. Return to editing to adjust the text. A sample change leaves the draft, Undo history and current song untouched.

Try Tape deck, apply it to the draft, then set the center button to silver and lock Playback buttons. Choose **Use changes**. From the library, try Studio 33 with **Finish only**. Confirm the cassette and controls keep their appearance. Undo the change before saving.

### Customizing a player on Android

- Tap a part to select it, then tap again to edit it. **Button action** changes a shortcut. If the new action is in use, swap actions and preserve each slot's finish.
- Open **Style → Sections → Stack sections** to reorder rows. Move all the parts of a row together. Disable moves that would displace a locked part.
- Under **Style → Select items**, pick Previous and Next. Save a group, apply a finish and try Undo. A named selection is reusable. A later edit to one button leaves the other button alone.
- For titles, artists, album names and custom text, try **Follow artwork edge**. Place one caption above the spindle and one below it. Keep the original grid position so the caption can be detached. Always expose the full text for accessibility.
- Under **Style → Remix**, choose the quick controls in **Designer**. Switch to **Listener** to check the result. Only show adjustments that can affect the player. Keep the full editor available.
- Use v6 for these new finishes, attachments, saved selections and explicit Remix options. The Android preview and local Community editor can exchange the layout as JSON. Older clients and the live Community gallery need a compatible reader before distribution.

Existing v2–v4 documents retain their artwork and finish behavior. Only an explicit skin in v5 or v6 can opt into Realistic. A matching walnut background must never convert a Classic deck. Share named built-in materials and controls in the layout file. Keep covers, local file paths and executable content out of skin exports.

The realistic turntable uses a transparent platter over the canvas. Its center label rotates around (418, 515) and its tonearm pivots around (870, 166) in a 1000-unit square. Stationary lighting and the playback-driven arm are separate from label rotation. On Android the stylus follows the track position from the outer groove to the inner groove. A new queue occurrence resets its position even when the cover stays the same. Unknown durations start at the outer groove. While listening, tap the arm to lift it off the grooves and pause. Tap it at rest to resume playback. Keep a standard Play control available. Round silver, graphite and gold controls keep their hit areas when pressed.

The community designer uses the original artwork. Native apps ship compact versions. To regenerate the five turntable and metal key maps, compile `design/Turntable.cpp` with a C++17 compiler and `$(pkg-config --cflags --libs cairo)` in an empty scratch directory. Compare the generated PNGs with the browser skin resources. When changing an optional download, update the pack and the mobile finish indexes together.
