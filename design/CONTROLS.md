# OtoHari controls

[Design language](../DESIGN.md) · [Foundations](FOUNDATIONS.md) · [Try the controls](index.html#controls)

## Choose by consequence

Ask what remains after the tap. A **button** does something once. A **switch** changes a persistent setting immediately. A **toggle button** changes the state of the object under your finger. A **checkbox** adds an independent choice to a set. A **radio group** or **picker** selects one value. A **link** takes you somewhere. A **label** only explains.

### Buttons

| Purpose | Appearance | Interaction |
| --- | --- | --- |
| Lead command | One filled face, short verb, optional leading icon. Use a pill for Play and a rounded rectangle for Save. | Run once. Hold the width while busy. Play becomes Pause. Save returns to the previous view only after success. |
| Secondary command | Quiet raised circle with a 20–24 unit icon, or neutral rounded rectangle with a verb | Shuffle and Download act on the current album. Label a less familiar action such as Import. Show its result in place. |
| Quiet action | Text with a verb, no container, full hit area | Cancel, Clear and Undo stay near the change they affect. Use explicit words for unfamiliar actions. |
| Toggle button | Same footprint in both states. Outline heart becomes solid, Repeat gains a mode indicator. | A favorite has a stable accessible name and pressed state. Repeat announces Off, All or One. Keep the target in place. |
| Destructive command | Separated from common actions, explicit object, platform danger treatment | Offer Undo for a reversible removal. Confirm loss of the underlying object. Put initial focus on the safe choice. |
| Overflow | Vertical ellipsis in the same position for each item. Visible “More” where scope is unclear. | Open a titled list of verbs. Use the item's name as context. Dismiss after choosing one action. Cancel and Back make no change. |

**OtoHari Light** uses a borderless lime face with charcoal symbols and text on the lead command and selected tab. Neutral raised surfaces carry secondary commands. Use a tonal change on press and hover. A keyboard or remote focus ring appears only while focused. Keep needed input boundaries visible, such as an empty checkbox or slider thumb.

### Selectors and form fields

| Control | Choose it when | Appearance and behavior |
| --- | --- | --- |
| Dropdown / single-value picker | One value from a short, familiar list. Prefer it for 4–7 short options or when space is tight. | Keep the label visible, show the current value and a down caret. Open at the current choice with a check. Select once to update and close. Outside tap, Escape or Back keeps the old value. |
| Searchable picker | A long or changing list such as playlists, or 8+ options | Open a titled sheet or page with search, current selection and a clear exit. Preserve the search on return. Use an empty-result message and Clear search. |
| Radio group | One mutually exclusive choice. Use 2–5 visible rows when comparing descriptions matters. | Empty circles with one filled dot, or native single-choice checkmarks. Tap anywhere on the labeled row. Selecting another clears the previous choice. Tapping the active choice leaves it selected. |
| Segmented control | Switch between 2–3 related views, up to 4 on wide screens | Equal-height joined segments, one selected face and state cue. Update the content below immediately. Never wrap segments or mix verbs with choices. Use a picker when labels cannot fit. |
| Switch | One on/off preference that takes effect immediately | Label at the leading edge, sliding thumb at the trailing edge. Position and an accessible value convey state. Activate the labeled row once. No Save button. On failure restore the previous state and explain. |
| Checkbox | Pick zero, one or many independent items, or include a draft option | Square, tick for selected, dash for a partially selected parent. iOS can use native multi-select checks. Show the selected count. Select all covers the named scope only. Mixed → all → none. Review before applying a batch. |
| Filter chip | Reversible refinement of the current results | Short pill with check or × and accessible state. Tapping removes or toggles that condition. Keep the results count nearby. Use a full filter sheet for a complex query. |
| Slider | Continuous or finely stepped values such as volume or seek | Labeled track, distinct thumb, filled portion and readable value with units. Update the value during drag. Commit seek on release. Offer a non-drag alternative and adjustable semantics. |
| Stepper | Small, precise increments such as grid columns | Minus, current value and plus in stable positions. Disable the appropriate end at the limit. Announce the value and unit. |
| Text or search field | A new name, query or other free text | Persistent label, visible insertion point, appropriate keyboard and Clear when populated. Validate near the field without erasing the draft. Enter submits only when the result is unambiguous. |
| Disclosure | Reveal related content in the same place | A down/up caret and expanded state. Keep the trigger in view. A trailing right chevron goes to another screen. Never put a switch and a disclosure on the same target. |

**Dropdown versus More.** “Sort by · Track number ▾” shows a stored choice. “More actions for Signals ⋮” offers Play next, Add to playlist and Share. The first updates the displayed value. The second performs an action and keeps its original label. Use the platform picker, menu or bottom sheet that preserves this behavior.

**Draft versus immediate.** Autoplay is a switch because playback behavior changes now. Selecting three songs for a playlist uses checkboxes and a single Add button. Changing the selection leaves the playlist untouched until Add. If a choice changes an editor draft, tell the listener when Save takes effect. Avoid an immediate switch in an otherwise deferred group.

## Button rows and overflow

These are OtoHari's layout limits at normal text size. Treat counts as maximums. Fit fewer controls whenever labels, available width or touch areas require it.

| Region | Rows | Maximum visible controls | When space runs out |
| --- | --- | --- | --- |
| Page header | 1 | Back or Close, title, up to 2 trailing tools including More | Move the least used tool into More. Allow the title to grow vertically. |
| Album, artist or playlist commands | 1 | 4 including More. Prefer Play plus 2 familiar icons. | Keep Play and the highest priority alternative. Move remaining actions into the collection menu. |
| List toolbar | 1 | 3, typically Sort, Filter and View | Keep the most used control and combine others in list options. A count is plain text. |
| Repeated song row | 1 | 1 trailing menu in browse mode, up to 2 tools when editing | Keep the main song target separate. Show less common actions in the item menu. |
| Filter chips | 1 at rest | Up to 3 chips including a “+N filters” summary | Open the filter sheet for the full list. Wrapping is fine inside the expanded sheet. |
| Form footer or confirmation | 1 normally, 2 stacked if needed | 2 total, typically Cancel and Save | Stack full-width actions if translated names or large text require it. A native action sheet may use a vertical list of choices. |
| Mini-player | 1 | 2 transport buttons plus the song target | Keep Play/Pause. Put the rest in the full player. |
| Standard full player | 1 transport row and 1 auxiliary row | 5 transport controls and up to 3 tools | Preserve Previous, Play/Pause and Next. Move modes and extras into player options first. The timeline is its own input. |

**Two consecutive button rows maximum in the page body.** Use the first for object commands and the second only for tools that change the list below. A toolbar that repeats the album commands fails review. The global dock, title bar, passive metadata and separately spaced form fields are outside that count. A list of named settings, radio options or menu items uses a vertical list and follows its own spacing rules.

1. Measure after safe areas, gutters, localization and text scaling. Leave 8 units between adjacent standalone controls. Keep hit areas at least 48 dp on Android and 44 pt on iOS or 44 CSS px on touch web.
2. Preserve the main action. Remove redundant text from familiar secondary icons first, keeping the accessible name. Reserve a place for More before filling the last slot. Reuse an existing menu for the same object.
3. Move low-frequency commands into that menu in consistent order. Keep 3–6 visible choices as a useful starting point. Group longer lists in a sheet. Avoid a second nested More or horizontal scrolling for essential commands.
4. Keep destructive actions last and separate. At large type or on a very narrow screen, let labels wrap vertically or stack a pair of decisions. Never shrink a target to meet a count. Respect saved player layouts and native host templates.
5. On tablet or TV, keep the same priority. Use spare width for the content or a separate list pane. Preserve focus order and a remote-accessible More action.

**Example.** An album has Play, Shuffle, Download, Add to playlist, Play next and Share. Show Shuffle, Play and Download. If the header already has album More, place the final three there. Without a header menu, put More in slot four. At a narrow width show Play, Shuffle and More and put Download first inside More. Do not spill Share onto another row.

## Input and review

Give a repeated icon its object name. Each labeled row is one focus stop per action. Keep the visual label and accessible name consistent. Never let both a parent and a nested input apply the same change. Plain information is outside the focus order.

- **Touch and pointer.** Press gives immediate feedback. Release completes one action. Moving away cancels the press. Keep hover optional.
- **Keyboard.** Tab moves between controls. Space toggles a switch or checkbox. Arrow keys move between radio choices and adjust ranges. Use native picker keys. Escape closes the top surface and restores the trigger.
- **Remote.** Directional focus identifies the next target independently of which choice is saved. Select activates. Back closes a picker without committing an unconfirmed change.
- **Review.** Test zero, one, several and all selected. Test both ends of a range, canceled selection, failed writes, long labels, zoom and overflow. Verify every hidden action can be reached and Back restores the same context.

Apple's [pop-up button guidance](https://developer.apple.com/design/human-interface-guidelines/pop-up-buttons) distinguishes choosing a value from performing a command. Its [segmented control guidance](https://developer.apple.com/design/human-interface-guidelines/segmented-controls) informs the treatment of exclusive views. Android documents [menus](https://developer.android.com/develop/ui/compose/components/menu) and [checkbox states](https://developer.android.com/develop/ui/compose/components/checkbox). The W3C [checkbox](https://www.w3.org/WAI/ARIA/apg/patterns/checkbox/) and [radio group](https://www.w3.org/WAI/ARIA/apg/patterns/radio/) patterns cover keyboard and assistive behavior. The numerical limits here are OtoHari design decisions.
