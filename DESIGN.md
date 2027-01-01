---
version: alpha
name: Inkleaf
description: A quiet Android reading space where local files and online comic sources share one reader.
colors:
  soft-charcoal-ink: "#2B2B2E"
  rouge-seed: "#9D2933"
  azurite-seed: "#1685A9"
  amber-seed: "#CA6924"
  reader-black: "#000000"
  reader-white: "#FFFFFF"
  ocr-signal-cyan: "#00E5FF"
  ocr-signal-glow: "#00B0FF"
typography:
  body-large:
    fontFamily: "Roboto, Android system sans-serif"
    fontSize: "16px"
    fontWeight: 400
    lineHeight: "24px"
    letterSpacing: "0.5px"
rounded:
  thumbnail: "4px"
  content: "8px"
  overlay: "12px"
  panel: "24px"
  dock: "28px"
  full: "9999px"
spacing:
  micro: "4px"
  compact: "8px"
  content: "12px"
  standard: "16px"
  section: "24px"
  spacious: "32px"
components:
  comic-card:
    rounded: "{rounded.content}"
    padding: "0px"
  reader-overlay:
    backgroundColor: "{colors.reader-black}"
    textColor: "{colors.reader-white}"
    rounded: "{rounded.overlay}"
    padding: "4px 12px"
  reader-dock:
    backgroundColor: "{colors.reader-black}"
    textColor: "{colors.reader-white}"
    rounded: "{rounded.dock}"
    height: "60px"
    padding: "4px 6px"
  reader-panel:
    rounded: "{rounded.panel}"
    padding: "6px 12px"
  bottom-navigation-item:
    height: "48px"
    rounded: "{rounded.full}"
  bottom-navigation-indicator:
    width: "56px"
    height: "32px"
    rounded: "{rounded.full}"
  color-seed-swatch:
    width: "44px"
    height: "44px"
    rounded: "{rounded.full}"
---

# Design System: Inkleaf

## Overview

**Creative North Star: "Ink in Motion"**

Inkleaf is quiet until the reader acts. Page turns, gestures and selection reveal what changed
and where it went. The comic carries the visual personality. Material 3 Expressive supplies the
shapes, motion and familiar Android controls.

### The three surfaces

Choose by task. Website favorites belong to the Study even when reached through account settings.

| Surface | First thing to see | Examples |
| --- | --- | --- |
| **Stage** (舞台) | The page and reading position. Keep the canvas independent of app theme. | Local and online reading, preview, favorite-page viewer, dock and panels. |
| **Study** (书房) | Which book or page to open. Lead with images on flat, themed surfaces. | Shelf, library, album editor, history, saved pages, discovery, details, website favorites. |
| **Workbench** (工作台) | The current value, effect and recovery path. Allow denser themed rows. | Theme, sources, accounts, plugins, storage, diagnostics, updates. |

### How to decide

Check [priorities](PRODUCT.md#product-principles) and [related states](UI-MAP.md).
Keep measurements in tokens and code.

- **Required:** preserve position, legibility, touch access, Back and the meaning of actions.
  Respect surface color boundaries, shared reading behavior and explicit prohibitions.
- **Default:** compare equivalent components at the same width, text scale, theme and state.
- **Exception:** state why and where it applies. A denser discovery grid still puts titles first.

### References and open preferences

For bulk actions, follow the website favorites import: name the folder, scope, duplicates and
what stays untouched. Avoid “确定操作？” and labels styled as buttons with no action.

**Pending owner feedback:** longer titles versus more visible covers; panel contrast against
the page. Vary one element at a time. Record the choice, reason and scope before generalizing.

**Key Characteristics:**

- One reading Stage, black by default, shared across sources.
- Dynamic Material color, flat resting surfaces and a compact spacing rhythm.
- Expressive shape and motion tied to actions. Adjustments close to their effect.

## Colors

**The Seed Rule.** Generate Material roles from a seed or Android wallpaper. Soft Charcoal Ink
uses the Neutral palette to avoid a purple cast. Rouge, Azurite and Amber are optional seeds.

- **Study and Workbench:** use `MaterialTheme.colorScheme` for surfaces, outlines and content.
  Color swatches show the actual value being selected.
- **Stage:** default to Reader Black. Use the active palette's dark scheme for attached panels,
  including when the shelf is light. Keep each panel's text and surface in the same scheme.
  Respect dark gray or beige when chosen, including after an
  app theme change. Keep the favorite-page viewer black. Use Reader White on black controls and
  dark text on light backgrounds. Give the page counter a contrasting backing over mixed artwork.

**The Comic Owns the Stage Rule.** Limit accent color to selection, progress and actionable state.
Check it against the dock, slider and thumbnails. A mark on artwork needs a fixed high-contrast
signal while its tool is active. OCR Signal Cyan and its glow are reserved for the archived tool.

## Typography

Use Android system sans-serif and Material roles, with a custom `bodyLarge`. Use natural Chinese.

| Role | Use |
| --- | --- |
| Display / headline | Exceptional empty or error states; headline for prominent counts. |
| Title | App bars, panels, dialogs and book titles, including file names. |
| Body | Instructions, descriptions and supporting explanations. |
| Label | Actions, authors, tags, counts, page numbers, source names and status. |

**The Metadata Stays Small Rule.** Keep the title identifiable before showing extra metadata.
Never enlarge secondary text or add a display font to compete with artwork.

## Layout

- Use the shared spacing scale: tight for labels and controls, moderate for grids, standard for
  screens and sheets. Reserve generous space for sparse states.
- Align covers, titles and actions. Keep image bounds stable during loading and failure. Let text
  wrap before shrinking a touch target. Preserve the reader's place when a grid reflows.
- Check the last item, lowest action and messages with system bars, keyboard or reader panels open.

## Elevation & Depth

Separate groups with tone, spacing, outlines or dividers. Resting rows and cards stay flat.
Reserve visible elevation for menus, dialogs, sheets and floating controls. Reader panels sit
above the page and below the dock, which has the strongest separation.

## Shapes

Use the radius scale from the artwork outwards: thumbnail, content container, overlay, panel,
then dock. A pill follows its own geometry. Match equivalent controls across sources and formats.

## Components

**The Adjust Where You See It Rule.** Put reading behavior in the reader, grid density beside the
grid and app-wide concerns in settings. Keep first use comfortable with defaults. Reveal detailed
controls on request and return attention to the comic when finished.

### Comic entries

Lead with cover, then title, then metadata. On the shelf, allow two lines for local and online
titles before truncation. Keep the cover frame and selected crop through loading and failure.
Give shelf and discovery independent layouts for
recognition and scanning. Name the source in text. Show availability when it affects opening.
Highlight selected reader thumbnails with a fine outline and slight enlargement.

### Actions and fields

- **Buttons:** reserve filled for the clearest next action. Use outlined or text for secondary
  actions. Keep Material pressed, focused and disabled states.
- **Choices:** use filter chips for sources and filters, segmented controls for mutually exclusive
  choices. When labels and selection marks no longer fit, use single-choice rows. Pair color with
  a selection mark. Present read-only status and tags as information.
- **Fields:** use filled for names, outlined for exact values such as color codes and limits.
  Match the keyboard action to the task. Explain errors in text beside the field.

### Navigation

Keep compact bottom navigation low with a pill indicator inside a larger touch area. Use
transparent top bars. Move to a rail or drawer for expanded layouts. Honor system and predictive
Back. Dismiss the active layer first. Use a neutral exit label when the caller varies.
Keep the search results in view on return. Request keyboard focus when entering search.
Let the theme preview own system bar icon contrast until the next destination takes over.

### Feedback and recovery

- **Empty:** distinguish first use, no matches and unavailable content. Point to an action that
  exists in this state, with its current label and location.
- **Working:** preserve usable content during refresh. Distinguish pagination from a full reload.
- **Failed:** show which item failed, retain edits, offer a useful retry and report partial success.
- **Changed:** offer undo for reversible removals. Before irreversible changes, identify the object,
  scope and what survives. Make a global action explicit in a filtered view. Scroll long dialog
  text independently of its actions. Keep navigation responsive while undo is available.
- **Saved:** distinguish a draft from the last successful write. If saving repeatedly fails on
  Back, offer to keep editing or explicitly discard only the unsaved changes.
- **Sources:** distinguish a package on disk from an active source. Open details from an installed
  row and put installation, update and retry on explicit buttons. Keep pagination retry by the
  last loaded item, and discard account-specific selections when the account changes.

### Reader Stage

- Apply the same direction, background and gestures across sources. Check light and dark pages.
- Collect tools in a near-opaque black floating dock inset from the edges. Omit chapter navigation
  for a single chapter. Distinguish the active tool, current page and bookmark state.
- Preview a slider position while dragging; jump on release. Orient the slider and thumbnail strip
  with the reading direction, let the first and last thumbnails center, and omit the slider for a
  single page. Honor reduced animation preferences.
- Show a page failure in place. Keep controls available. Reserve blocking errors for a lost session.

### App icon

Keep the white leaf, dark ink vein and short Rouge stem on Soft Charcoal Ink. Preserve the adaptive
safe zone, monochrome leaf silhouette with vein cut and stem, and separate splash layers.

## Do's and Don'ts

### Do:

- **Do** compare the same book across the shelf, discovery and reader.
- **Do** check that the effect of a choice remains clear after its panel closes.
- **Do** preserve the platform minimum touch target even for small icons and swatches.
- **Do** prefer standard Material 3 Expressive components and state behavior.

### Don't:

- **Don't** add house recommendations, promotions or persistent tools that compete with the comic.
- **Don't** replace a readable chapter with an error when only the next chapter failed.
- **Don't** use nested cards, decorative shadows, oversized radii, gradient text, glass effects,
  patterned backgrounds or motion for decoration.
- **Don't** copy iOS navigation, dialogs, switches or Back behavior into the Android interface.
