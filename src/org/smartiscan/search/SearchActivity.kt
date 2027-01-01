package org.smartiscan.search

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.speech.SpeechRecognizer
import android.text.*
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.smartiscan.ui.*
import org.smartiscan.ui.app.MenuDialog
import org.smartiscan.ui.widget.SwitchButton
import org.smartiscan.ui.widget.TextField

// A11 recommend_app_size is 105 design pixels and recommend_application is bold.
internal object AppSuggestionStyle {
    const val ICON_SIZE = 105
    const val TITLE_WEIGHT = Fonts.WEIGHT_BOLD
}

// A11 SearchBar uses BarsHelper's title-bar shadow and divider below its 120px bar.
internal object SearchBarStyle {
    const val HEIGHT = 120
    const val SHADOW_HEIGHT = 35
    const val DIVIDER_HEIGHT = 1.675f
    const val DRAW_ORDER_ELEVATION = 0.1f
    const val FALLBACK_SHADOW_ELEVATION = 5f
}

internal class SearchActivity : SearchPage() {
    private lateinit var input: TextField
    private lateinit var list: ListView
    private lateinit var options: ImageView
    private var session: Session? = null
    private var voicePermission: Boolean? = null
    private val dictation = VoiceInput(
        granted = { checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
        request = { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 47) },
        factory = { LocalSpeech(this) },
        ready = { tip("请说话") },
        result = { input.setText(it); input.setSelection(input.length()) },
        typing = { failure ->
            when (failure) {
                VoiceInput.Failure.PERMISSION -> tip("未获得麦克风权限，请打字搜索")
                VoiceInput.Failure.UNAVAILABLE -> tip("语音识别不可用")
                null -> Unit
            }
            keyboard(true)
        },
    )
    private val expanded = mutableSetOf<Source>()
    private var hasVoice = false
    private var ime = false
    private var restoreScroll: Pair<Int, Int>? = null
    private var icons = mutableMapOf<String, Drawable.ConstantState?>()
    private val entries = mutableListOf<Any>()
    private val adapter = object : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val entry = getItem(position)
            return when (entry) {
                is Hit -> result(entry)
                is Source -> label(entry.title, 33.75f, tm.getColor("app.search.group_text", 0xffababab.toInt())).apply {
                    typeface = Fonts.typeface(context, Fonts.WEIGHT_BOLD)
                    setPadding(p(30),0,0,0); setBackgroundColor(tm.getColor("app.search.group_bg", 0xfff5f5f5.toInt()))
                    layoutParams = AbsListView.LayoutParams(-1, p(75))
                }
                else -> entry as View
            }
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state != null) {
            input.setText(state.getString("q", "").take(64))
            input.setSelection(input.length())
        }
    }
    override fun onSaveInstanceState(state: Bundle) {
        state.putString("q", input.text.toString())
        super.onSaveInstanceState(state)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        dictation.cancel()
        input.setText(""); keyboard(true)
    }
    override fun onResume() {
        super.onResume()
        reload()
        voicePermission?.let { dictation.permission(it); voicePermission = null }
        io.execute {
            val available = runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(this) }.getOrDefault(false)
            runOnUiThread {
                if (session == null || isDestroyed) return@runOnUiThread
                dictation.service(available)
                if (available != hasVoice) { hasVoice = available; render() }
            }
        }
    }
    private fun reload() {
        session?.close()
        entries.clear(); adapter.notifyDataSetChanged()
        session = Session(applicationContext, ::display).also { it.start(); it.search(input.text.toString()) }
    }
    override fun onPause() {
        dictation.pause()
        session?.close(); session = null
        entries.clear(); adapter.notifyDataSetChanged()
        super.onPause()
    }
    private fun keyboard(show: Boolean) {
        val manager = getSystemService(InputMethodManager::class.java) ?: return
        if (show) { input.requestFocus(); input.post { if (input.isAttachedToWindow) manager.showSoftInput(input, 0) } }
        else manager.hideSoftInputFromWindow(input.windowToken, 0)
    }
    private fun button(key: String, fallback: Int, description: String, action: () -> Unit) = ImageView(this).apply {
        val art = when (key) {
            "voice_normal" -> pressable(key, "voice_pressed")
            "search_bar_left_icon", "clear_history_btn" -> image(key)
            else -> pressable(key)
        }
        setImageDrawable(art ?: getDrawable(fallback)); contentDescription = description
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setOnClickListener { action() }
    }
    override fun render() {
        val text = if (::input.isInitialized) input.text.toString() else ""
        val focus = !::input.isInitialized || ime
        val cursor = if (::input.isInitialized) input.selectionStart.coerceIn(0, text.length) else 0
        val first = if (::list.isInitialized) list.firstVisiblePosition else 0
        val top = if (::list.isInitialized) list.getChildAt(0)?.top ?: 0 else 0
        icons = mutableMapOf()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE); clipChildren = false }
        val bar = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        val field = View(this).apply { background = image("search_field") ?: round(0xfff5f5f5.toInt(), 39); setPadding(0,0,0,0) }
        bar.place(field, 15, 21, 945, 78)
        bar.place(button("search_bar_left_icon", android.R.drawable.ic_menu_search, "搜索") { keyboard(true) }, 30, 22, 60, 75)
        val clear = button("text_clear_btn", android.R.drawable.ic_menu_close_clear_cancel, "清除") { input.setText(""); keyboard(true) }
        val voice = button("voice_normal", android.R.drawable.ic_btn_speak_now, "语音搜索") { dictation.tap() }
        // TextField rebinds its generic nine-patch when an asynchronous theme arrives.
        // The search bar owns its own field background and cannot inherit that padding.
        input = object : TextField(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                if (background != null) {
                    background = null
                    setPadding(0, 0, 0, 0)
                    setHintTextColor(0x26000000)
                    setTextColor(0xff333333.toInt())
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            background = null; setPadding(0,0,0,0); minHeight = 0; gravity = Gravity.CENTER_VERTICAL
            contentDescription = "搜索框"
            hint = "搜索本机和在线内容"; setHintTextColor(0x26000000); setTextColor(0xff333333.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, 37.5f))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(64))
            setOnEditorActionListener { _, _, _ -> keyboard(false); true }
        }
        bar.place(input, 105, 34, 855, 52)
        bar.place(clear, 885, 22, 75, 75)
        bar.place(voice, 885, 22, 75, 75)
        bar.place(button("standard_icon_cancel", android.R.drawable.ic_menu_close_clear_cancel, "取消") { finish() }, 975, 15, 90, 90)
        attachBarShadow(bar)
        root.addView(bar, -1, p(SearchBarStyle.HEIGHT))
        val body = FrameLayout(this)
        list = ListView(this).apply {
            divider = null; isVerticalScrollBarEnabled = false; adapter = this@SearchActivity.adapter
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: AbsListView, state: Int) { if (state == 1 && ime) keyboard(false) }
                override fun onScroll(v: AbsListView, first: Int, visible: Int, total: Int) {}
            })
        }
        body.addView(list, -1, -1)
        options = button("blank_option_btn", android.R.drawable.ic_menu_preferences, "搜索设置") { launch(settingIntent("search.settings")) }
        body.addView(options, FrameLayout.LayoutParams(p(150), p(150), Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { bottomMargin = p(105) })
        root.addView(body, -1, -1)
        // Rebinding a theme must not cancel speech or collapse an expanded group.
        input.setText(text); input.setSelection(cursor)
        fun buttons() {
            val empty = input.length() == 0
            clear.visibility = if (empty) View.GONE else View.VISIBLE
            voice.visibility = if (hasVoice && empty) View.VISIBLE else View.GONE
            input.layoutParams.width = p(if (hasVoice || !empty) 765 else 855)
            input.requestLayout()
            updateOptions()
        }
        buttons()
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(t: Editable) {
                dictation.cancel()
                buttons()
                restoreScroll = null
                expanded.clear(); entries.clear(); adapter.notifyDataSetChanged()
                session?.search(t.toString())
            }
        })
        root.setOnApplyWindowInsetsListener { v, insets ->
            ime = insets.isVisible(WindowInsets.Type.ime())
            v.setPadding(0, insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top,
                0, insets.getInsets(WindowInsets.Type.ime()).bottom)
            updateOptions(); insets
        }
        // ListView entries include Views owned by the previous window hierarchy.
        // Detach them before the new list lays out, then rebind from the session.
        entries.clear()
        setContentView(root)
        session?.search(text)
        if (first > 0 || top != 0) restoreScroll = first to top
        if (focus) keyboard(true)
    }
    private fun attachBarShadow(bar: FrameLayout) {
        val shadow = tm.getDrawable("widget.titlebar.shadow")
        val divider = tm.getDrawable("widget.titlebar.divider")
        if (shadow == null || divider == null) {
            bar.elevation = Design.pxF(this, SearchBarStyle.FALLBACK_SHADOW_ELEVATION)
            return
        }
        bar.clipChildren = false
        bar.clipToPadding = false
        val shadowView = View(this).apply {
            background = shadow
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val dividerView = View(this).apply {
            background = divider
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        bar.addView(shadowView, FrameLayout.LayoutParams(-1, p(SearchBarStyle.SHADOW_HEIGHT)))
        bar.addView(dividerView, FrameLayout.LayoutParams(-1, Design.pxSize(this, SearchBarStyle.DIVIDER_HEIGHT)))
        // The small physical-pixel elevation keeps these children above the following body.
        bar.elevation = SearchBarStyle.DRAW_ORDER_ELEVATION
        bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            shadowView.translationY = bar.height.toFloat()
            dividerView.translationY = bar.height.toFloat()
        }
    }
    private fun updateOptions() { options.visibility = if (!ime && input.text.isNullOrBlank()) View.VISIBLE else View.GONE }
    private fun launch(target: Intent, row: Entry? = null) {
        try {
            startActivity(target)
            if (row != null) session?.history(add = row)
        } catch (_: ActivityNotFoundException) { tip("暂时无法打开") }
        catch (_: SecurityException) { tip("暂时无法打开") }
    }
    private fun display(prefs: Preferences, hits: List<Hit>, recent: List<Entry>, done: Boolean) {
        entries.clear()
        if (input.text.isNullOrBlank()) {
            if (prefs.suggestions && hits.isNotEmpty()) {
                val apps = FrameLayout(this)
                hits.take(5).forEachIndexed { i, hit ->
                    val entry = hit.item
                    val cell = FrameLayout(this).apply {
                        addView(icon(entry), FrameLayout.LayoutParams(p(AppSuggestionStyle.ICON_SIZE), p(AppSuggestionStyle.ICON_SIZE), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
                        addView(label(entry.title, 30f).apply {
                            typeface = Fonts.typeface(context, AppSuggestionStyle.TITLE_WEIGHT)
                            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                        }, -1, -1)
                        setOnClickListener { launch(entry.intent, entry) }
                    }
                    apps.place(cell, 45 + 207 * i, 60, 162, 166)
                }
                entries.add(apps)
            }
            if (recent.isNotEmpty()) showRecent(recent)
        } else {
            for ((src, group) in hits.groupBy { it.item.source }) {
                entries.add(src)
                entries.addAll(if (src in expanded) group else group.take(5))
                if (src !in expanded && group.size > 5) entries.add(FrameLayout(this).apply {
                    layoutParams = AbsListView.LayoutParams(-1, p(100))
                    addView(label("查看更多", 30f, 0xff5c89f2.toInt()).apply {
                        typeface = Fonts.typeface(context, Fonts.WEIGHT_BOLD)
                    }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                    setOnClickListener { expanded.add(src); display(prefs, hits, recent, done) }
                })
            }
            if (done && hits.isEmpty()) entries.add(label("目前可本机搜索应用程序、联系人、设置项、日历、便签、短信和邮件", 37.5f, 0xffd9d9d9.toInt()).apply {
                setLineSpacing(Design.pxF(context, 5f), 1f); setPadding(p(75), 0, p(75), 0); gravity = Gravity.CENTER; layoutParams = AbsListView.LayoutParams(-1, p(201))
            })
        }
        adapter.notifyDataSetChanged()
        if (done) {
            restoreScroll?.let { (first, top) ->
                if (first in entries.indices) list.setSelectionFromTop(first, top)
            }
            restoreScroll = null
        }
    }
    private fun showRecent(rows: List<Entry>) {
        val group = FrameLayout(this)
        group.place(label("搜索历史", 35f, 0xffb2b2b2.toInt()), 60, 79, 140, 47)
        group.place(button("clear_history_btn", android.R.drawable.ic_menu_delete, "确认要清空历史记录？") {
            confirmClear(null)
        }, 960, 65, 75, 75)
        var x = 45; var y = 152
        rows.forEach { item ->
            val app = item.source == Source.APPS
            val chip = label(item.title, 33.75f, 0xff666666.toInt()).apply {
                gravity = Gravity.CENTER; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END
                background = pressable("global_search_tag_white_normal", "global_search_tag_white_pressed") ?: round(0xfff4f4f4.toInt(), 38); setPadding(p(25),0,p(25),0)
                setOnClickListener { launch(item.intent, item) }
                setOnLongClickListener { confirmClear(item); true }
            }
            val w = (Math.round(chip.paint.measureText(item.title)) + p(if (app) 108 else 50)).coerceAtMost(p(990))
            if (app) {
                chip.compoundDrawablePadding = p(13)
                loadIcon(item) { drawable ->
                    drawable.setBounds(0, 0, p(45), p(45))
                    chip.setCompoundDrawables(drawable, null, null, null)
                }
            }
            if (p(x) + w > p(1035)) { x = 45; y += 95 }
            val width = Math.round(w / Design.scale(this))
            group.place(chip, x, y, width, 75); x += width + 15
        }
        entries.add(group)
    }
    private fun confirmClear(row: Entry?) {
        val dialog = MenuDialog(this)
        dialog.getTitleView().text = if (row == null) "确认要清空历史记录？" else "确认要删除该条历史记录？"
        dialog.setPositiveButton(if (row == null) "清空" else "删除") { session?.history(remove = row) }
        // The history confirmation has a 45 px gap above the action, with the IME behind it.
        val button = dialog.getPositiveButton()
        button.layoutParams = (button.layoutParams as ViewGroup.MarginLayoutParams).apply { topMargin = p(45) }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        dialog.setNegativeButton { dialog.dismiss() }; dialog.show()
    }
    private fun icon(entry: Entry): ImageView = ImageView(this).also { view ->
        loadIcon(entry, view::setImageDrawable)
    }
    private fun loadIcon(entry: Entry, bind: (Drawable) -> Unit) {
        val key = entry.icon ?: "app.search.ic_search_" + when(entry.source) {
            Source.PEOPLE -> "contact"; Source.EVENTS -> "calendar"; Source.NOTES -> "note"; Source.SMS -> "message"; Source.MAIL -> "mail"; else -> "settings"
        }
        val cached = icons[key]
        if (cached != null) bind(cached.newDrawable(resources))
        else {
            val cache = icons
            io.execute {
                val drawable = if (entry.source == Source.APPS) tm.getAppIcon(key) ?: runCatching {
                    packageManager.getActivityIcon(entry.intent)
                }.getOrNull() else if (entry.source == Source.PEOPLE) tm.getAppIcon("org.smartiscan.contacts")
                else tm.getDrawable(key) ?: tm.getDrawable("app.search.ic_search_settings")
                runOnUiThread {
                    if (cache === icons && !isDestroyed) {
                        icons[key] = drawable?.constantState
                        (drawable ?: getDrawable(android.R.drawable.ic_menu_search))?.let(bind)
                    }
                }
            }
        }
    }
    private fun result(hit: Hit): View {
        val row = hit.item
        val view = FrameLayout(this).apply {
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(0xfff5f5f5.toInt()))
            }
        }
        view.layoutParams = AbsListView.LayoutParams(-1, p(150))
        view.place(icon(row), 37, 37, 75, 75)
        val width = when { row.toggle >= 0 -> 750; row.source == Source.APPS -> 580; else -> 900 }
        fun highlighted(value: String, offset: Int): CharSequence {
            val a = (hit.start - offset).coerceAtLeast(0); val b = (hit.end - offset).coerceAtMost(value.length)
            if (a >= b) return value
            return SpannableString(value).apply {
                setSpan(ForegroundColorSpan(tm.getColor("app.search.highlight", 0xffd44d44.toInt())), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val detail = row.detail.isNotBlank()
        val two = row.source == Source.SETTINGS && row.detail.contains('\n')
        val y = if (two) 4 else if (detail) 26 else 48
        view.place(label(highlighted(row.title, 0), 40f).apply {
            isSingleLine = true; ellipsize = TextUtils.TruncateAt.END; typeface = Fonts.typeface(context, Fonts.WEIGHT_BOLD)
        }, 150, y, width, 54)
        if (detail) {
            val offset = row.title.length + 1
            val skip = if (row.source == Source.SETTINGS) 0 else (hit.start - offset - 8).coerceIn(0, row.detail.length)
            view.place(label(highlighted(row.detail.drop(skip), offset + skip), 32.5f, 0xff888888.toInt()).apply {
                maxLines = if (two) 2 else 1; ellipsize = TextUtils.TruncateAt.END
            }, 150, y + 54, width, if (two) 88 else 44)
        }
        view.place(View(this).apply { setBackgroundColor(0x11000000) }, 0, 149, -1, 1)
        if (row.toggle >= 0) {
            val sw = SwitchButton(this).apply { isChecked = row.toggle == 1 }
            sw.setOnCheckedChangeListener { _, value ->
                sw.isEnabled = false
                io.execute {
                    val ok = runCatching { contentResolver.update(Uri.withAppendedPath(settingsItems, row.id),
                        ContentValues().apply { put("checked", if (value) 1 else 0) }, null, null) == 1 }.getOrDefault(false)
                    runOnUiThread { if (session != null) { if (!ok) tip("请在设置中操作"); reload() } }
                }
            }
            view.place(sw, 900, 10, 165, 130)
        }
        view.setOnClickListener { launch(row.intent, row) }
        return view
    }
    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code != 47) return
        val allowed = grants.firstOrNull() == PackageManager.PERMISSION_GRANTED
        if (session == null) voicePermission = allowed else dictation.permission(allowed)
    }
}
