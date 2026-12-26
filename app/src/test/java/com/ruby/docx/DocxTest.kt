package com.ruby.docx

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocxTest {
    private fun docx(body: String): String {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use {
            it.putNextEntry(ZipEntry("word/document.xml"))
            it.write("<w:document xmlns:w=\"w\"><w:body>$body</w:body></w:document>".toByteArray())
        }
        return Docx.toHtml(ByteArrayInputStream(out.toByteArray()))
    }

    @Test fun boldVietnameseText() {
        val html = docx("<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Tiếng Việt</w:t></w:r></w:p>")
        assertTrue(html.contains("<span style=\"font-weight:bold;\">Tiếng Việt</span>"))
    }

    @Test fun textIsEscaped() {
        val html = docx("<w:p><w:r><w:t>&lt;script&gt;</w:t></w:r></w:p>")
        assertTrue(html.contains("&lt;script&gt;") && !html.contains("<script>"))
    }

    @Test fun mergedCells() {
        val cell = { merge: String -> "<w:tc><w:tcPr>$merge</w:tcPr><w:p/></w:tc>" }
        val html = docx(
            "<w:tbl><w:tr>" + cell("<w:vMerge w:val=\"restart\"/>") + "</w:tr><w:tr>" +
                cell("<w:vMerge/>") + "</w:tr></w:tbl>"
        )
        assertTrue(html.contains("rowspan=\"2\""))
    }

    @Test fun darkColors() {
        assertTrue(Docx.darkText("000000") == "ffffff")
        assertTrue(Docx.darkText("ff0000") == "ff0000")
        assertTrue(Docx.darkFill("ffffff") == "595959")
        assertTrue(Docx.darkFill("000000") == "000000")
    }

    @Test(expected = java.io.IOException::class) fun notDocx() {
        Docx.toHtml(ByteArrayInputStream("abc".toByteArray()))
    }
}
