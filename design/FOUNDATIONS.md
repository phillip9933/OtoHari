# OtoHari foundations

[Design language](../DESIGN.md) · [Screen patterns](PATTERNS.md) · [Controls](CONTROLS.md) · [Try the themes](index.html)

## Color is a role

A theme supplies values. A component asks for a purpose. A screen chooses a component. A request to “make this lime” should resolve to a reason such as the primary action, current choice or active song. Never sample a color from a screenshot.

| Theme v1 key | Use | Dark / Light reference | Compose color scheme | SwiftUI ListeningColors |
| --- | --- | --- | --- | --- |
| `bg` | Continuous page background | `#090E0B` / `#F8F7F3` | background | canvas |
| `surface` | Grouped settings, sheets, mini-player | `#121913` / `#FFFEFA` | surface | surface |
| `raised` | Secondary controls or a raised layer | `#263128` / `#EAE9E4` | surfaceContainerHigh | raised |
| `text` | Names, body, neutral icons | `#F3F5EF` / `#1B1B19` | onSurface | text |
| `muted` | Artist credit, duration, supporting copy | `#BAC9B8` / `#585854` | onSurfaceVariant | muted |
| `accent` | Selection, active playback, primary emphasis | `#B8EF64` / `#252523` | primary | accent |
| `on-accent` | Text and icons on a solid accent | `#121A12` / `#FFFEFA` | onPrimary | onAccent |
| `line` | Decorative separators | `#4D604D` / `#D6D5CF` | outlineVariant | line |

Native phones use the neutral Light palette above. System resolves to Light or Dark. On Light use `actionFill` / `actionInk` in Compose and `action` / `onAction` in SwiftUI for bright fills. Android maps these to tertiary and onTertiary. The existing Android `lime` getter remains readable text or icon ink and can be charcoal, blue or brown. Base preset keys, TV colors and the eight theme v1 fields remain compatible. A custom or artwork palette supplies its own accent pair for actions.

### Signature lime on Light

| Role | Value | Where it goes |
| --- | --- | --- |
| Action fill | `#B8EF64` | Lead button and selected dock tab |
| Action content | `#191917` | Icon and label inside the lime fill |
| Action edge | None | Keep the lime face clean in idle, pressed and hover states |
| Accent | `#252523` | Links, highlighted icons, focus and playing markers on pale surfaces |

Use this combination for the built-in Light theme and System when it resolves to Light. Use charcoal on warm white for text, links, icons and focus. Keep secondary controls neutral. Lime is a fill only. A lime patch alone is hard to distinguish from pale paper. Keep a visible verb or recognizable glyph on actions and a short charcoal indicator on the selected tab. Use thumb position or a check for selected inputs. The logo retains its own brand artwork. Other themes keep their own action colors.

### Recipes

- **Primary.** Use the action fill and matching foreground together. The Light recipe above has no permanent stroke. For Svelte map `--dn-action` and `--dn-action-content` together and give `--dn-action-edge` the fill color or make it transparent. In native UI expose separate action and link colors. Use the theme accent pair when no action override is defined.
- **Secondary.** Use text on raised or a plain labeled action. When raised equals surface, use the platform tonal treatment. Give text-only actions a verb, spacing and feedback. A fact has none of these behaviors.
- **Selection.** Show a check, a changed glyph, a marker or a selected container plus an accessible state. Use a leading marker and playback symbol for the playing song. Reserve focus for where the next input will land.
- **Focus and boundaries.** Use `--dn-focus` and `--dn-edge` on the web, and native focus and control outlines elsewhere. A divider can be subtle. If someone needs a boundary to identify a control, use a stronger edge. Provide a contrasting gap around filled actions.
- **Status.** Information uses neutral text and an info glyph when needed. Success gets a check and a result. Warning gets a caution symbol and consequence. Failure gets a reason and recovery. Use the corresponding semantic foreground/background pair from the host or the web `--color-{info,success,warning,error}` and `-content` tokens. No new theme JSON fields. Reserve destructive styling for the final risky command.
- **Art.** Artwork colors may replace the entire resolved palette within the chosen scope. Keep the action and foreground paired. Art and textured decks may be expressive. Place labels and buttons on a tested scrim or opaque backing. Switch to a solid surface for reduced transparency or insufficient contrast. Verify transitions, loading and missing art too.

Use **4.5:1 or better** for all text in these components, including muted text and labels on fills. Use **3:1 or better** for meaningful non-text controls, indicators and focus against adjacent colors. Measure the final composite. The numeric check uses sRGB relative luminance for opaque values. A theme file passing schema validation is insufficient evidence for glass or artwork. For low contrast, keep the draft editable, identify the failing pair and offer a readable fallback before applying. Preserve an escape to the default theme.

These are OtoHari targets informed by [WCAG 2.2 contrast](https://www.w3.org/TR/WCAG22/#contrast-minimum), [non-text contrast](https://www.w3.org/TR/WCAG22/#non-text-contrast) and [use of color](https://www.w3.org/TR/WCAG22/#use-of-color). Our text target also covers large titles.

### Source map

[DN themes](../frontend/src/theme.css) → [Vite import](../mobile/vite.config.ts) → [mobile resolver and presets](../mobile/src/lib/appearance/theme.ts) → [app styles](../mobile/src/app.css). System follows Dark or Light. Midnight, Studio, Paper, Ocean and Dusk keep the same roles. The [preview data](palettes.js) uses the resolver and the Light target in [the design check](../mobile/scripts/check-design.mjs). The check compares all ten Light roles to the Android and iOS phonePalette declarations separately from the five shared preset values. System follows Light in light mode. Existing theme keys, custom colors and TV presets stay compatible.

On Android, start with `DeviceTheme.kt` and `ThemeDraft.kt` in the core module, then `ThemeSettings.kt` in listening. On Apple platforms use the matching Swift files in OtoHariCore and OtoHariListening. Keep theme v1 round trips intact, including optional roles and profile overrides. A theme changes color, spacing, typeface and corners. A player layout changes control positions within a device variant. Neither changes what a command does.

## Brand

Spell **OtoHari** exactly. The OH monogram has a needle cutout and record grooves. Preserve that negative space and all outlined lettering.

| Asset | Where it belongs | Treatment |
| --- | --- | --- |
| [OH symbol](../mobile/src/assets/otohari-symbol.svg) | Root header and compact product identity | Fit 54 × 34 by default, minimum width 40. Native `oh_symbol` may follow accent. Web uses brand ink. |
| [Lime horizontal logo](../mobile/brand/otohari-horizontal-lime.svg) | Dark welcome, About and documentation surfaces | Original `#C8FB6C`. This is brand artwork, distinct from the Dark theme accent. |
| [Black horizontal logo](../mobile/brand/otohari-horizontal-black.svg) | Light welcome, About and documentation surfaces | Original `#000000`. Match the lime version's proportions. |
| App icon | Launcher, store and system surfaces | Use each platform's packaged icon and mask. Keep the launcher tile out of the toolbar. |

Use horizontal artwork at 160–260 logical units wide where space allows. Below 144 use the symbol and accessible product name. Scale the full viewBox proportionally. Leave at least a quarter of the displayed height clear on every side. Check at least 3:1 against the backing. If neither treatment reads well, give it a solid backing.

One identity per surface. Let the album or artist own detail pages. No gradients on the mark, recreation in a font, rotation, stretching, added outlines, album watermarks or recolored wordmarks. Keep [the lettering license](../mobile/brand/adwaita-sans-OFL.txt) with the assets. Label a standalone mark “OtoHari” once. Hide decorative duplicates from assistive technology. Logo art has no button face or invisible action.

The asset sizes and clear space are product rules. Apple's [branding guidance](https://developer.apple.com/design/human-interface-guidelines/branding) informs the restrained placement.

## Type and spacing

Use platform text styles, Dynamic Type and Android sp. Web uses Inter with script-appropriate system fallbacks. Honor the selected typeface. The measurements below are starting sizes at normal scale in sp, pt or CSS px. Grow the row with the text.

| Role | Size / line height | Weight | Example |
| --- | --- | --- | --- |
| Page title | 32 / 38 | Bold | Library |
| Object title | 24 / 30 | Bold | Signals |
| Section | 18 / 24 | Semibold | Recently played |
| Row and body | 16 / 22 | Medium for names, regular for prose | Northbound |
| Button | 15 / 20 | Semibold | Add to playlist |
| Metadata | 13 / 18 | Regular, tabular digits for changing values | 3:23 |
| Dock caption | 11–12 / 16 | Medium | Search |

Keep text in sentence case. Preserve artist capitalization. Let a long title wrap before truncating a credit. In dense rows, expose the complete name to assistive technology and in detail. Allow two-line labels, stacked actions and taller rows before reducing sizes. Test Japanese, long German labels and right-to-left layout. Mirror directional navigation with the reading direction. Keep the familiar transport sequence.

- **4** between title and credit, **8** between controls, **12** between artwork and text, **16** outer phone gutter, **24** between sections, **32** before a new major region. Use start/end alignment. Apply theme spacing (8–24, default 16) to the gutter and related padding.
- **12** default corner radius on surfaces and covers, **6** for Paper. Respect 0–24 in custom themes. Use circles for standalone icon actions, pills for a lead media action or removable filter, a restrained rounded rectangle for forms. Keep rows within a group flat.
- Use the existing 20–24 unit outline glyph family. Match weight and optical size. Avoid combining drawings from different sets in one row. Filled heart means saved favorite, check means chosen or completed, downward arrow means download, ⋮ means more for this object.
- Aim for **48 × 48 dp** on Android, **44 × 44 pt** on iOS and **44 × 44 CSS px** on touch web. The drawing can be smaller. Keep hit areas disjoint. See [Android touch targets](https://developer.android.com/develop/ui/compose/accessibility/api-defaults), [Apple accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility) and [type styles](https://developer.apple.com/design/human-interface-guidelines/typography).

## Motion and input

Use native navigation transitions. For custom transitions, aim for 120 ms press feedback, 180 ms inline expansion and 240 ms sheet travel. Keep responses interruptible. Respect Reduce Motion with an instant update or brief fade. Pause decorative spinning, bounce and parallax. Keep actual progress legible. Haptics supplement visible feedback and follow system preferences.

Keyboard focus follows reading order. Keep an obvious ring and room for it. On TV use a distinct focus border, group related controls and restore focus to the same tile after returning. A selected tab or playing track keeps its own indicator when focus moves away. See [Android TV focus guidance](https://developer.android.com/design/ui/tv/guides/styles/focus-system).
