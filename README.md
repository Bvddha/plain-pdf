# Plain PDF

A fast, simple PDF viewer and editor for Android, made for the Galaxy Z Fold.
No ads, no accounts, no tracking. The app has **no internet permission at all**.

## What it does

- **Opens instantly.** No splash screen. It uses Android's built-in PDF engine, and the
  first page shows as soon as it's rendered. Folding or unfolding the phone doesn't reload
  the file.
- **Can be your default PDF app.** It registers for "Open with" on PDFs. You can also
  share a PDF to it.
- **Edit:** pen, highlighter, text, and eraser, with undo/redo. You can also rotate or
  delete pages (⋮ menu).
- **Save** overwrites the original file. **Save a copy** writes a new one. You're asked
  before closing with unsaved edits.
- Pinch to zoom, with sharp re-rendering when zoomed in. Double-tap to zoom. A fast-scroll
  handle appears on long documents. Tap the page number to jump to a page. The app
  remembers where you left off in each file.
- Opens password-protected PDFs (on Android 15+).

## Install on the phone

1. Copy `PlainPDF.apk` to the phone and tap it. Allow "Install unknown apps" for the app
   you opened it from when asked.
2. Open **Plain PDF** once. The home screen shows which app currently opens your PDFs,
   and how to switch.

## Make it the default PDF app

- **If another app already opens PDFs:** go to Settings → Apps → *that app* →
  **Set as default** → **Clear defaults**.
- Then open any PDF in **My Files**, choose **Plain PDF**, and tap **Always**.

## Editing tips

- Tap **Edit**. One finger draws; two fingers scroll and zoom.
- Tap the selected tool again, or the color dot, to change its color and size.
- **Text tool:** tap the page to add text. Drag a text box to move it, or tap it to
  change or delete it.
- **Eraser:** rub over anything you added. Anything already in the PDF is left alone.

Edits are written into the page content when you save, so every PDF app shows them.
Until you save, the original file isn't touched.

If the app that handed you the file only allows reading it (some email and chat apps),
**Save** offers to save a copy instead. Files opened through Plain PDF's own
**Open a PDF** button can always be saved in place.

## Build

Requires JDK 17+ and the Android SDK (platform 36).

```sh
./gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest      # unit + Robolectric tests; outputs in app/build/test-out
```

Release builds are signed with the key described in `keystore.properties`. That file and
the keystore are not committed. Without it, release builds use the debug key. Android
only installs an update over an existing install if it's signed with the same key.

## Code map

| File | Role |
| --- | --- |
| `ViewerActivity` | The viewer/editor screen, saving, menus |
| `PdfView` | Page layout, scrolling, zoom, drawing tools, page rendering requests |
| `RenderWorker` | Runs Android's `PdfRenderer` on one background thread |
| `Session` | One open document; survives screen changes; saving/sharing |
| `Doc` | Annotations, page rotations/deletions, undo/redo |
| `PdfExporter` | Writes edits into the PDF with PdfBox (only loaded when saving) |
| `HomeActivity` | Launcher screen: open, recent files, default-app help |
