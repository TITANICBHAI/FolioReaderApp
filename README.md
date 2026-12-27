# Folio Reader

An Android reader for PDF, PowerPoint, Word, text and picture files, with a set of
tools for working with PDFs and pictures. It needs Android 10 or later and asks for
no permissions.

## Reading

- PDF, with search, contents, page thumbnails, text selection, links, read aloud
  and printing
- PowerPoint: `.pptx`, `.ppsx`, `.potx` and the older `.ppt`
- Word: `.docx` (the older `.doc` is not supported)
- Plain text and pictures
- Portrait or landscape for each file, whatever the phone's auto-rotate setting

PowerPoint and Word files are drawn by the app's own readers, so their layout can
differ from Microsoft Office. Charts, SmartArt and some picture formats are not
drawn.

## Tools

- Change a PDF: merge, organize pages (including adding pages from another PDF, a
  picture or a blank page), split, page numbers, watermark, and taking off the
  numbers, watermarks or signatures that Folio added
- Compress PDF, PowerPoint and Word files, by strength or to a size you type. The
  expected size is shown before saving
- Sign, add a password, remove a password (when you know it)
- Convert in both directions: PDF and Word, PDF and PowerPoint, PDF and pictures,
  PDF and text. Each pair is one screen: what you have on the left, what you get
  on the right with its expected size, and a button between them that turns it
  round. Pictures for a PDF can be taken with the camera app. The pictures stored
  inside a PDF can be saved out of it
- Pictures: resize (exact pixels, percent or a file size) and save as JPG, PNG,
  WebP, GIF, BMP, TIFF or ICO, plus HEIC and AVIF on phones that can write them

PDF to Word and PDF to PowerPoint give a choice. "Looks the same" puts each page
in as a picture, which cannot be edited. "Editable" keeps the text only: the
layout shifts, pictures and drawings are left out, and a page without text goes
in as a picture.

Files stay on the phone. Results are saved in `Downloads/Folio`.

## Building

Needs JDK 17, Android SDK 36, NDK 29.0.14206865 and CMake 3.31.5. The first build
downloads the PDFium libraries and checks them against pinned SHA-256 sums.

Debug builds need a `debug.keystore` in the project root:

```bash
keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
  -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Android Debug,O=Android,C=US"
./gradlew :app:assembleDebug
```

Tests:

```bash
./gradlew :app:testDebugUnitTest          # on this computer
./gradlew :app:connectedDebugAndroidTest  # on a phone or emulator
```

Release builds read `KEYSTORE_PATH` (default `my-upload-key.jks`),
`STORE_PASSWORD`, `KEY_ALIAS` (default `folioreader`) and `KEY_PASSWORD`. Do not
commit a keystore or passwords.

On GitHub, `build-debug.yml` builds debug APKs on pushes to `main`. A release takes
two workflows, both run by hand from the Actions tab:

1. **Build Release (APK + AAB)** (`build-release.yml`) builds the signed APKs and the
   AAB and keeps each as its own download. It publishes nothing.
2. **Publish Release** (`publish-release.yml`) takes the APKs from the newest successful
   build on the branch and publishes them as a GitHub Release tagged `v<versionName>`,
   with `release-notes/v<versionName>.md` as its text.

For the next version, raise `versionName` and `versionCode` in `app/build.gradle.kts` and
write its notes. The build needs the repository secrets `RELEASE_KEYSTORE_BASE64`,
`RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD`. Keep a backup
of the keystore.

## Layout

```text
app/src/main/cpp/     C bridge to PDFium
app/src/main/java/com/tbtechs/folioreader/
  engine/    PDFium calls
  pdfkit/    reading and writing PDF structure, used by the tools
  office/    PowerPoint and Word file readers
  doc/       one page-based view of every file type
  viewer/    page view: scrolling, zoom, selection
  reader/    the reading screen
  home/      recent files and settings
  tools/     the tools
```

`PLAN.md` lists what is built and what is planned.
