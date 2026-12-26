package com.ruby.docx

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

private val BACKGROUND = Color.rgb(0x12, 0x12, 0x12)

class MainActivity : Activity() {
    private lateinit var home: LinearLayout
    private lateinit var reader: LinearLayout
    private lateinit var web: WebView
    private lateinit var title: TextView
    private lateinit var search: EditText
    private lateinit var searchBar: LinearLayout
    private lateinit var list: ListView
    private var loading = 0
    private var current: File? = null
    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }
    private val dark get() = prefs.getBoolean("dark", true)

    private val recentDir by lazy { File(filesDir, "recent").apply { mkdirs() } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        buildUi()
        showHome()
        if (state == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** Mở file được gửi từ app khác (Zalo, trình quản lý file...). */
    private fun handle(i: Intent?) {
        val uri: Uri? = when (i?.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND -> @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        }
        if (uri != null) open(uri)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        minWidth = dp(48)
        minimumWidth = dp(48)
        setOnClickListener { action() }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }

    private fun buildUi() {
        list = ListView(this)
        home = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), 0)
            addView(button("Chọn file .docx") { pick() }, MATCH_PARENT, dp(56))
            addView(TextView(context).apply {
                text = "Mở gần đây (giữ để xóa)"
                setPadding(0, dp(20), 0, dp(8))
            })
            addView(list, MATCH_PARENT, MATCH_PARENT)
        }

        web = WebView(this).apply {
            setBackgroundColor(if (dark) BACKGROUND else Color.WHITE)
            settings.javaScriptEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.blockNetworkLoads = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    confirmLink(request.url)
                    return true
                }
            }
        }
        title = TextView(this).apply {
            textSize = 16f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        search = EditText(this).apply {
            hint = "Tìm trong tài liệu"
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable) = web.findAllAsync(s.toString())
            })
        }
        searchBar = row().apply {
            visibility = View.GONE
            addView(search, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(button("▲") { web.findNext(false) }, WRAP_CONTENT, WRAP_CONTENT)
            addView(button("▼") { web.findNext(true) }, WRAP_CONTENT, WRAP_CONTENT)
        }
        val bar = row().apply {
            addView(button("←") { showHome() }, WRAP_CONTENT, WRAP_CONTENT)
            addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(button("◐") { toggleDark() }.apply { contentDescription = "Đổi nền sáng/tối" },
                WRAP_CONTENT, WRAP_CONTENT)
            addView(button("Tìm") { toggleSearch() }, WRAP_CONTENT, WRAP_CONTENT)
        }
        reader = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar)
            addView(searchBar)
            addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        val root = LinearLayout(this).apply {
            setBackgroundColor(BACKGROUND)
            addView(home, MATCH_PARENT, MATCH_PARENT)
            addView(reader, MATCH_PARENT, MATCH_PARENT)
        }
        setContentView(root)
    }

    private fun toggleSearch() {
        val show = searchBar.visibility != View.VISIBLE
        searchBar.visibility = if (show) View.VISIBLE else View.GONE
        if (show) search.requestFocus() else search.setText("")
    }

    private fun toggleDark() {
        prefs.edit().putBoolean("dark", !dark).apply()
        web.setBackgroundColor(if (dark) BACKGROUND else Color.WHITE)
        current?.let { openSaved(it) }
    }

    private fun confirmLink(url: Uri) {
        AlertDialog.Builder(this).setTitle("Mở liên kết này?").setMessage(url.toString())
            .setPositiveButton("Mở") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                } catch (e: ActivityNotFoundException) {
                    toast("Không có app mở được liên kết")
                }
            }
            .setNegativeButton("Hủy", null).show()
    }

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        @Suppress("DEPRECATION")
        startActivityForResult(i, 1)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request == 1 && result == RESULT_OK) data?.data?.let { open(it) }
    }

    private fun nameOf(uri: Uri): String {
        var name: String? = null
        if (uri.scheme == "content") {
            try {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) name = it.getString(0)
                }
            } catch (e: Exception) {
                name = null
            }
        }
        return File(name ?: uri.lastPathSegment ?: "tailieu.docx").name.take(120)
    }

    /** Chép file vào bộ nhớ app rồi mới đọc, để danh sách gần đây luôn mở lại được. */
    private fun open(uri: Uri) {
        val id = ++loading
        toast("Đang mở...")
        thread {
            val temp = File(cacheDir, "open$id.tmp")
            try {
                val name = nameOf(uri)
                // Chỉ nhận file do app khác cấp quyền (content://), không đọc đường dẫn trực tiếp
                if (uri.scheme != "content") throw IOException("Hãy mở file bằng nút Chọn file")
                contentResolver.openInputStream(uri)!!.use { input ->
                    temp.outputStream().use { input.copyTo(it) }
                }
                val html = convert(temp)
                val saved = File(recentDir, name)
                temp.copyTo(saved, overwrite = true)
                saved.setLastModified(System.currentTimeMillis())
                recent().drop(20).forEach { it.delete() }
                runOnUiThread { if (id == loading) show(saved, html) }
            } catch (e: Throwable) {
                fail(id, e)
            } finally {
                temp.delete()
            }
        }
    }

    private fun openSaved(file: File) {
        val id = ++loading
        thread {
            try {
                val html = convert(file)
                file.setLastModified(System.currentTimeMillis())
                runOnUiThread { if (id == loading) show(file, html) }
            } catch (e: Throwable) {
                fail(id, e)
            }
        }
    }

    private fun convert(file: File): String {
        val head = ByteArray(2)
        file.inputStream().use { it.read(head) }
        if (head[0] == 0xD0.toByte() && head[1] == 0xCF.toByte()) {
            throw IOException("File .doc kiểu cũ hoặc có mật khẩu, app chỉ đọc được .docx")
        }
        return file.inputStream().use { Docx.toHtml(it, dark) }
    }

    private fun fail(id: Int, e: Throwable) = runOnUiThread {
        if (id != loading || isFinishing) return@runOnUiThread
        val why = if (e is OutOfMemoryError) "File quá lớn" else e.message ?: "File bị lỗi"
        AlertDialog.Builder(this).setTitle("Không mở được").setMessage(why)
            .setPositiveButton("Đóng", null).show()
    }

    private fun show(file: File, html: String) {
        current = file
        title.text = file.name
        searchBar.visibility = View.GONE
        search.setText("")
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        home.visibility = View.GONE
        reader.visibility = View.VISIBLE
    }

    private fun recent() = recentDir.listFiles().orEmpty().sortedByDescending { it.lastModified() }

    private fun showHome() {
        loading++
        val files = recent()
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, files.map { it.name })
        list.setOnItemClickListener { _, _, i, _ -> openSaved(files[i]) }
        list.setOnItemLongClickListener { _, _, i, _ ->
            files[i].delete()
            showHome()
            true
        }
        reader.visibility = View.GONE
        home.visibility = View.VISIBLE
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (reader.visibility == View.VISIBLE) showHome()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }
}
