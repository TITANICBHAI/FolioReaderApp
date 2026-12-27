"""Opens the Word and PowerPoint files OfficeWritersTest wrote with other programs than Folio."""
import subprocess
import sys
import tempfile
from pathlib import Path

from docx import Document
from pptx import Presentation

folder = Path(sys.argv[1])

document = Document(folder / "text.docx")
words = [paragraph.text for paragraph in document.paragraphs]
assert len(document.sections) == 3, len(document.sections)
assert "Title" in words, words
assert any(line.endswith("and ends <here> & now.") for line in words), words
assert "Tea\t12.50" in words, words
assert len(document.inline_shapes) == 1, len(document.inline_shapes)

slides = list(Presentation(folder / "text.pptx").slides)
assert len(slides) == 2, len(slides)
texts = [shape.text_frame.text for shape in slides[0].shapes if shape.has_text_frame]
assert "Title" in texts and "12.50" in texts, texts

# LibreOffice lays the files out: each page of the source should still be one page.
for name, pages in (("text.docx", 3), ("text.pptx", 2)):
    out = tempfile.mkdtemp()
    subprocess.run(
        ["soffice", "--headless", "--convert-to", "pdf", "--outdir", out, str(folder / name)],
        check=True, timeout=300,
    )
    made = Path(out) / (Path(name).stem + ".pdf")
    count = subprocess.run(["qpdf", "--show-npages", str(made)], check=True, capture_output=True, text=True).stdout
    assert int(count) == pages, f"{name}: {count.strip()} pages instead of {pages}"
    print(f"{name}: opens, {pages} pages")
