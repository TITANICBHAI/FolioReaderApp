# Folio Reader: plan and tracker

This file is the working plan for the `reader-overhaul` branch. The requests below are the owner's
words from the chat, refined into things that can be built and checked. Choices that were mine to
make are marked **(my call)** so they are easy to change.

## Ground rules

- **Small.** The arm64 release APK is 9.2 MB today (the old app was 121.7 MB). CI fails the build if it
  passes **12 MB** **(my call)**. No new third party libraries: everything uses Android, the bundled
  PDFium engine and a few hundred lines of our own code. Heavy data (preset shapes) is a 25 KB asset.
- **Fast.** Pages render on a background thread, tiles are cached, tools stream page by page and can be
  cancelled. Nothing in the Tools tab blocks the main thread.
- **Works, not for show.** A tool is finished only when a test on the emulator (CI) shows the real
  effect: a compressed file is smaller and still opens, a protected file asks for the password, a
  signed page has ink on it, a page number is in the text of the right page. Where a tool cannot help
  (a scanned PDF has no text to extract) it says so instead of producing an empty file.
- **Safe with people's files.** Originals are never changed. Results go to `Downloads/Folio` under a
  new name and never overwrite anything. Every tool shows progress, can be cancelled and ends with
  Open and Share.
- **Honest.** Nothing claims more than it does (a drawn signature is a visible signature, not a
  certificate; no password cracking).

## Reading

| Item | State |
| --- | --- |
| PDF reading engine, search, contents, thumbnails, text selection, read aloud, printing | built, CI green |
| Images and plain text | built, CI green |
| PowerPoint (.pptx/.ppsx/.potx) | built |
| Old PowerPoint (.ppt) | built |
| Word (.docx) | built |
| **Screen orientation: Auto, Portrait or Landscape, whatever the phone's auto-rotate setting** | built, tested on emulator |

**Orientation.** The reader menu gets "Screen orientation": Auto (follows the phone), Portrait, Landscape.
Portrait and Landscape stay put even when auto-rotate is off, and still flip to the opposite side when
the phone is turned over. The choice is remembered per file; Settings has the default for files you
have not chosen for. Slides suggest Landscape the first time. On tablets Android ignores orientation
locks for apps, so the control is hidden there **(my call)**.

## Tools

Grouped on the Tools tab. Every tool takes one or several files from the file picker (or from "Open
with / Share to Folio") and writes new files.

### Create
- **Pictures to PDF** (built): page size, margin, quality. *Adds:* take photos with the camera app
  (no camera permission needed) and "Enhance": original, grey, or black and white for documents.
- **Text to PDF**: type or paste text, or pick a text file. Page size, font (sans, serif, mono), size,
  margins. Real, searchable text in any script the phone can show.
- **Office to PDF**: PowerPoint, Word, text and pictures, drawn by the same code that reads them, so
  the PDF looks like what you saw. Text stays text. Photos inside are recompressed so the PDF is not huge.

### Convert
- **PDF to pictures**: pages chosen (all, range, picked), JPG or PNG, resolution 72 / 150 / 300 dpi,
  JPG quality. One folder per PDF, with progress.
- **PDF to text**: .txt, pages chosen, optional page separators. A scanned PDF with no text layer is
  reported as such (no OCR, to keep the app small **(my call)**).
- **Image converter**: writes JPG, PNG, WebP, GIF, BMP, TIFF and ICO, and HEIC and AVIF where the
  phone can. Batch. Quality for the lossy kinds. Transparent pictures turn white when saved as JPG. Camera rotation is applied, location data is
  not copied.

### Optimize
- **Compress PDF**: presets Light, Balanced, Strong plus Custom (picture quality 10-95 and highest
  resolution 72-300 dpi). Pictures inside are downsampled and recompressed; text and links stay.
  "Flatten pages" (for scans) trades text for the smallest size. Shows size before and after, never
  writes a file that is not smaller (it says "already compact" instead), and reopens the result to check it.
- **Compress PowerPoint / Word**: same presets; pictures inside the file are recompressed and the file
  is repacked.
- **PDF to Word / PowerPoint**: "Looks the same" (pages as pictures) or "Editable" (text only).
- **Screen layout for conversions**: one card and one screen per pair. Source on the left (first
  page, pages, size), result on the right (estimated size), a swap button between; options full width
  below. The result shows the first page only where it looks the same, otherwise an icon. Each
  direction keeps its own file until you leave. Compressors and the picture converter use the same
  top without the swap button.
- **Take off additions**: removes page numbers, watermarks and signatures that Folio added.
- **Compress / resize pictures**: three ways to set the result: quality, **target size** (a range such
  as 20-50 KB, as many forms ask), or pixels / percent. Making a picture bigger is included (it
  enlarges smoothly and can raise the file to a minimum size **(my call: padding is a harmless comment block)**).

### Organize
- **Merge** and **Organize pages** (built). *Adds* **Split**: by ranges, every N pages, or one file per page.

### Protect and sign
- **Protect**: open password (AES-256) and optional limits on printing and copying. Older readers (Acrobat 8 and earlier) cannot open AES-256 files **(my call)**.
- **Unlock**: removes the password and limits from a file you can open. It needs the password; it does
  not guess passwords.
- **Sign**: draw (finger or stylus) or type a signature, keep it for next time, place and resize it on any
  page, optionally add the date. Saved as vector ink.
- **Page numbers**: six positions, formats "1", "Page 1", "1 of N", "Page 1 of N", start number, page
  range, size and colour, skip the first page.
- **Watermark**: text, diagonal or horizontal, opacity, pages.

## Order of work

1. PowerPoint reader (.pptx), then legacy .ppt, then Word (.docx)
2. Orientation control in the reader
3. Document to PDF engine and the PDF optimizer (needed by Office to PDF and Compress)
4. Create and Convert tools
5. Compress tools
6. Image tools
7. Page numbers, watermark, split
8. Protect, Unlock, Sign
9. UI tests that tap through every tool; README and privacy page

## Out of scope (for now)

PDF editing beyond the tools above, form filling, OCR, certificate based signatures, cloud storage,
accounts, ads or analytics. These would add size or need permissions the app deliberately does not ask for.
