#!/usr/bin/env python3
"""Regenerates the PDF files used by the instrumented tests. Needs reportlab and the DejaVu fonts.

usage: make_test_fixtures.py app/src/androidTest/assets
"""
import sys

from reportlab.lib.pagesizes import A4, landscape, letter
from reportlab.lib.pdfencrypt import StandardEncryption
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

out = sys.argv[1]
pdfmetrics.registerFont(TTFont("DejaVu", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"))


def pdf(name, **kwargs):
    # invariant=1 keeps the output identical from run to run.
    return canvas.Canvas(f"{out}/{name}", invariant=1, **kwargs)


# Three pages: portrait, rotated, landscape; an outline; an internal and a web link.
c = pdf("basic.pdf", pagesize=A4)
c.setTitle("Basic fixture")
c.setAuthor("Folio tests")
w, h = A4
c.setFont("Helvetica", 18)
c.bookmarkPage("p1")
c.addOutlineEntry("Chapter one", "p1", 0)
c.drawString(72, h - 72, "Hello Folio page 1. The efficient office fluently.")
c.setFont("DejaVu", 14)
c.drawString(72, h - 100, "Unicode: café — “quotes” – ﬁ ligature")
c.setFont("Helvetica", 14)
c.drawString(72, h - 130, "Visit www.example.org for more.")
c.drawString(72, h - 160, "Jump to page three")
c.linkRect("", "p3", (72, h - 164, 260, h - 146), relative=0)
c.drawString(72, h - 190, "Open the website")
c.linkURL("https://example.com/docs?q=1", (72, h - 194, 200, h - 176), relative=0)
c.showPage()
c.setPageRotation(90)
c.setFont("Helvetica", 18)
c.bookmarkPage("p2")
c.addOutlineEntry("Section 1.1", "p2", 1)
c.drawString(72, 72, "Rotated page 2")
c.showPage()
c.setPageRotation(0)
c.setPageSize(landscape(A4))
c.bookmarkPage("p3")
c.addOutlineEntry("Chapter two", "p3", 0)
c.setFont("Helvetica", 18)
c.drawString(72, 300, "Landscape page 3")
c.showPage()
c.save()

# User password "secret", printing and copying not allowed.
locked = StandardEncryption("secret", ownerPassword="owner", canPrint=0, canCopy=0, canModify=0, strength=128)
c = pdf("encrypted.pdf", pagesize=letter, encrypt=locked)
c.drawString(72, 700, "Top secret text")
c.showPage()
c.drawString(72, 700, "Second secret page")
c.save()

c = pdf("form.pdf", pagesize=letter)
c.drawString(72, 750, "A filled form")
form = c.acroForm
form.textfield(name="name", value="Filled Value 123", x=72, y=680, width=220, height=22)
form.checkbox(name="agree", checked=True, x=72, y=640, size=16)
c.showPage()
c.save()

# Many pages, for scrolling and searching.
c = pdf("long.pdf", pagesize=letter)
for i in range(300):
    c.setFont("Helvetica", 16)
    c.drawString(72, 700, f"Page number {i + 1}")
    c.setFont("Helvetica", 11)
    for line in range(30):
        c.drawString(72, 660 - line * 18, f"Line {line + 1} of page {i + 1}: the quick brown fox jumps over the lazy dog.")
    if i == 250:
        c.drawString(72, 100, "The needle is hidden here.")
    c.showPage()
c.save()
