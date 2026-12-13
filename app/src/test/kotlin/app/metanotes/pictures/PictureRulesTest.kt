package app.metanotes.pictures

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureRulesTest {
    @Test
    fun linksForNotesWithAndWithoutAServerId() {
        assertEquals(".attachments.new/IMG_1.jpg", PictureLinks.linkFor(null, "IMG_1.jpg"))
        assertEquals(".attachments.123/IMG_1.jpg", PictureLinks.linkFor("123", "IMG_1.jpg"))
        assertEquals(".attachments.123/My%20photo%20%281%29.jpg", PictureLinks.linkFor("123", "My photo (1).jpg"))
    }

    @Test
    fun pathsAreWrittenAndReadBack() {
        for (p in listOf("a.png", "My photo (1).jpg", "Grüße/ß 😀.png", "100%.png", "a+b.png")) {
            assertEquals(p, p, PictureLinks.serverPath(PictureLinks.encodePath(p)))
        }
        assertEquals("pic one.png", PictureLinks.serverPath("pic%20one.png"))
        assertEquals("a lone % stays", "50%x.png", PictureLinks.serverPath("50%x.png"))
        assertEquals("IMG (1).jpg", PictureLinks.fileName(".attachments.5/IMG%20(1).jpg"))
    }

    @Test
    fun picturesInTheText() {
        val text = "Intro ![a](x.png)\n![](.attachments.new/IMG_1.jpg \"t\")\n[not](a picture)\n![b \\] c](<my pic.png>)\n`![](code.png)`"
        // (A picture in code is listed too: the rule is simple on purpose; it only decides uploads and clean-up.)
        assertEquals(listOf("x.png", ".attachments.new/IMG_1.jpg", "my pic.png", "code.png"), PictureLinks.targets(text))
        assertTrue(PictureLinks.links(text, ".attachments.new/IMG_1.jpg"))
        assertFalse(PictureLinks.links(text, ".attachments.new/IMG"))
        assertFalse(PictureLinks.links(text, "a picture"))
    }

    @Test
    fun correctingChangesOnlyTheTargets() {
        val text = "Top\r\n![](.attachments.new/IMG_1.jpg)\r\n  ![x](.attachments.new/IMG_1.jpg \"title\")  \r\n" +
            "![](.attachments.new/IMG_10.jpg)\r\n![](<.attachments.new/IMG_1.jpg>)\r\nmention .attachments.new/IMG_1.jpg in text"
        val out = PictureLinks.correct(text, mapOf(".attachments.new/IMG_1.jpg" to ".attachments.7/IMG_1.jpg"))
        assertEquals(
            "Top\r\n![](.attachments.7/IMG_1.jpg)\r\n  ![x](.attachments.7/IMG_1.jpg \"title\")  \r\n" +
                "![](.attachments.new/IMG_10.jpg)\r\n![](<.attachments.7/IMG_1.jpg>)\r\nmention .attachments.new/IMG_1.jpg in text",
            out,
        )
        assertSame(text, PictureLinks.correct(text, emptyMap()))
        assertSame(text, PictureLinks.correct(text, mapOf("nothing.png" to "x.png")))
    }

    @Test
    fun onlyFilesNextToTheNoteAreServerFiles() {
        for (l in listOf(".attachments.5/a.jpg", "pic%20one.png", "sub/dir/a.png", "dir/a:b.png")) assertTrue(l, PictureLinks.isServerFile(l))
        for (l in listOf("https://example.org/a.png", "data:image/png;base64,AA", "/abs/a.png", "#x", "", "mailto:a")) assertFalse(l, PictureLinks.isServerFile(l))
    }

    @Test
    fun namesCountUpInsideANote() {
        val t = LocalDateTime.of(2026, 12, 13, 9, 5, 7)
        assertEquals("IMG_20261213_090507.jpg", PictureNames.next(t, "jpg") { false })
        val taken = setOf("IMG_20261213_090507.jpg", "IMG_20261213_090507_2.jpg")
        assertEquals("IMG_20261213_090507_3.jpg", PictureNames.next(t, "jpg") { it in taken })
        assertEquals("IMG_20261213_090507.png", PictureNames.next(t, "png") { it in taken })
        assertEquals("jpg", PictureNames.extensionFor("image/JPEG"))
        assertNull(PictureNames.extensionFor("application/pdf"))
        assertEquals("image/png", PictureNames.mimeTypeFor("A.PNG"))
    }

    @Test
    fun makingSmaller() {
        assertEquals(2000 to 1500, PictureSizes.scaled(4000, 3000))
        assertEquals(1125 to 2000, PictureSizes.scaled(2250, 4000))
        assertEquals("fits: unchanged", 1999 to 10, PictureSizes.scaled(1999, 10))
        assertEquals("never 0 pixels", 2000 to 1, PictureSizes.scaled(20000, 3))
        // Read big photos in at a lower size, but never below the size wanted.
        assertEquals(1, PictureSizes.sampleSize(3999, 3000))
        assertEquals(2, PictureSizes.sampleSize(4000, 3000))
        assertEquals(4, PictureSizes.sampleSize(12000, 9000))
        assertEquals(1, PictureSizes.sampleSize(800, 600))
    }
}
