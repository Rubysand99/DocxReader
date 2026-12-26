package com.ruby.docx

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Đổi file .docx thành một trang HTML. Không dùng thư viện ngoài. */
object Docx {
    private const val MAX_TOTAL = 60L * 1024 * 1024

    fun toHtml(input: InputStream, dark: Boolean = false): String = Converter(unzip(input), dark).html()

    /** Nền tối: chữ màu đậm được làm sáng lên, giữ nguyên tông màu. */
    fun darkText(hex: String): String {
        val (r, g, b) = rgb(hex)
        val sum = maxOf(r, g, b) + minOf(r, g, b)
        if (sum >= 255) return hex
        return hexOf(r + 255 - sum, g + 255 - sum, b + 255 - sum)
    }

    /** Nền tối: màu nền sáng được làm đậm lại để chữ sáng vẫn đọc được. */
    fun darkFill(hex: String): String {
        val (r, g, b) = rgb(hex)
        if (maxOf(r, g, b) + minOf(r, g, b) <= 180) return hex
        return hexOf(r * 35 / 100, g * 35 / 100, b * 35 / 100)
    }

    private fun rgb(hex: String) = hex.chunked(2).map { it.toInt(16) }
    private fun hexOf(r: Int, g: Int, b: Int) = "%02x%02x%02x".format(r, g, b)

    private fun unzip(input: InputStream): Map<String, ByteArray> {
        val files = HashMap<String, ByteArray>()
        var total = 0L
        val buf = ByteArray(16 * 1024)
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.name.startsWith("word/")) continue
                val out = ByteArrayOutputStream()
                while (true) {
                    val n = zip.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_TOTAL) throw IOException("File quá lớn")
                    out.write(buf, 0, n)
                }
                files[e.name] = out.toByteArray()
            }
        }
        if ("word/document.xml" !in files) throw IOException("Đây không phải file .docx")
        return files
    }
}

private fun Element.kids(): List<Element> {
    val list = ArrayList<Element>()
    var n = firstChild
    while (n != null) {
        if (n is Element) list.add(n)
        n = n.nextSibling
    }
    return list
}

private val Element.tag: String get() = tagName.substringAfter(':')
private fun Element.kid(name: String) = kids().firstOrNull { it.tag == name }
private fun Element.all(name: String) = kids().filter { it.tag == name }
private fun Element.attr(name: String): String? {
    val a = attributes
    for (i in 0 until a.length) {
        val x = a.item(i)
        if (x.nodeName.substringAfter(':') == name) return x.nodeValue
    }
    return null
}
private fun Element.value(name: String) = kid(name)?.attr("val")
private fun Element.find(name: String): Element? {
    for (k in kids()) {
        if (k.tag == name) return k
        k.find(name)?.let { return it }
    }
    return null
}

/** Định dạng của đoạn hoặc chữ: giá trị sau ghi đè giá trị trước. */
private typealias Props = Map<String, String>

private class Style(val basedOn: String?, val para: Props, val run: Props, val bordered: Boolean?)
private class Level(val format: String, val text: String, val start: Int)

private class Converter(private val files: Map<String, ByteArray>, private val dark: Boolean) {
    private fun ink(c: String) = if (dark) Docx.darkText(c) else c
    private fun fill(c: String) = if (dark) Docx.darkFill(c) else c
    private val styles = HashMap<String, Style>()
    private var defaultStyle: String? = null
    private var basePara: Props = emptyMap()
    private var baseRun: Props = emptyMap()
    private val rels = HashMap<String, String>()
    private val numbering = HashMap<String, Map<Int, Level>>()
    private val counters = HashMap<String, IntArray>()
    private val out = StringBuilder()

    private fun xml(path: String): Element? {
        val bytes = files[path] ?: return null
        // File docx hợp lệ không có DOCTYPE; chặn để tránh XML độc hại
        if (String(bytes, Charsets.ISO_8859_1).contains("<!DOCTYPE")) throw IOException("File XML không hợp lệ")
        return DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(ByteArrayInputStream(bytes)).documentElement
    }

    fun html(): String {
        readStyles()
        readRels()
        readNumbering()
        val body = xml("word/document.xml")?.kid("body") ?: throw IOException("File rỗng")
        out.append(HEAD)
        if (dark) out.append(DARK)
        blocks(body)
        out.append("</body></html>")
        return out.toString()
    }

    private fun readStyles() {
        val root = xml("word/styles.xml") ?: return
        root.kid("docDefaults")?.let { d ->
            basePara = paraProps(d.kid("pPrDefault")?.kid("pPr"))
            baseRun = runProps(d.kid("rPrDefault")?.kid("rPr"))
        }
        for (s in root.all("style")) {
            val id = s.attr("styleId") ?: continue
            if (s.attr("type") == "paragraph" && s.attr("default") == "1") defaultStyle = id
            styles[id] = Style(
                s.value("basedOn"), paraProps(s.kid("pPr")), runProps(s.kid("rPr")),
                bordered(s.kid("tblPr")?.kid("tblBorders"))
            )
        }
    }

    private fun chain(id: String?): List<Style> {
        val list = ArrayList<Style>()
        var cur = id
        while (cur != null && list.size < 12) {
            val s = styles[cur] ?: break
            list.add(0, s)
            cur = s.basedOn
        }
        return list
    }

    private fun readRels() {
        val root = xml("word/_rels/document.xml.rels") ?: return
        for (r in root.kids()) rels[r.attr("Id") ?: continue] = r.attr("Target") ?: continue
    }

    private fun readNumbering() {
        val root = xml("word/numbering.xml") ?: return
        val abs = root.all("abstractNum").associate { a ->
            a.attr("abstractNumId") to a.all("lvl").associate { l ->
                (l.attr("ilvl")?.toIntOrNull() ?: 0) to Level(
                    l.value("numFmt") ?: "decimal", l.value("lvlText") ?: "",
                    l.value("start")?.toIntOrNull() ?: 1
                )
            }
        }
        for (n in root.all("num")) {
            val id = n.attr("numId") ?: continue
            numbering[id] = abs[n.value("abstractNumId")] ?: continue
        }
    }

    private fun label(numId: String, level: Int): String? {
        val levels = numbering[numId] ?: return null
        val lv = levels[level] ?: return null
        if (lv.format == "none") return null
        if (lv.format == "bullet") return if (level % 2 == 0) "•" else "◦"
        val c = counters.getOrPut(numId) { IntArray(9) }
        c[level]++
        for (i in level + 1 until 9) c[i] = 0
        var text = lv.text
        for (i in 0..level) {
            val l = levels[i] ?: continue
            val n = l.start + maxOf(c[i] - 1, 0)
            text = text.replace("%${i + 1}", format(n, l.format))
        }
        return text
    }

    private fun format(n: Int, f: String) = when (f) {
        "lowerLetter" -> letter(n)
        "upperLetter" -> letter(n).uppercase()
        "lowerRoman" -> roman(n)
        "upperRoman" -> roman(n).uppercase()
        "decimalZero" -> n.toString().padStart(2, '0')
        else -> n.toString()
    }

    private fun letter(n: Int) = if (n < 1) "$n" else ('a' + (n - 1) % 26).toString().repeat((n - 1) / 26 + 1)

    private fun roman(n: Int): String {
        if (n !in 1..3999) return "$n"
        var rest = n
        val s = StringBuilder()
        for ((v, r) in listOf(1000 to "m", 900 to "cm", 500 to "d", 400 to "cd", 100 to "c", 90 to "xc",
            50 to "l", 40 to "xl", 10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i")) {
            while (rest >= v) { s.append(r); rest -= v }
        }
        return s.toString()
    }

    private fun on(e: Element) = e.attr("val").let { it != "0" && it != "false" && it != "none" }
    private fun hex(v: String?) = v?.takeIf { it.length == 6 && it.all { c -> c.digitToIntOrNull(16) != null } }

    private fun runProps(r: Element?): Props {
        val m = HashMap<String, String>()
        for (e in r?.kids() ?: emptyList()) {
            when (e.tag) {
                "b", "i", "strike", "caps", "vanish" -> m[e.tag] = if (on(e)) "1" else "0"
                "u" -> m["u"] = if (on(e)) "1" else "0"
                "color" -> hex(e.attr("val"))?.let { m["color"] = it }
                "sz" -> e.attr("val")?.toIntOrNull()?.let { m["sz"] = "${it / 2.0}" }
                "shd" -> hex(e.attr("fill"))?.let { m["bg"] = it }
                "highlight" -> HIGHLIGHT[e.attr("val")]?.let { m["bg"] = it }
                "vertAlign" -> m["vert"] = e.attr("val") ?: ""
                "rStyle" -> e.attr("val")?.let { m["style"] = it }
            }
        }
        return m
    }

    private fun paraProps(p: Element?): Props {
        val m = HashMap<String, String>()
        for (e in p?.kids() ?: emptyList()) {
            when (e.tag) {
                "jc" -> m["jc"] = e.attr("val") ?: ""
                "ind" -> {
                    (e.attr("left") ?: e.attr("start"))?.toIntOrNull()?.let { m["left"] = "${it / 20}" }
                    e.attr("firstLine")?.toIntOrNull()?.let { m["first"] = "${it / 20}" }
                    e.attr("hanging")?.toIntOrNull()?.let { m["first"] = "${-it / 20}" }
                }
                "spacing" -> {
                    e.attr("before")?.toIntOrNull()?.let { m["before"] = "${it / 20}" }
                    e.attr("after")?.toIntOrNull()?.let { m["after"] = "${it / 20}" }
                }
                "numPr" -> {
                    e.value("numId")?.let { m["numId"] = it }
                    e.value("ilvl")?.let { m["ilvl"] = it }
                }
                "shd" -> hex(e.attr("fill"))?.let { m["bg"] = it }
            }
        }
        return m
    }

    private fun blocks(parent: Element) {
        for (e in parent.kids()) {
            when (e.tag) {
                "p" -> paragraph(e)
                "tbl" -> table(e)
                "sdt" -> e.kid("sdtContent")?.let { blocks(it) }
                "ins", "customXml", "smartTag" -> blocks(e)
            }
        }
    }

    private fun paragraph(p: Element) {
        val pPr = p.kid("pPr")
        val own = chain(pPr?.value("pStyle") ?: defaultStyle)
        var para = basePara
        var run = baseRun
        for (s in own) { para = para + s.para; run = run + s.run }
        para = para + paraProps(pPr)

        val level = (para["ilvl"]?.toIntOrNull() ?: 0).coerceIn(0, 8)
        val label = para["numId"]?.let { label(it, level) }
        val left = para["left"]?.toInt() ?: if (label != null) 36 * (level + 1) else 0
        val first = para["first"]?.toInt() ?: if (label != null) -18 else 0

        val css = StringBuilder()
        when (para["jc"]) {
            "center" -> css.append("text-align:center;")
            "right", "end" -> css.append("text-align:right;")
            "both", "distribute" -> css.append("text-align:justify;")
        }
        // Màn hình điện thoại hẹp nên giới hạn lề trái
        if (left > 0) css.append("padding-left:${minOf(left, 108)}pt;")
        if (first != 0) css.append("text-indent:${first.coerceIn(-36, 54)}pt;")
        css.append("margin-top:${(para["before"]?.toInt() ?: 0).coerceIn(0, 36)}pt;")
        css.append("margin-bottom:${(para["after"]?.toInt() ?: 4).coerceIn(0, 36)}pt;")
        para["bg"]?.let { css.append("background:#${fill(it)};") }
        run["sz"]?.let { css.append("font-size:${it}pt;") }

        out.append("<p style=\"$css\">")
        if (label != null) {
            out.append("<span class=\"num\">").append(escape(label)).append("</span>")
        }
        val start = out.length
        inline(p, run)
        if (out.length == start) out.append("<br>")
        out.append("</p>")
    }

    private fun inline(parent: Element, base: Props) {
        for (e in parent.kids()) {
            when (e.tag) {
                "r" -> run(e, base)
                "hyperlink" -> {
                    val url = e.attr("id")?.let { rels[it] }
                    val safe = url != null && listOf("http://", "https://", "mailto:").any { url.startsWith(it) }
                    if (safe) out.append("<a href=\"${escape(url!!)}\">")
                    inline(e, base)
                    if (safe) out.append("</a>")
                }
                "ins", "smartTag", "fldSimple", "customXml", "moveTo" -> inline(e, base)
                "sdt" -> e.kid("sdtContent")?.let { inline(it, base) }
                "oMath", "oMathPara" -> out.append(escape(e.textContent))
            }
        }
    }

    private fun run(r: Element, base: Props) {
        val direct = runProps(r.kid("rPr"))
        var p = base
        for (s in chain(direct["style"])) p = p + s.run
        p = p + direct
        if (p["vanish"] == "1") return

        val css = StringBuilder()
        if (p["b"] == "1") css.append("font-weight:bold;")
        if (p["i"] == "1") css.append("font-style:italic;")
        val line = listOfNotNull("underline".takeIf { p["u"] == "1" }, "line-through".takeIf { p["strike"] == "1" })
        if (line.isNotEmpty()) css.append("text-decoration:${line.joinToString(" ")};")
        if (p["caps"] == "1") css.append("text-transform:uppercase;")
        p["color"]?.let { css.append("color:#${ink(it)};") }
        p["bg"]?.let { css.append("background:#${fill(it)};") }
        p["sz"]?.let { css.append("font-size:${it}pt;") }
        when (p["vert"]) {
            "superscript" -> css.append("vertical-align:super;font-size:70%;")
            "subscript" -> css.append("vertical-align:sub;font-size:70%;")
        }
        content(r, css.toString())
    }

    private fun content(r: Element, css: String) {
        for (e in r.kids()) {
            when (e.tag) {
                "t" -> out.append("<span style=\"$css\">").append(escape(e.textContent)).append("</span>")
                "tab" -> out.append("<span class=\"tab\"></span>")
                "br" -> out.append(if (e.attr("type") == "page") "<hr>" else "<br>")
                "cr" -> out.append("<br>")
                "noBreakHyphen" -> out.append("-")
                "drawing", "pict", "object" -> picture(e)
                "AlternateContent" -> (e.kid("Choice") ?: e.kid("Fallback"))?.let { content(it, css) }
            }
        }
    }

    private fun picture(e: Element) {
        val box = e.find("txbxContent")
        if (box != null) {
            out.append("<span class=\"box\">")
            blocks(box)
            out.append("</span>")
            return
        }
        val id = e.find("blip")?.attr("embed") ?: e.find("imagedata")?.attr("id") ?: return
        val target = rels[id] ?: return
        val path = if (target.startsWith("/")) target.drop(1) else "word/$target"
        val mime = MIME[path.substringAfterLast('.').lowercase()]
        val bytes = files[path]
        if (mime == null || bytes == null) {
            out.append("<i>[hình không hiển thị được]</i>")
            return
        }
        // cx tính bằng EMU, 12700 EMU = 1pt
        val width = e.find("extent")?.attr("cx")?.toLongOrNull()?.let { " style=\"width:${it / 12700}pt\"" } ?: ""
        out.append("<img$width src=\"data:$mime;base64,")
            .append(Base64.getEncoder().encodeToString(bytes)).append("\">")
    }

    private fun bordered(borders: Element?): Boolean? =
        borders?.kids()?.any { it.attr("val") != "nil" && it.attr("val") != "none" }

    private fun table(t: Element) {
        val tblPr = t.kid("tblPr")
        val lines = bordered(tblPr?.kid("tblBorders"))
            ?: chain(tblPr?.value("tblStyle")).mapNotNull { it.bordered }.lastOrNull() ?: false

        // Ô gộp dọc: đếm số hàng tiếp theo nối vào ô đầu (theo cột lưới)
        val rows = t.all("tr").map { tr ->
            var col = tr.kid("trPr")?.value("gridBefore")?.toIntOrNull() ?: 0
            tr.all("tc").map { tc ->
                val at = col
                col += tc.kid("tcPr")?.value("gridSpan")?.toIntOrNull() ?: 1
                at to tc
            }
        }
        fun merge(tc: Element) = tc.kid("tcPr")?.kid("vMerge")?.let { it.attr("val") ?: "continue" }

        out.append("<div class=\"wrap\"><table class=\"${if (lines) "lines" else ""}\">")
        for ((i, row) in rows.withIndex()) {
            out.append("<tr>")
            for ((col, tc) in row) {
                val vm = merge(tc)
                if (vm == "continue") continue
                val tcPr = tc.kid("tcPr")
                out.append("<td")
                tcPr?.value("gridSpan")?.toIntOrNull()?.let { out.append(" colspan=\"$it\"") }
                if (vm == "restart") {
                    var span = 1
                    while (i + span < rows.size &&
                        rows[i + span].any { it.first == col && merge(it.second) == "continue" }) span++
                    out.append(" rowspan=\"$span\"")
                }
                val css = StringBuilder()
                hex(tcPr?.kid("shd")?.attr("fill"))?.let { css.append("background:#${fill(it)};") }
                when (bordered(tcPr?.kid("tcBorders"))) {
                    true -> if (!lines) css.append("border:1px solid #555;")
                    else -> {}
                }
                if (css.isNotEmpty()) out.append(" style=\"$css\"")
                out.append(">")
                blocks(tc)
                out.append("</td>")
            }
            out.append("</tr>")
        }
        out.append("</table></div>")
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;")

    companion object {
        val MIME = mapOf(
            "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
            "bmp" to "image/bmp", "webp" to "image/webp", "svg" to "image/svg+xml"
        )
        val HIGHLIGHT = mapOf(
            "yellow" to "ffff00", "green" to "00ff00", "cyan" to "00ffff", "magenta" to "ff00ff",
            "red" to "ff0000", "blue" to "0000ff", "lightGray" to "d3d3d3", "darkGray" to "a9a9a9"
        )
        const val HEAD = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none';img-src data:;style-src 'unsafe-inline'\">" +
            "<style>body{margin:14px;background:#fff;color:#000;font:11pt/1.4 serif;overflow-wrap:break-word}" +
            "p{white-space:pre-wrap}img{max-width:100%;height:auto}" +
            ".num{display:inline-block;min-width:18pt;padding-right:4pt;text-indent:0}" +
            ".tab{display:inline-block;width:2em}.wrap{overflow-x:auto}" +
            "table{border-collapse:collapse;width:100%}td{vertical-align:top;padding:2px 5px}" +
            "table.lines td{border:1px solid #555}.box{display:block;text-indent:0}" +
            "hr{border:0;border-top:2px dashed #bbb;margin:18px 0}</style></head><body>"
        const val DARK = "<style>body{background:#121212;color:#e4e4e4}a{color:#8ab4f8}" +
            "table.lines td{border-color:#888}td[style*=border]{border-color:#888!important}" +
            "hr{border-top-color:#555}</style>"
    }
}
