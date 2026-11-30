---
name: material-3
description: use when you build, change or judge an Android screen of this repository, or any Compose Material 3 interface, to read Material 3's own pages for every component and foundation the screen uses before writing or judging it.
metadata:
  version: "0.1"
---

# Material 3

Material 3's rules, measures and Expressive guidance live on m3.material.io, and nowhere else in full. This skill is the map of that site, with links and the site's own lead lines; the rules themselves are on the pages. Before you build or judge a screen, open the pages of each component it uses and of the foundations and styles it touches (layout, color, typography, shape, motion, states, accessibility), read them, and work from what they say.

## Opening a page

m3.material.io draws its pages with JavaScript. A plain fetch (WebFetch, curl) returns only the page's title and description: about 1,300 characters for Buttons Guidelines, which in a browser holds about 10,500. Open the page in a browser instead. With T3 Code's preview tools (load them with ToolSearch): `preview_open` the URL in a background tab, wait about two seconds, then read `document.querySelector('main').innerText` with `preview_evaluate`; a component's tabs (Overview, Specs, Guidelines, Accessibility) are separate URLs. Part of the guidance is in figures, which only a snapshot of the page shows. Close the tab when done.

The site's [sitemap](https://m3.material.io/sitemap.xml) lists every page, with one wrong entry: it gives `/foundations/usability/applying-m3-expressive`, which answers 404, while the site's own tab goes to `/foundations/usability/applying-m-3-expressive`.

## m3.material.io

Read on 30 November 2026 from the site's navigation drawer, in its order. A bold name is a group of the drawer; a quoted line is the page's own lead.

- [Get started](https://m3.material.io/get-started) and [Develop](https://m3.material.io/develop), with [Compose](https://m3.material.io/develop/android/jetpack-compose): the site's entry points for building.
- [Foundations](https://m3.material.io/foundations): "Foundations inform the basis of any great user interface, from accessibility standards to essential patterns for layout and interaction." 72 pages: accessibility, building for all, content design, customizing Material, devices (desktop, watches, XR), design tokens, interaction, layout, usability with Applying M3 Expressive, Material A-Z. Tree: [references/foundations.md](references/foundations.md).
- [Styles](https://m3.material.io/styles): "Styles are the visual aspects of a UI that give it a distinct look and feel." 38 pages: color, elevation, icons, motion, shape, spacing, typography. Tree: [references/styles.md](references/styles.md).
- [Components](https://m3.material.io/components): "Discover over 30 Material Design UI components and their functions." 150 pages: 37 components with four pages each, plus All buttons. Tree: [references/components.md](references/components.md).

## Compose Material 3, developer.android.com

How the same components are written in Compose. These pages render without a browser, so a plain fetch reads them. Titles as the site writes them, in the order of its Material Components index.

- [Material Design 3 in Compose](https://developer.android.com/develop/ui/compose/designsystems/material3)
- [Migrate from Material 2 to Material 3 in Compose](https://developer.android.com/develop/ui/compose/designsystems/material2-material3)
- [Material Components](https://developer.android.com/develop/ui/compose/components)
  - [App bars](https://developer.android.com/develop/ui/compose/components/app-bars) · [Navigate from top app bar](https://developer.android.com/develop/ui/compose/components/app-bars-navigate) · [Create a dynamic top app bar](https://developer.android.com/develop/ui/compose/components/app-bars-dynamic)
  - [Badges](https://developer.android.com/develop/ui/compose/components/badges)
  - [Bottom sheets](https://developer.android.com/develop/ui/compose/components/bottom-sheets) · [Partial bottom sheet](https://developer.android.com/develop/ui/compose/components/bottom-sheets-partial)
  - [Button](https://developer.android.com/develop/ui/compose/components/button) · [Button groups](https://developer.android.com/develop/ui/compose/components/button-group) · [Floating action button](https://developer.android.com/develop/ui/compose/components/fab) · [Floating action button (FAB) menu](https://developer.android.com/develop/ui/compose/components/fab-menu) · [Icon buttons](https://developer.android.com/develop/ui/compose/components/icon-button) · [Segmented button](https://developer.android.com/develop/ui/compose/components/segmented-button) · [Split button](https://developer.android.com/develop/ui/compose/components/split-button)
  - [Card](https://developer.android.com/develop/ui/compose/components/card)
  - [Carousel](https://developer.android.com/develop/ui/compose/components/carousel)
  - [Checkbox](https://developer.android.com/develop/ui/compose/components/checkbox)
  - [Chip](https://developer.android.com/develop/ui/compose/components/chip)
  - [Date pickers](https://developer.android.com/develop/ui/compose/components/datepickers)
  - [Dialog](https://developer.android.com/develop/ui/compose/components/dialog)
  - [Divider](https://developer.android.com/develop/ui/compose/components/divider)
  - [Floating toolbar](https://developer.android.com/develop/ui/compose/components/floating-toolbar)
  - [Loading indicators](https://developer.android.com/develop/ui/compose/components/loading-indicator)
  - [Menus](https://developer.android.com/develop/ui/compose/components/menu)
  - [Navigation bar](https://developer.android.com/develop/ui/compose/components/navigation-bar) · [Navigation drawer](https://developer.android.com/develop/ui/compose/components/drawer) · [Navigation rail](https://developer.android.com/develop/ui/compose/components/navigation-rail)
  - [Progress indicators](https://developer.android.com/develop/ui/compose/components/progress)
  - [Pull to refresh](https://developer.android.com/develop/ui/compose/components/pull-to-refresh)
  - [Radio button](https://developer.android.com/develop/ui/compose/components/radio-button)
  - [Scaffold](https://developer.android.com/develop/ui/compose/components/scaffold)
  - [Search bar](https://developer.android.com/develop/ui/compose/components/search-bar)
  - [Slider](https://developer.android.com/develop/ui/compose/components/slider)
  - [Snackbar](https://developer.android.com/develop/ui/compose/components/snackbar)
  - [Switch](https://developer.android.com/develop/ui/compose/components/switch)
  - [Tabs](https://developer.android.com/develop/ui/compose/components/tabs)
  - [Time pickers](https://developer.android.com/develop/ui/compose/components/time-pickers) · [Dialogs for time pickers](https://developer.android.com/develop/ui/compose/components/time-pickers-dialogs)
  - [Tooltip](https://developer.android.com/develop/ui/compose/components/tooltip)
- [Configure text fields](https://developer.android.com/develop/ui/compose/text/user-input)
- [Icons](https://developer.android.com/develop/ui/compose/graphics/images/material)
- [Accessibility in Jetpack Compose](https://developer.android.com/develop/ui/compose/accessibility)
- [androidx.compose.material3](https://developer.android.com/reference/kotlin/androidx/compose/material3/package-summary), the API reference
- [Compose Material 3](https://developer.android.com/jetpack/androidx/releases/compose-material3), the release notes

Google's [android/skills](https://github.com/android/skills) repository holds agent skills for Android, Compose among them (`jetpack-compose/`): curated instructions, not a copy of these pages.

## Reference

- [references/foundations.md](references/foundations.md): use when a screen needs Material 3's foundations (accessibility, content design, devices, design tokens, interaction, layout, usability and M3 Expressive), to find each page of m3.material.io/foundations in the site's own order.
- [references/styles.md](references/styles.md): use when a screen needs Material 3's styles (color, elevation, icons, motion, shape, spacing, typography), to find each page of m3.material.io/styles in the site's own order.
- [references/components.md](references/components.md): use when a screen uses a Material 3 component, to find that component's Overview, Specs, Guidelines and Accessibility pages on m3.material.io/components in the site's own order.
