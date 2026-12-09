# Workstation OS artwork

The Android deck uses the compact ASCII asset beside the workstation name. Tapping it opens a larger rendering made from its own glyph grid. The app bundles both as plain text.

Each mark starts with its project’s silhouette in `sources/`. The source manifest records the pinned vector and upstream artwork URLs. Attribution and license texts travel with the APK. [Manifest](sources.json) · [Bundled notices](../../android/app/src/main/assets/os-logos/NOTICE.txt)

## Regenerate the art

Use Python 3.12 and the pinned packages. Rendering runs offline with the included vectors and app font.

```sh
python -m pip install -r studio/os-logos/requirements.txt
python studio/os-logos/render.py
```

To iterate on individual marks, pass their asset identifiers. The optional proof sheet compares each source silhouette with its compact rendering, measured with the same typeface and cell proportions as the app.

```sh
python studio/os-logos/render.py fedora arch debian --preview os-proof.png
```

The renderer measures coverage and direction in actual Cascadia Mono glyphs. It tests three grid sizes, nine sub-cell translations and two ink levels for each version. It scores rasterized candidates against the silhouette at phone size. Compact marks fit within 32 columns and 16 lines. Detailed marks fit within 56 columns and 28 lines. A small stroke correction on fine-line emblems preserves thin whiskers, strokes and cutouts on the cover screen.

To add an OS, include a monochrome SVG with a transparent background, its provenance in the manifest, its applicable artwork terms in the bundled notices and its identifier in the Android catalog. Keep the artwork’s native proportions and inspect both the compact proof and enlarged glyphs on black.
