# OtoHari design language

OtoHari should feel like one personal music player, even when the listener changes every color, moves the tabs or builds a cassette deck. Give the music the most space. Keep the way back obvious. Let people browse, preview, edit and share without surprising them with a change in playback.

**Use this standard for new and changed UI** in the mobile app, native phone and tablet clients, and TV. It describes the target experience. Existing screens can differ. Keep working features, saved layouts and platform conventions intact as screens adopt it.

- Open the [interactive reference](design/index.html) locally to try the album and [control gallery](design/index.html#controls) across seven themes.
- Start with [Controls and button limits](design/CONTROLS.md) to choose the right input, its appearance, feedback and overflow behavior.
- Use [Foundations](design/FOUNDATIONS.md) for color roles, brand assets, typography, spacing, motion and accessibility.
- Use [Screens and flows](design/PATTERNS.md) for placement, return behavior, states and examples of applying the rules.

## Choose the control by what happens next

| Listener's intent | Appearance and placement | Example and behavior |
| --- | --- | --- |
| Go to another area | Persistent icon **and noun** in the dock or rail. Selected container plus current state | Library keeps its own location. No commands in the dock. |
| Go deeper | Named row with trailing chevron, album cover with caption, or visibly linked artist | Albums opens a list. Back restores the same item and offset. |
| Read a fact | Plain, aligned text or a small icon with text. No raised face, arrow, ripple or focus stop | 9 tracks · 32 min, Offline, 320 kbps. If details open, use a named link. |
| Do the main task | One solid action with contrasting label, usually icon + verb | Play on an album, Save in an editor, Connect at sign-in. A browsing page can have none. |
| Act on this page | Quiet raised circle for a familiar symbol, otherwise a labeled secondary button | Shuffle next to Play, Import beside New playlist, Edit beside the page title. |
| Act on one item | Inline control or trailing ⋮ in that row. Give the menu the item's title | More actions for Northbound affects that song. Page ⋮ affects the collection. |
| Refine this view | One segmented choice for exclusive modes, chips for removable filters, labeled sort menu | On device / Community switches a source. Favorites × clears a filter. |
| Change a setting | Switch for an immediate binary choice, radio or picker for one of many, slider for a range | Autoplay takes effect now. A device picker shows the active output. |
| Select several items | Square checkboxes or platform checkmarks, selection count and a batch action | Choose tracks, then Add. Each choice leaves the others alone. |
| Reveal more here | Down caret with a label, turns up when open. Expose expanded state | Library actions reveals commands in place. A right chevron opens a destination. |
| Control playback | Stable transport group. Emphasize Play/Pause by size and position | Change the label to the next action. Keep Previous and Next in place. |
| Remove or end | Explicit verb + object, separated from routine actions. Danger color only for the risky step | Remove download and Delete playlist have different consequences. |

**Count primary actions per active task.** A selected tab, a checked choice and the persistent transport are independent states. None justifies a second filled command. A sheet takes precedence over its parent. Hide or disable interaction behind it and return focus to its opener.

**Button limits.** Use one row per action group. A phone detail page can have one command row with up to four controls including More, followed by one list toolbar with up to three controls. Never add a third row of buttons. Keep the title bar separate with up to two trailing tools. When space runs out, move infrequent actions into More. See [exceptions for dialogs, accessibility and playback](design/CONTROLS.md#button-rows-and-overflow).

## Compose a screen from the top down

1. **Location.** A root gets the quiet OH mark and consistent access to global tools. A child gets Back and the object's identity. A temporary surface gets Close or Cancel. Avoid stacking three headers.
2. **Purpose.** Give the current album, query, task or queue one title. Put context under it. Use one adjacent group of actions. Keep frequent and hard-to-guess features visible by name.
3. **Content.** Align titles, section labels and rows to one leading gutter. Use space before borders. Use a surface for an independently meaningful group. Keep repeated songs flat. Avoid a card inside every card.
4. **Continuity.** Reserve space below the last row for the mini-player, navigation and system inset. A keyboard, sheet or floating dock must never hide a focused control or the last result.

### Example · album detail

| Region | What the listener sees | What it means |
| --- | --- | --- |
| Top | Back · cover · Signals · The Slow Hours | Identity, with a link to the artist |
| Action row | ⋮ · Shuffle · **▶ Play** · Download | One listening decision, quieter alternatives |
| List header | Track number ↓ · 9 tracks · Filter | Sort opens a menu, count is a fact, Filter refines results |
| Song | 01 · Northbound / 3:23 · ⋮ | Tap title to play, tap ⋮ for this song. Neither opens album options. |
| Bottom | Current song and transport above Library | Playing something does not erase the album or move tabs |

**Example · adding a feature.** Suppose we want “Find in queue.” It searches the current queue, so put it in Queue options with a search glyph and a label. Selecting a result scrolls to that occurrence, preserving playback. Show the occurrence number for repeated songs. Closing the search restores the previous position if nothing was chosen. An app-wide Search tab would imply a different scope.

## Adoption and decisions

**Native phone implementations** enter through Android `ListeningTheme` and iOS `ListeningRoot`. Both use `DeviceTheme.phonePalette`. Pair Android `actionFill` with `actionInk` and SwiftUI `colors.action` with `colors.onAction`. Standalone text and icons use `lettering` or `lime` on Android and `colors.text` or `colors.accent` on iOS. Check the resolved role even when a name suggests a specific color.

Use `PrimaryButton` and `SecondaryButton` on Android, and `.listeningPrimary()` and `.listeningSecondary()` on iOS. Use `PhoneIcon` or a named platform icon for familiar tools. For immediate preferences use `ListeningSwitch` or the root SwiftUI toggle style. For pending edits use `DraftCheck` or `DraftCheckStyle`. Use `PhoneChoice` or `PhoneSettingsChoice` for a menu of values. Preserve the user's custom player layout and artwork scope.

**Review a whole journey.** Start with sign-in, Home and the Library list. Open an album, play a song, expand the player, edit Queue and return. Verify Search, Discover, playlists, Requests, downloads, Settings, account and editor sheets with the same theme. Check a selected and unselected state on each, including the return from More.

| Decision | Standard | Review guidance |
| --- | --- | --- |
| Selected destination | Use a filled selection with an icon and caption. | Keep the selected destination in the dock or rail. The marker is only a comparison in the preview. |
| How many labels | Label Play and unfamiliar commands. Use icons for familiar secondary controls. | Show labels if someone needs to tap to discover the meaning. Check narrow widths and translations. |
| Light theme | Use borderless signature lime for the primary action and selected tab, with charcoal text and icons. | Use neutral surfaces, underlined links and a distinct keyboard focus ring. Custom themes retain their own colors. |
| Brand and theme | Keep the full wordmark fixed. Tint only the compact in-app symbol with a tested theme role. | Use fixed brand ink on the symbol if recognition suffers. Compare Dark, Light and Ocean. |
| Density | Keep compact two-line song rows and generous section gaps. | Increase row height for large text or frequent wrong taps. Keep target sizes and metadata legible. |

Ask a listener to **open an album without playing it**, **put one song next without replacing the queue** and **change a theme and return**. Observe their first tap, unintended playback, wrong menus and recovery without coaching. Compare one design change at a time. If a rule fails, revise the shared component and repeat the same tasks on the other platform.

## Rules for changes

- Name the object, action, entry point, feedback and return path before choosing a style. Reuse a component with that behavior. A new control needs a reason the existing patterns fail.
- Keep names, icons, scope and outcomes aligned across platforms. Allow native sheets, focus, spacing and Back gestures. Themes may change the finish, never the meaning.
- Change a shared role in its theme source, then check its consumers. Avoid screen-specific hex values, special button shapes and a second icon for the same action. Exemptions include actual artwork, material textures and host-owned UI.
- Ship a new feature with a visible route from the relevant screen, an accessible name, an unavailable state and a test that gets there using ordinary controls. A gesture or a release note cannot be its only entry.
- Update this guide, the example and the affected platform tests when changing a shared pattern. Keep both branch copies aligned. Record narrow exceptions with the component, reason, scope and a way to verify them.

### Checks before review

From `mobile/` with the project's pinned dependencies installed, run `pnpm check` and `pnpm build`. For the design check alone run `pnpm design:check`. After an intentional preset change, review both platforms, run `pnpm design:update` and inspect the [generated preview data](design/palettes.js). Do not edit it by hand.

With Playwright Chromium installed, run `node scripts/test-design.mjs` from `mobile/` to exercise the gallery, the Light buttons, overflow, and touch sizes at 320, 390 and 1280 CSS pixels. Set `CHROMIUM` to use a local executable. These tests cover the interactive reference. Verify actual client screens separately.

The [check](mobile/scripts/check-design.mjs) loads the actual Svelte palettes through Vite. It checks the Light design palette, shared web button heights, primary and focus tokens, foreground pairs, the preview snapshot, the shared native preset literals when those sources are present and the three SVG masters. It does not inspect rendered screens, imported themes or interaction quality.

- [ ] In a five-second look, can a listener tell where they are, what will play, and what is tappable? Cover the color cues and check again.
- [ ] Show the entry, result and return with synthetic data. Check the item menu versus page menu, Back, dismiss, Undo and playback continuity. Verify unavailable and stale states.
- [ ] Compare Dark, Light and a non-green theme. Try bright, dark and missing covers, glass, reduced motion, a narrow phone, large text and long localized labels. Check the actual composite colors.
- [ ] Exercise touch, keyboard, TalkBack or VoiceOver as appropriate. For TV, start at a known focus and complete the route with the remote. Include a way out.
- [ ] Report platform, build, viewport, theme and untested cases. Use device or simulator evidence for native behavior.

## Why these rules

Spotify's [Encore engineering discussion](https://engineering.atspotify.com/2023/05/multiple-layers-of-abstraction-in-design-systems) explains how shared foundations and configurable components can support different products. OtoHari shares meanings across the catalog and player while allowing expressive player finishes.

Apple's [tab bars](https://developer.apple.com/design/human-interface-guidelines/tab-bars), [toolbars](https://developer.apple.com/design/human-interface-guidelines/toolbars) and [buttons](https://developer.apple.com/design/human-interface-guidelines/buttons) inform the separation of destinations and commands. Android's [adaptive navigation](https://developer.android.com/design/ui/mobile/guides/layout-and-content/layout-and-nav-patterns) and [button hierarchy](https://developer.android.com/develop/ui/compose/components/button) support the same distinction across window sizes. The specific layouts, limits and examples here are OtoHari decisions.
