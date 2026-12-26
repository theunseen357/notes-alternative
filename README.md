# Notes Alternative

A high-performance, zero-latency native Android handwriting & PDF annotation notebook built specifically for **Onyx Boox** E-Ink tablets (tuned for **Boox Go 10.3** 300 PPI Carta 1200 and **LAMY AL-star EMR** styluses).

---

## Features

### Zero-Latency E-Ink Writing & Stylus Engine
- **Hardware-Accelerated Onyx RawDrawing (`onyxsdk-pen`)**: True zero-latency ink directly on the E-Ink display controller with crisp monochrome **Paper Editorial** styling.
- **5 Pen Engines & Customizable Side Rail Slots**: Fountain Pen (pressure-sensitive), Brush Pen, Ballpoint Pen, Pencil / Charcoal (with **hardware stylus tilt shading**), and translucent Highlighter / Marker (configurable darkness level + solid or dashed strokes).
- **Drag-and-Drop Pen Dock**: Add multiple presets of the same pen type with independent colors, widths (`0.05 mm` fine increments), and dashed/solid styles, and reorder or remove them directly from the Side Rail.
- **Full-Bleed ISO A4 Canvas + Sleek Side Rail**: Exact ISO 216 A4 canvas (`1754×2480` on Boox Go 10.3) with a physical-width dockable Side Rail (Left or Right), **Zen Fullscreen** mode, **Palm Lock**, and tilted-stylus tap compensation on top-edge rail controls.
- **Stylus Side Button & Gesture Support**: Side-button hold-to-erase, configurable **side-button double-click** (Undo, Redo, Toggle Lasso, or Toggle Eraser), **Scribble-to-Erase**, and smooth **2-finger Pinch-to-Zoom & Pan** with crisp post-zoom E-Ink refresh.

### Engineering & Auto-Shape Studio
- **Hold-to-Snap Auto-Shape**: Draw and hold to snap clean Lines, Arrows (open V-head engineering style), Rectangles/Squares (with independent width/height resizing), Circles/Ovals (with dashed horizontal + vertical center crosshair guides), and Triangles — remaining immediately selectable in Lasso after lift-off.
- **Optional Snap-to-Grid**: Toggleable grid alignment for crisp diagrams, axes, and circuits.
- **Page Templates & Custom User Templates**: Built-in Blank, Ruled, Small/Medium/Large Grid, Dot Grid, Cornell Notes, plus **Custom Template Importer** (single-page **Vector PDF** templates and image templates, preserved in `.notesalt` archives and deduplicated in vector PDF exports), plus one-tap **Apply Template to Entire Notebook**.

### Unified Hardware-Speed Lasso & Layout Tools
- **3 Lasso Modes** (accessible via the compact Lasso Quick Popover on tapping the active Lasso button):
  - **Freehand Loop** (0 ms hardware dashed loop)
  - **Box Select** (live dashed rectangle selection for paragraphs, tables, and diagrams)
  - **Insert / Push Space** (drag vertically anywhere on the page to open new room or collapse empty gaps, shifting all strokes and unlocked images below the line with live millimeter readout)
- **Quick Page Selection**: One-tap **Select All on Page**, **Select Ink Only**, **Select Images Only**, and **Paste Clipboard**.
- **Rich Selection Actions**: Smooth floating Move, Proportional 4-Corner Resize, Free Rotation (with 0°/90°/180° snapping), Horizontal & Vertical Flip, Recolor / Restyle Strokes, Duplicate, Cross-Page & Cross-Notebook Copy/Cut/Paste, **Mark as Handwritten Outline Heading**, Image Crop, and **Lock / Unlock Background Images** so diagrams cannot be accidentally moved.

### PDF Annotation, Split Screen & Boox `.note` Import
- **True Vector PDF Viewing & Zoom**: Sharp vector viewport rendering up to 4× zoom on 300 PPI E-Ink, PDF Table of Contents (`/Outlines`) import, and **Vector PDF Merge** (merging PDFs without JPEG rasterization).
- **50/50 Split Screen & Snipping Tool**: Open two notebooks or a lecture PDF + scratchpad side-by-side/top-bottom, **PDF Snip** diagrams directly into your notes, and quickly jump between recently opened notebooks in parallel.
- **Paged & Continuous Vertical Scroll Modes** per notebook.
- **Study Tape (Active Recall)**: Draw reusable opaque occlusion strips over answers/formulas and tap to reveal/hide individually or across the whole page.
- **Onyx Boox `.note` Importer**: Streaming memory-safe parser for large (150+ page / 60+ MB) Boox `.note` backups with folder-tree recreation (root or current folder).

### Offline Handwriting Search & Visual Page Navigation
- **100% Offline Handwriting Search (Hebrew + English)**: Powered by on-device **Google ML Kit Digital Ink Recognition** reading raw vector strokes directly, with a persistent SQLite per-page OCR cache, Top-4 candidate matching, and 1-character fuzzy tolerance.
- **Unified Full-Text PDF & Notebook Search**: Searches handwritten notes, English & Hebrew PDFs (both logical and visual-reversed RTL order), user page titles, and handwritten Lasso headings — displaying results in a **large 2-column visual page preview grid** with crisp monochrome highlight boxes directly over each match location.
- **Full-Screen Page Overview**: Live 2/3/4-column thumbnail grid with long-press drag-and-drop page reordering, multi-select batch Duplicate/Delete, Starred Bookmarks, and hierarchical Outline (PDF TOC + Page Titles + Handwritten Ink Headings).

### Persistent History, Organization, Export & Cloud Sync
- **Per-Notebook Persistent Undo / Redo History**: Compact content-addressed delta + GZIP storage (`UHS1`) keeping independent Undo/Redo history per notebook across page switches, notebook switches, split screen, and app restarts.
- **Nested Folders & Bulk Library Management**: Unlimited nested folder trees, grid/compact/list library views, 30-day Trash bin, and multi-select bulk Move, Merge, Delete, and Export (for both notebooks and folders).
- **True Vector PDF Export & Local QR Share**: Select specific pages or ranges via a visual 3-column page picker, embed clickable PDF `/Outlines` bookmarks, preview estimated file size across quality presets, mirror exports into matching folder hierarchies, or share instantly over local Wi-Fi via an on-screen QR code.
- **Google Drive Cloud Sync**: Zero-dependency OAuth 2.0 + PKCE sync mirroring your exact nested folder tree (`.notesalt` editable backups + crisp Vector PDFs) with incremental fingerprint diffing and full folder-tree restore.
- **In-App GitHub Updater**: Check for new releases directly from Settings.
