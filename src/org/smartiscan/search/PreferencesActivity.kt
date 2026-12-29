package org.smartiscan.search

import android.app.Activity
import android.graphics.drawable.StateListDrawable
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.*
import android.widget.*
import org.smartiscan.sdk.theme.ThemeManager
import org.smartiscan.ui.*
import org.smartiscan.ui.widget.*
import java.util.concurrent.Executors

internal fun Context.p(n: Int) = Design.px(this, n.toFloat())
internal fun Context.image(key: String) = ThemeManager.from(this).getDrawable("app.search.$key")
internal fun Context.pressable(key: String, pressed: String = key + "_pressed") = image(key)?.let { normal ->
    image(pressed)?.let { down ->
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), down)
            addState(intArrayOf(), normal)
        }
    } ?: normal
}
internal fun Context.label(value: CharSequence, size: Float, color: Int = 0xff333333.toInt()) = TextView(this).apply {
    text = value
    typeface = Fonts.typeface(context, Fonts.WEIGHT_REGULAR)
    gravity = Gravity.CENTER_VERTICAL
    setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, size))
    setTextColor(color)
}
internal fun FrameLayout.place(view: View, x: Int, y: Int, width: Int, height: Int) {
    addView(view, FrameLayout.LayoutParams(if (width < 0) width else context.p(width),
        if (height < 0) height else context.p(height)).apply { leftMargin = context.p(x); topMargin = context.p(y) })
}
internal fun Context.round(bg: Int, r: Int) = GradientDrawable().also { it.setColor(bg); it.cornerRadius = Design.pxF(this, r.toFloat()) }
internal fun Activity.tip(value: String) = TipToast.makeText(this, value, TipToast.DURATION_SHORT, TipToast.STYLE_STANDARD).show(this)

internal abstract class SearchPage : Activity() {
    protected val io = Executors.newSingleThreadExecutor()
    protected val tm by lazy { ThemeManager.from(this) }
    private val listener = ThemeManager.ThemeListener { if (!isDestroyed) render() }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        tm.addListener(mainExecutor, listener)
        render()
    }
    protected abstract fun render()
    protected fun mount(view: View, keyboard: Boolean = false) {
        view.setOnApplyWindowInsetsListener { v, i ->
            val top = i.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
            val bottom = if (keyboard) i.getInsets(WindowInsets.Type.ime()).bottom else 0
            v.setPadding(0, top, 0, bottom)
            i
        }
        setContentView(view)
        view.requestApplyInsets()
    }
    override fun onDestroy() {
        tm.removeListener(listener)
        io.shutdown()
        super.onDestroy()
    }
}
internal abstract class Options(private val heading: String) : SearchPage() {
    protected lateinit var body: LinearLayout
    protected lateinit var bar: TitleBar
    protected lateinit var prefs: Preferences
    protected val scope by lazy { getSharedPreferences("scope", 0) }
    private var epoch = 0
    final override fun render() {
        val token = ++epoch
        io.execute {
            val snapshot = Preferences.read(this)
            beforePopulate()
            runOnUiThread {
                if (isDestroyed || token != epoch) return@runOnUiThread
                prefs = snapshot
                val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE); clipChildren = false }
                bar = TitleBar(this).apply {
                    setTitle(heading)
                    addLeftIcon("widget.titlebar.back").apply { contentDescription = "返回"; setOnClickListener { finish() } }
                }
                bar.translationZ = Design.pxF(this, 1f)
                root.addView(bar, -1, p(120))
                body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; background = PageBackground.create(context); setPadding(0,0,0,0); addView(body) }
                root.addView(scroll, -1, -1)
                mount(root)
                populate()
            }
        }
    }
    protected open fun beforePopulate() {}
    protected abstract fun populate()
    protected fun row(view: View, side: Int = 0, top: Int = 0, height: Int = 150) {
        body.addView(view, LinearLayout.LayoutParams(-1, p(height)).apply { setMargins(p(side), p(top), p(side), 0) })
    }
    protected fun badge(on: Boolean, active: Boolean) = image((if (on) "red_check_box" else "check_box_off") +
        if (active) "" else "_disabled") ?: GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(p(60), p(60)); setColor(if (on) 0xffe65751.toInt() else Color.WHITE)
            setStroke(p(2), 0xffdddddd.toInt()); alpha = if (active) 255 else 90
        }
}
internal class ItemsActivity : Options("允许被搜索的项目") {
    override fun beforePopulate() { Recent.update(this) }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        val source = Source.values().getOrNull(code - 100) ?: return
        if (source.accessible(this)) scope.edit().putInt("enabled", scope.getInt("enabled", 127) or (1 shl source.ordinal)).apply()
        else tip("未获得读取权限，无法搜索该项目")
        render()
    }
    override fun populate() {
        bar.addRightView(SmallButton(this).apply {
            text = "重置"
            setOnClickListener { scope.edit().remove("enabled").remove("order").apply(); render() }
        })
        body.setPadding(0, p(2), 0, 0)
        prefs.order.forEachIndexed { i, source ->
            val item = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
            val mark = ImageView(this)
            fun update() {
                val on = prefs.allows(source) && source.accessible(this)
                mark.setImageDrawable(badge(on, true))
                item.isSelected = on
                item.contentDescription = source.title + if (on) "，已选中" else "，未选中"
            }
            update()
            item.place(mark, 30, 30, 90, 90)
            item.place(label(source.title, 42.5f), 138, 46, 852, 58)
            item.place(View(this).apply { setBackgroundColor(0x11000000) }, 0, 149, -1, 1)
            item.setOnClickListener {
                if (!source.accessible(this)) {
                    if (source == Source.PEOPLE || source == Source.SMS || source == Source.EVENTS) {
                        requestPermissions(arrayOf(requireNotNull(source.permission)), 100 + source.ordinal)
                    } else tip("未获得读取权限，无法搜索该项目")
                    return@setOnClickListener
                }
                prefs = prefs.copy(enabled = prefs.enabled xor (1 shl source.ordinal))
                scope.edit().putInt("enabled", prefs.enabled).apply()
                if (!prefs.allows(source)) io.execute {
                    Recent.update(this) { keys -> keys.filterNot { it.startsWith(source.name + ":") } }
                }
                update()
            }
            val handle = ImageView(this).apply {
                contentDescription = "移动" + source.title
                setImageDrawable(pressable("move_handle") ?: getDrawable(android.R.drawable.ic_menu_sort_by_size))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            var anchor = 0f
            handle.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { handle.isPressed = true; anchor = ev.rawY; item.parent.requestDisallowInterceptTouchEvent(true); item.translationZ = Design.pxF(this, 4f) }
                    MotionEvent.ACTION_MOVE -> item.translationY = ev.rawY - anchor
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                        handle.isPressed = false; item.translationY = 0f; item.translationZ = 0f
                        item.parent.requestDisallowInterceptTouchEvent(false)
                        val target = (i + Math.round((ev.rawY - anchor) / p(150))).coerceIn(0, 6)
                        if (ev.actionMasked == MotionEvent.ACTION_UP && i != target) {
                            val order = prefs.order.toMutableList().apply { add(target, removeAt(i)) }
                            scope.edit().putString("order", order.joinToString(",") { it.name }).apply()
                            render()
                        }
                    }
                }
                true
            }
            item.place(handle, 990, 37, 75, 75)
            row(item)
        }
        row(label("以上选中的项目将会按顺序显示在搜索结果中", 32.5f, 0xff888888.toInt()).apply { gravity = Gravity.CENTER }, height = 144)
    }
}
internal class FuzzyToneSettingsActivity : Options("拼音搜索模糊音") {
    private val rules = listOf("z = zh", "c = ch", "s = sh", "l = n", "f = h", "r = l", "k = g", "an = ang", "en = eng", "in = ing", "ian = iang", "uan = uang")
    override fun populate() {
        val master = ListItemSwitch(this).apply {
            setTitle("拼音搜索模糊音"); setChecked(prefs.fuzzy); setGroupPosition(ListItem.GroupPosition.SINGLE)
            getSwitch().layoutParams = (getSwitch().layoutParams as ViewGroup.MarginLayoutParams).apply {
                // Let the title reach the switch edge without moving the switch.
                leftMargin = 0
                rightMargin += p(30)
            }
            getTitleView().apply {
                translationX = Design.pxF(context, 30f)
                layoutParams = layoutParams.apply { width = p(735) }
                setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context, 45f))
            }
        }
        row(master, 30, 38)
        val rulesViews = rules.mapIndexed { i, rule ->
            val item = ListItemCheck(this)
            item.setGroupPosition(when (i) { 0 -> ListItem.GroupPosition.TOP; 11 -> ListItem.GroupPosition.BOTTOM; else -> ListItem.GroupPosition.MIDDLE })
            item.setTitle(rule)
            item.getTitleView().apply { translationX = Design.pxF(context, 20f); setTextSize(TypedValue.COMPLEX_UNIT_PX, Design.textPx(context,45f)) }
            item.getCheckView().apply { layoutParams = (layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = p(90); height = p(90); rightMargin += p(30)
            } }
            item.setOnClickListener {
                prefs = prefs.copy(mask = prefs.mask xor (1 shl i))
                scope.edit().putInt("rules", prefs.mask).apply()
                refresh(item, i)
            }
            row(item, 28, if (i == 0) 38 else 0)
            refresh(item, i)
            item
        }
        master.setOnCheckedChangeListener { _, on ->
            prefs = prefs.copy(fuzzy = on)
            rulesViews.forEachIndexed { i, item -> refresh(item, i) }
            io.execute { Settings.Secure.putInt(contentResolver, "smartiscan_search_fuzzy_enabled", if (on) 1 else 0) }
        }
        body.setPadding(0, 0, 0, p(42))
    }
    private fun refresh(item: ListItemCheck, i: Int) {
        val checked = prefs.mask and (1 shl i) != 0
        item.isEnabled = prefs.fuzzy
        item.isChecked = checked
        item.getCheckView().apply { visibility = View.VISIBLE; setImageDrawable(badge(checked, prefs.fuzzy)) }
        item.getTitleView().setTextColor(if (prefs.fuzzy) 0xff333333.toInt() else 0xffbbbbbb.toInt())
    }
}
