# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

Inkleaf is a personal, non-commercial Android comic reader built primarily for its developer.
Most visits start with a book in mind or the wish to find something to read. Organizing a library,
browsing a source and adjusting the app all serve that purpose.

## Product Purpose

Open a comic, read comfortably and find the same place again. Judge success by how naturally
someone can turn a page, zoom, change chapters, mark a page and resume after leaving. The same
reading habits should work across a local archive, a PDF series and an online chapter.

## Positioning

A quiet reading space with one reader for local and online comics. The defaults support a full
reading session. People who like taking a tool apart can adjust it in depth.

## Operating Context

- **Choose or resume.** Open a file from another app, pick from the shelf or local library, browse a
  source, or resume from history or a bookmark. The way in determines where Back should lead.
- **Read.** Inkleaf owns page and chapter navigation, zoom, reading marks and progress. Plugins
  supply content and declare source capabilities. A source can become unavailable mid-session.
- **Keep and organize.** A shelf entry represents a book. A bookmark points to a place. A page
  favorite keeps a particular image. A website favorite belongs to a source account. Make the
  consequences of adding, removing and syncing each of these clear.
- **Maintain access.** A linked file depends on continued access to the original. A saved copy has
  its own location and lifetime. Explain what survives a move, loss of permission or deletion at
  the point where the reader makes that choice.

See [UI-MAP.md](UI-MAP.md) for current paths and exceptions, and [CONTEXT.md](CONTEXT.md) for
reading terminology.

## Brand Personality

Quiet, focused and approachable. Let the interface recede behind the comic. Use the reader's words:
“从书架移除”, “取消书签” and “收藏到网站” describe different actions. When something fails, say
what remains usable and give the next step. Keep diagnostic details available on demand.

## Anti-references

Avoid house-curated rankings, editorial slots, promotional banners, achievement badges and other
claims on the reader's attention. A source may supply its own content feeds. Inkleaf presents
those feeds without adding a recommendation layer of its own.

## Product Principles

Use this working order when goals conflict. Revisit it if a concrete reading task calls for a tradeoff.

1. **Protect reading and the reader's work.** Preserve access, position and marks. Recover quietly
   where possible. Surface a failed save or a risk of loss even when reading can continue.
2. **Put the comic first.** Favor comfortable, predictable reading over the shortest path. An extra
   step to choose a chapter is worthwhile when opening at the wrong place would be disorienting.
3. **Keep the same reading habits across sources.** Expose a difference when availability, a
   permission or a real capability changes what the reader can do.
4. **Keep depth available on demand.** First use should work with the defaults. A deliberately
   opened panel can be dense; close it and the task should have the reader's attention again.
5. **Use familiar Android behavior.** Follow Material 3 Expressive and borrow proven interactions
   from other readers when they solve a specific task. See [DESIGN.md](DESIGN.md) for details.

## Accessibility & Inclusion

Accessibility is not currently a dedicated project goal. Preserve sensible Android baselines:
legible contrast, adequate touch targets, system text scaling, meaningful semantics for interactive
controls and compatibility with system animation preferences where practical.
