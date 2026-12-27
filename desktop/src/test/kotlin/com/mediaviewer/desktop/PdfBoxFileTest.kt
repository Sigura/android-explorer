package com.mediaviewer.desktop

import com.mediaviewer.data.pdf.PagePoint
import com.mediaviewer.data.pdf.PdfError
import com.mediaviewer.data.pdf.PdfLink
import com.mediaviewer.domain.PageSize
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File

class PdfBoxFileTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Page 1 (A4): "Hello world" at (100, 700) in PDF space, i.e. its baseline 142 pt from the top; a web link and a link to page 2. */
    private fun sample(password: String? = null): File {
        val f = File(tmp.root, if (password == null) "a.pdf" else "locked.pdf")
        PDDocument().use { doc ->
            val p1 = PDPage(PDRectangle.A4)
            val p2 = PDPage(PDRectangle.A4)
            doc.addPage(p1)
            doc.addPage(p2)
            PDPageContentStream(doc, p1).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 24f)
                cs.newLineAtOffset(100f, 700f)
                cs.showText("Hello world")
                cs.endText()
            }
            p1.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(100f, 500f, 100f, 20f)
                action = PDActionURI().apply { uri = "https://example.org/" }
            })
            p1.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(100f, 400f, 100f, 20f)
                action = PDActionGoTo().apply { destination = PDPageXYZDestination().apply { page = p2; top = 742 } }
            })
            if (password != null) doc.protect(StandardProtectionPolicy("owner", password, AccessPermission()).apply { encryptionKeyLength = 128 })
            doc.save(f)
        }
        return f
    }

    @Test
    fun pagesTextAndRendering() {
        PdfBoxFile.open(sample()).use { pdf ->
            assertEquals(2, pdf.pageCount)
            assertEquals(PageSize(595, 842), pdf.sizes[0])
            assertEquals("Hello world", pdf.text(0))
            assertEquals("", pdf.text(1))

            val matches = pdf.search(0, "WORLD")
            assertEquals(1, matches.size)
            val r = matches[0].single()
            // Baseline 142 pt from the top; in 24 pt Helvetica "Hello " is 61 pt wide and "world" 57 pt.
            assertTrue("$r", r.top in 120f..140f && r.bottom in 142f..152f && r.left in 158f..165f && r.right in 215f..222f)

            val word = pdf.select(0, PagePoint(190, 135), PagePoint(190, 135))
            assertEquals("world", word?.text)
            val both = pdf.select(0, PagePoint(105, 135), PagePoint(215, 135))
            assertEquals("Hello world", both?.text)

            // Half scale: the text's ink is inside its rectangle; below the links the page is white.
            val bmp = BufferedImage(298, 421, BufferedImage.TYPE_INT_ARGB)
            pdf.render(0, bmp, 0.5f)
            assertTrue(dark(bmp, 50, 60, 120, 72))
            assertTrue(!dark(bmp, 0, 230, 298, 421))
        }
    }

    @Test
    fun linksInPagePoints() {
        PdfBoxFile.open(sample()).use { pdf ->
            val links = pdf.links(0)
            val web = links.filterIsInstance<PdfLink.Web>().single()
            assertEquals("https://example.org/", web.uri)
            val b = web.bounds.single()
            assertEquals(100f, b.left, 0.5f)
            assertEquals(842f - 520f, b.top, 0.5f)
            val page = links.filterIsInstance<PdfLink.Page>().single()
            assertEquals(1, page.page)
            assertEquals(100f, page.y, 0.5f)
        }
    }

    @Test
    fun passwords() {
        val f = sample(password = "secret")
        expect(PdfError.Kind.PASSWORD) { PdfBoxFile.open(f) }
        expect(PdfError.Kind.WRONG_PASSWORD) { PdfBoxFile.open(f, "nope") }
        PdfBoxFile.open(f, "secret").use { assertEquals("Hello world", it.text(0)) }
        val junk = File(tmp.root, "junk.pdf").apply { writeText("not a pdf") }
        expect(PdfError.Kind.DAMAGED) { PdfBoxFile.open(junk) }
    }

    @Test
    fun firstPageForTiles() {
        val (bmp, size, pages) = PdfBoxFile.firstPage(sample(), 200, 150)
        assertEquals(2, pages)
        assertEquals(PageSize(595, 842), size)
        // Fills the width from the top, cut at the tile's height.
        assertEquals(200, bmp.width)
        assertEquals(150, bmp.height)
    }

    private fun expect(kind: PdfError.Kind, block: () -> Unit) {
        try {
            block()
            fail("no $kind")
        } catch (e: PdfError) {
            assertEquals(kind, e.kind)
        }
    }

    private fun dark(b: BufferedImage, x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
        for (y in y0 until y1) for (x in x0 until x1) if (b.getRGB(x, y) and 0xFF < 128) return true
        return false
    }
}
