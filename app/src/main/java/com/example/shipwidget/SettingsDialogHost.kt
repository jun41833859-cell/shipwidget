package com.example.shipwidget

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils

/**
 * 设置二级页的公共宿主：[MainActivity] 的右侧设置抽屉里，点某一项设置不再弹窗口，
 * 而是在抽屉内部切换到二级页（「实际文字配置」点某一项再进三级取色页）。
 *
 * 本类只负责组装每一页的内容和底部按钮动作；页面栈、标题、返回和动画由
 * [MainActivity] 通过 [showSettingsPage] 实现。保存逻辑、校验和 PrefManager
 * 的键与原弹窗版完全一致，只换了容器。
 */
abstract class SettingsDialogHost : AppCompatActivity() {

    /** 二级页底部的一个按钮。[onClick] 返回 true 表示点击后退回上一页，false 表示留在本页。 */
    protected class SettingsPageAction(
        val label: String,
        val onClick: () -> Boolean
    )

    /**
     * 在设置抽屉内打开一个二级页：标题栏显示 [title]，内容区显示 [content]，
     * 底部操作栏按顺序（左到右）显示 [actions]。返回箭头/系统返回退回上一页，
     * 未保存的修改直接放弃。
     */
    protected abstract fun showSettingsPage(
        title: String,
        content: View,
        actions: List<SettingsPageAction>
    )

    /** 勾选「码头显示」并确定后回调；主程序界面在这里刷新列表。 */
    protected open fun onPortSettingsChanged() {}

    /** 修改「字体大小」并保存后回调；主程序界面在这里按新字号重绘当前页。 */
    protected open fun onFontSizeChanged() {}

    /** 修改「实际文字配置」颜色并保存/恢复默认后回调；主程序界面在这里重绘现场作业。 */
    protected open fun onRealtimeColorChanged() {}

    /** 供 App 右侧设置面板直接打开某一项设置（二级页）。 */
    protected fun showSettingItem(index: Int) {
        when (index) {
            0 -> showPortSettingsPage()
            1 -> showSalaryAccountPage()
            2 -> showForceRefreshDaysPage()
            3 -> showRealtimeTextColorPage()
            4 -> showFontSizePage()
        }
    }

    /** 说明文字：次要文字色，深浅模式自适应（面板底色是 @color/w_bg_root）。 */
    private fun noteText(text: String, sizeSp: Float = 12f): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(getColor(R.color.w_text_secondary))
        }

    /** 工资账号：OPENID / UNIONID / 站点编号。仅保存在本机，不上传、不备份。 */
    private fun showSalaryAccountPage() {
        val cur = SalaryCredentials.get(this)
        val pad = (20 * resources.displayMetrics.density).toInt()

        fun field(hintText: String, value: String) = EditText(this).apply {
            hint = hintText
            setText(value)
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }

        val etOpen = field("OPENID", cur.openId)
        val etUnion = field("UNIONID", cur.unionId)
        val etStation = field("站点编号（默认 ${SalaryConfig.DEFAULT_STATION_NO}）", cur.stationNo)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(noteText("账号只保存在本机，不会上传，也不参与云备份。"))
            // 由下往上排列：OPENID 在最下
            addView(etStation)
            addView(etUnion)
            addView(etOpen)
        }

        showSettingsPage(
            title = "工资账号设置",
            content = box,
            actions = listOf(
                SettingsPageAction("取消") { true },
                SettingsPageAction("清除") {
                    SalaryCredentials.clear(this)
                    Toast.makeText(this, "已清除", Toast.LENGTH_SHORT).show()
                    true
                },
                SettingsPageAction("保存") {
                    val o = etOpen.text.toString()
                    val u = etUnion.text.toString()
                    val s = etStation.text.toString()
                    val error = SalaryCredentials.validate(o, u, s)
                    if (error != null) {
                        // 校验不通过时留在本页
                        Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
                        false
                    } else {
                        SalaryCredentials.save(this, o, u, s)
                        PrefManager.saveSalaryLastError(this, "")
                        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
                        true
                    }
                }
            )
        )
    }

    /**
     * 码头显示设置：两个页面分别设置。
     * 现场作业页勾选码头名；明日计划页勾选区域（太仓/临港/外六，默认全选）。
     * 点「确定」时两页一起保存。
     */
    private fun showPortSettingsPage() {
        val pad = (20 * resources.displayMetrics.density).toInt()

        // 现场作业页
        val portNames = PrefManager.getApiData(this)?.data?.mapNotNull { it.pamDesc } ?: emptyList()
        val enabledPorts = PrefManager.getEnabledPorts(this) ?: portNames.toSet()
        val liveChecks = portNames.map { name ->
            CheckBox(this).apply {
                text = name
                isChecked = name in enabledPorts
                setTextColor(getColor(R.color.w_text_primary))
            }
        }
        val livePage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (liveChecks.isEmpty()) {
                addView(noteText("暂无码头数据，请先刷新现场作业", 14f))
            } else {
                liveChecks.asReversed().forEach { addView(it) }
            }
        }

        // 明日计划页
        val areas = listOf(NextDayPlanArea.TAICANG, NextDayPlanArea.LINGANG, NextDayPlanArea.OTHER)
        val enabledAreas = PrefManager.getEnabledTomorrowAreas(this) ?: areas.map { it.key }.toSet()
        val areaChecks = areas.map { area ->
            CheckBox(this).apply {
                text = area.label
                isChecked = area.key in enabledAreas
                setTextColor(getColor(R.color.w_text_primary))
            }
        }
        val tomorrowPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            areaChecks.asReversed().forEach { addView(it) }
        }

        val rbLive = RadioButton(this).apply {
            id = View.generateViewId()
            text = "现场作业"
            setTextColor(getColor(R.color.w_text_primary))
        }
        val rbTomorrow = RadioButton(this).apply {
            id = View.generateViewId()
            text = "明日计划"
            setTextColor(getColor(R.color.w_text_primary))
        }
        val pageGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(rbLive)
            addView(rbTomorrow)
            check(rbLive.id)
            setOnCheckedChangeListener { _, checkedId ->
                val live = checkedId == rbLive.id
                livePage.visibility = if (live) View.VISIBLE else View.GONE
                tomorrowPage.visibility = if (live) View.GONE else View.VISIBLE
            }
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(pageGroup)
            addView(livePage)
            addView(tomorrowPage)
        }

        showSettingsPage(
            title = "码头显示设置",
            content = box,
            actions = listOf(
                SettingsPageAction("取消") { true },
                SettingsPageAction("确定") {
                    if (liveChecks.isNotEmpty()) {
                        PrefManager.saveEnabledPorts(
                            this,
                            portNames.filterIndexed { i, _ -> liveChecks[i].isChecked }.toSet()
                        )
                    }
                    PrefManager.saveEnabledTomorrowAreas(
                        this,
                        areas.filterIndexed { i, _ -> areaChecks[i].isChecked }.map { it.key }.toSet()
                    )
                    onPortSettingsChanged()
                    true
                }
            )
        )
    }

    /** 近 N 天强制重查：当天晚出的新单，在 N 天内点刷新仍会重新拉取。 */
    private fun showForceRefreshDaysPage() {
        val current = PrefManager.getSalaryForceRefreshDays(this)
        val pad = (20 * resources.displayMetrics.density).toInt()

        val et = EditText(this).apply {
            setText(current.toString())
            setSelection(text.length)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "1～30，建议 3～7"
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(noteText(
                "每次同步会强制重拉「今天及往前共 N 天」的工资。" +
                    "过小可能漏掉当天晚些时候的新单；过大请求更多、更慢。"
            ))
            addView(et)
        }

        showSettingsPage(
            title = "工资强制刷新天数",
            content = box,
            actions = listOf(
                SettingsPageAction("取消") { true },
                SettingsPageAction("保存") {
                    val days = et.text.toString().toIntOrNull()
                    if (days == null || days !in 1..30) {
                        // 输入不合法时留在本页
                        Toast.makeText(this, "请输入 1～30 的整数", Toast.LENGTH_SHORT).show()
                        false
                    } else {
                        PrefManager.setSalaryForceRefreshDays(this, days)
                        Toast.makeText(this, "已保存为 $days 天（下次同步生效）", Toast.LENGTH_SHORT).show()
                        true
                    }
                }
            )
        )
    }

    /** 字体大小：现场作业 / 明日计划 / 工资 各设一个，可输入数字，也可点 － / ＋。 */
    private fun showFontSizePage() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val scopes = listOf("live" to "现场作业", "tomorrow" to "明日计划", "salary" to "工资")
        val inputs = mutableMapOf<String, EditText>()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(noteText(
                "数据展示字号，单位 sp，范围 ${PrefManager.MIN_FONT_SIZE}～${PrefManager.MAX_FONT_SIZE}，默认 ${PrefManager.DEFAULT_FONT_SIZE}。三个界面分别保存。"
            ))
        }

        scopes.asReversed().forEach { (scope, label) ->
            val et = EditText(this).apply {
                setText(PrefManager.getFontSize(this@SettingsDialogHost, scope).toString())
                setSelection(text.length)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                gravity = android.view.Gravity.CENTER
            }
            inputs[scope] = et
            fun step(delta: Int) {
                val cur = et.text.toString().toIntOrNull() ?: PrefManager.DEFAULT_FONT_SIZE
                et.setText((cur + delta).coerceIn(PrefManager.MIN_FONT_SIZE, PrefManager.MAX_FONT_SIZE).toString())
                et.setSelection(et.text.length)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(TextView(this@SettingsDialogHost).apply {
                    text = label
                    textSize = 15f
                    setTextColor(getColor(R.color.w_text_primary))
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(Button(this@SettingsDialogHost).apply {
                    text = "－"
                    setOnClickListener { step(-1) }
                }, LinearLayout.LayoutParams((52 * resources.displayMetrics.density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
                addView(et, LinearLayout.LayoutParams((64 * resources.displayMetrics.density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
                addView(Button(this@SettingsDialogHost).apply {
                    text = "＋"
                    setOnClickListener { step(1) }
                }, LinearLayout.LayoutParams((52 * resources.displayMetrics.density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            box.addView(row)
        }

        showSettingsPage(
            title = "字体大小",
            content = box,
            actions = listOf(
                SettingsPageAction("取消") { true },
                SettingsPageAction("恢复默认") {
                    scopes.forEach { (scope, _) ->
                        PrefManager.setFontSize(this, scope, PrefManager.DEFAULT_FONT_SIZE)
                        inputs[scope]?.setText(PrefManager.DEFAULT_FONT_SIZE.toString())
                    }
                    Toast.makeText(this, "已恢复默认 ${PrefManager.DEFAULT_FONT_SIZE}sp", Toast.LENGTH_SHORT).show()
                    onFontSizeChanged()
                    // 留在本页，输入框已更新为默认值
                    false
                },
                SettingsPageAction("保存") {
                    val values = mutableListOf<Pair<String, Int>>()
                    for ((scope, label) in scopes) {
                        val v = inputs[scope]?.text.toString().toIntOrNull()
                        if (v == null || v !in PrefManager.MIN_FONT_SIZE..PrefManager.MAX_FONT_SIZE) {
                            // 输入不合法时留在本页
                            Toast.makeText(
                                this,
                                "$label 请输入 ${PrefManager.MIN_FONT_SIZE}～${PrefManager.MAX_FONT_SIZE} 的整数",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@SettingsPageAction false
                        }
                        values.add(scope to v)
                    }
                    values.forEach { (scope, v) -> PrefManager.setFontSize(this, scope, v) }
                    Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
                    onFontSizeChanged()
                    true
                }
            )
        )
    }

    // ===== 实时页「实际文字配置」：船名 / 实际 / 计划 / 剩余 / 汇总 =====
    private val rtFields = listOf("ship" to "船名", "actual" to "实际", "plan" to "计划", "diff" to "剩余", "summary" to "汇总")

    private val rtPalette = listOf(
        "#FFFFFF", "#FFD54F", "#FFA726", "#FF7043", "#EF5350", "#EC407A",
        "#AB47BC", "#7E57C2", "#5C6BC0", "#42A5F5", "#26C6DA", "#26A69A",
        "#66BB6A", "#9CCC65", "#BDBDBD", "#78909C", "#37474F", "#000000"
    )

    private fun parseHexOrNull(hex: String?): Int? {
        if (hex.isNullOrBlank()) return null
        return try { Color.parseColor(hex) } catch (e: Exception) { null }
    }

    /** 入口：选择浅色 / 深色模式，再点某一项进三级取色页。浅、深两套分开保存。 */
    private fun showRealtimeTextColorPage() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        var editDark = ThemeUtils.isDarkMode(this)

        val rbLight = RadioButton(this).apply {
            id = View.generateViewId()
            text = "浅色模式"
            setTextColor(getColor(R.color.w_text_primary))
        }
        val rbDark = RadioButton(this).apply {
            id = View.generateViewId()
            text = "深色模式"
            setTextColor(getColor(R.color.w_text_primary))
        }
        val modeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(rbLight)
            addView(rbDark)
            check(if (editDark) rbDark.id else rbLight.id)
        }
        val rowsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(noteText(
                "设置实时页的文字颜色；浅色、深色模式分别保存。自定义颜色会覆盖该项的所有状态色（表头同步变化）。"
            ))
            addView(modeGroup)
            addView(rowsBox)
        }

        fun refreshRows() {
            rowsBox.removeAllViews()
            rtFields.asReversed().forEach { (field, label) ->
                val saved = PrefManager.getRealtimeTextColor(this, editDark, field)
                val savedColor = parseHexOrNull(saved)

                val swatch = View(this).apply {
                    val size = (28 * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(size, size)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 6 * density
                        setStroke(maxOf(1, density.toInt()), 0x66888888)
                        setColor(savedColor ?: Color.TRANSPARENT)
                    }
                }
                val name = TextView(this).apply {
                    text = label
                    textSize = 16f
                    setTextColor(getColor(R.color.w_text_primary))
                    layoutParams = LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginStart = (12 * density).toInt() }
                }
                val status = TextView(this).apply {
                    text = if (savedColor != null) saved else "默认"
                    textSize = 13f
                    setTextColor(getColor(R.color.w_text_secondary))
                }
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, (10 * density).toInt(), 0, (10 * density).toInt())
                    isClickable = true
                    isFocusable = true
                    background = getDrawable(android.R.drawable.list_selector_background)
                    addView(swatch)
                    addView(name)
                    addView(status)
                    setOnClickListener {
                        showRealtimeColorPickerPage(field, label, editDark) { refreshRows() }
                    }
                }
                rowsBox.addView(row)
            }
        }
        refreshRows()

        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            editDark = checkedId == rbDark.id
            refreshRows()
        }

        showSettingsPage(
            title = "实际文字配置",
            content = box,
            actions = listOf(
                SettingsPageAction("完成") { true }
            )
        )
    }

    /** 单项取色（三级页）：预设色板 + HEX 输入；可恢复默认；对比度过低时提示。 */
    private fun showRealtimeColorPickerPage(
        field: String,
        label: String,
        dark: Boolean,
        onDone: () -> Unit
    ) {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val modeName = if (dark) "深色" else "浅色"
        // 预览行底色与默认文字色（现场作业行底色 / 主文字色，浅深各一套）
        val bgColor = Color.parseColor(if (dark) "#101830" else "#F5F7FC")
        val defaultTextColor = Color.parseColor(if (dark) "#F4F7FF" else "#0F1B33")
        val saved = PrefManager.getRealtimeTextColor(this, dark, field)
        val isSummary = field == "summary"

        val preview = TextView(this).apply {
            text = "$label  1234"
            textSize = 20f
            gravity = android.view.Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, pad / 2, 0, pad / 2)
            setBackgroundColor(if (isSummary) parseHexOrNull(saved) ?: bgColor else bgColor)
            setTextColor(if (isSummary) defaultTextColor else parseHexOrNull(saved) ?: defaultTextColor)
        }

        val et = EditText(this).apply {
            hint = "#RRGGBB"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(saved ?: "")
            setSelection(text.length)
        }
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val raw = s?.toString()?.trim().orEmpty()
                val hex = if (raw.isNotEmpty() && !raw.startsWith("#")) "#$raw" else raw
                parseHexOrNull(hex)?.let { if (isSummary) preview.setBackgroundColor(it) else preview.setTextColor(it) }
            }
        })

        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val margin = (3 * density).toInt()
        rtPalette.chunked(6).forEach { chunk ->
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            chunk.forEach { hex ->
                val cell = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, (36 * density).toInt(), 1f)
                        .apply { setMargins(margin, margin, margin, margin) }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 8 * density
                        setStroke(maxOf(1, density.toInt()), 0x66888888)
                        setColor(Color.parseColor(hex))
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { et.setText(hex); et.setSelection(et.text.length) }
                }
                line.addView(cell)
            }
            grid.addView(line)
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(noteText("预览背景为${modeName}模式的行底色"))
            addView(preview)
            addView(grid)
            addView(et)
        }

        showSettingsPage(
            title = "${label}颜色（${modeName}模式）",
            content = box,
            actions = listOf(
                SettingsPageAction("取消") { true },
                SettingsPageAction("恢复默认") {
                    PrefManager.saveRealtimeTextColor(this, dark, field, null)
                    onRealtimeColorChanged()
                    onDone()
                    true
                },
                SettingsPageAction("保存") {
                    val raw = et.text.toString().trim()
                    val hex = if (raw.isNotEmpty() && !raw.startsWith("#")) "#$raw" else raw
                    val ok = Regex("^#[0-9A-Fa-f]{6}$").matches(hex)
                    val color = if (ok) Color.parseColor(hex) else null
                    if (color == null) {
                        // 输入不合法时留在本页
                        Toast.makeText(this, "请输入 6 位十六进制颜色，如 #FF9800", Toast.LENGTH_SHORT).show()
                        false
                    } else {
                        if (ColorUtils.calculateContrast(color, if (isSummary) defaultTextColor else bgColor) < 3.0) {
                            Toast.makeText(this, "该颜色在${modeName}背景上对比度偏低，可能不易看清", Toast.LENGTH_LONG).show()
                        }
                        PrefManager.saveRealtimeTextColor(this, dark, field, hex.uppercase())
                        onRealtimeColorChanged()
                        onDone()
                        true
                    }
                }
            )
        )
    }
}
