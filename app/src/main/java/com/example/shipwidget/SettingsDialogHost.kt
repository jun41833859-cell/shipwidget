package com.example.shipwidget

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils

/**
 * 设置对话框的公共宿主：主程序 [MainActivity] 和 widget 弹出的 [WidgetSettingsActivity] 共用同一套设置弹窗。
 *
 * 所有弹窗都用 [showTracked] 显示：同时打开的弹窗全部关闭时回调 [onSettingsDialogsClosed]，
 * 透明的 [WidgetSettingsActivity] 据此自动退出，不会留下空白界面。
 */
abstract class SettingsDialogHost : AppCompatActivity() {

    private val shownDialogs = mutableListOf<android.app.AlertDialog>()
    private var hostDestroyed = false

    /** 所有设置弹窗都已关闭（含「设置」列表弹窗切换到子弹窗的过程中不会触发）。 */
    protected open fun onSettingsDialogsClosed() {}

    /** 勾选「码头显示」并确定后回调；主程序界面在这里刷新列表。 */
    protected open fun onPortSettingsChanged() {}

    /** 修改「字体大小」并保存后回调；主程序界面在这里按新字号重绘当前页。 */
    protected open fun onFontSizeChanged() {}

    /** 修改「实际文字配置」颜色并保存/恢复默认后回调；主程序界面在这里重绘现场作业。 */
    protected open fun onRealtimeColorChanged() {}

    protected fun android.app.AlertDialog.showTracked() {
        shownDialogs.add(this)
        setOnDismissListener {
            shownDialogs.remove(this)
            if (shownDialogs.isEmpty() && !hostDestroyed) onSettingsDialogsClosed()
        }
        show()
    }

    protected fun android.app.AlertDialog.Builder.showTracked() {
        create().showTracked()
    }

    override fun onDestroy() {
        hostDestroyed = true
        shownDialogs.toList().forEach { try { it.dismiss() } catch (e: Exception) {} }
        super.onDestroy()
    }

    // 设置弹窗：勾选显示哪些码头
    /** 设置入口：码头显示 / 工资账号。 */
    /** 供 App 右侧设置面板直接打开某一项设置。 */
    protected fun showSettingItem(index: Int) {
        when (index) {
            0 -> showPortSettingsDialog()
            1 -> showSalaryAccountDialog()
            2 -> showForceRefreshDaysDialog()
            3 -> showRealtimeTextColorDialog()
            4 -> showFontSizeDialog()
        }
    }

    protected fun showSettingsDialog() {
        android.app.AlertDialog.Builder(this)
            .setTitle("设置")
            .setItems(
                arrayOf(
                    "码头显示设置",
                    "工资账号设置",
                    "工资强制刷新天数",
                    "实际文字配置",
                    "字体大小"
                )
            ) { _, which ->
                when (which) {
                    0 -> showPortSettingsDialog()
                    1 -> showSalaryAccountDialog()
                    2 -> showForceRefreshDaysDialog()
                    3 -> showRealtimeTextColorDialog()
                    4 -> showFontSizeDialog()
                }
            }
            .showTracked()
    }
    /** 工资账号：OPENID / UNIONID / 站点编号。仅保存在本机，不上传、不备份。 */
    private fun showSalaryAccountDialog() {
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
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(this@SettingsDialogHost).apply {
                text = "账号只保存在本机，不会上传，也不参与云备份。"
                textSize = 12f
            })
            addView(etOpen)
            addView(etUnion)
            addView(etStation)
        }

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("工资账号")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNeutralButton("清除", null)
            .setNegativeButton("取消", null)
            .create()

        // 校验不通过时保持对话框打开：自己接管按钮点击，避免默认点击后自动关闭
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val o = etOpen.text.toString()
                val u = etUnion.text.toString()
                val s = etStation.text.toString()
                val error = SalaryCredentials.validate(o, u, s)
                if (error != null) {
                    Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                SalaryCredentials.save(this, o, u, s)
                PrefManager.saveSalaryLastError(this, "")
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                SalaryCredentials.clear(this)
                Toast.makeText(this, "已清除", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.showTracked()
    }

    /**
     * 码头显示设置：两个页面分别设置。
     * 现场作业页勾选码头名；明日计划页勾选区域（太仓/临港/外六，默认全选）。
     * 点「确定」时两页一起保存。
     */
    private fun showPortSettingsDialog() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()

        // 现场作业页
        val portNames = PrefManager.getApiData(this)?.data?.mapNotNull { it.pamDesc } ?: emptyList()
        val enabledPorts = PrefManager.getEnabledPorts(this) ?: portNames.toSet()
        val liveChecks = portNames.map { name ->
            CheckBox(this).apply { text = name; isChecked = name in enabledPorts }
        }
        val livePage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (liveChecks.isEmpty()) {
                addView(TextView(this@SettingsDialogHost).apply {
                    text = "暂无码头数据，请先刷新现场作业"
                    textSize = 14f
                })
            } else {
                liveChecks.forEach { addView(it) }
            }
        }

        // 明日计划页
        val areas = listOf(NextDayPlanArea.TAICANG, NextDayPlanArea.LINGANG, NextDayPlanArea.OTHER)
        val enabledAreas = PrefManager.getEnabledTomorrowAreas(this) ?: areas.map { it.key }.toSet()
        val areaChecks = areas.map { area ->
            CheckBox(this).apply { text = area.label; isChecked = area.key in enabledAreas }
        }
        val tomorrowPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            areaChecks.forEach { addView(it) }
        }

        val rbLive = RadioButton(this).apply { id = View.generateViewId(); text = "现场作业" }
        val rbTomorrow = RadioButton(this).apply { id = View.generateViewId(); text = "明日计划" }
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
            setPadding(pad, pad / 2, pad, 0)
            addView(pageGroup)
            addView(livePage)
            addView(tomorrowPage)
        }

        android.app.AlertDialog.Builder(this)
            .setTitle("码头显示设置")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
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
            }
            .setNegativeButton("取消", null)
            .showTracked()
    }

    /** 近 N 天强制重查：当天晚出的新单，在 N 天内点刷新仍会重新拉取。 */
    private fun showForceRefreshDaysDialog() {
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
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(this@SettingsDialogHost).apply {
                text = "每次同步会强制重拉「今天及往前共 N 天」的工资。" +
                        "过小可能漏掉当天晚些时候的新单；过大请求更多、更慢。"
                textSize = 12f
            })
            addView(et)
        }

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("工资强制刷新天数")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val days = et.text.toString().toIntOrNull()
                if (days == null || days !in 1..30) {
                    Toast.makeText(this, "请输入 1～30 的整数", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                PrefManager.setSalaryForceRefreshDays(this, days)
                Toast.makeText(this, "已保存为 $days 天（下次同步生效）", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.showTracked()
    }

    /** 字体大小：现场作业 / 明日计划 / 工资 各设一个，可输入数字，也可点 － / ＋。 */
    private fun showFontSizeDialog() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val scopes = listOf("live" to "现场作业", "tomorrow" to "明日计划", "salary" to "工资")
        val inputs = mutableMapOf<String, EditText>()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(this@SettingsDialogHost).apply {
                text = "数据展示字号，单位 sp，范围 ${PrefManager.MIN_FONT_SIZE}～${PrefManager.MAX_FONT_SIZE}，默认 ${PrefManager.DEFAULT_FONT_SIZE}。三个界面分别保存。"
                textSize = 12f
            })
        }

        scopes.forEach { (scope, label) ->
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

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("字体大小")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNeutralButton("恢复默认", null)
            .setNegativeButton("取消", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val values = scopes.map { (scope, label) ->
                    val v = inputs[scope]?.text.toString().toIntOrNull()
                    if (v == null || v !in PrefManager.MIN_FONT_SIZE..PrefManager.MAX_FONT_SIZE) {
                        Toast.makeText(this, "$label 请输入 ${PrefManager.MIN_FONT_SIZE}～${PrefManager.MAX_FONT_SIZE} 的整数", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    scope to v
                }
                values.forEach { (scope, v) -> PrefManager.setFontSize(this, scope, v) }
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
                onFontSizeChanged()
                dialog.dismiss()
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                scopes.forEach { (scope, _) ->
                    PrefManager.setFontSize(this, scope, PrefManager.DEFAULT_FONT_SIZE)
                    inputs[scope]?.setText(PrefManager.DEFAULT_FONT_SIZE.toString())
                }
                Toast.makeText(this, "已恢复默认 ${PrefManager.DEFAULT_FONT_SIZE}sp", Toast.LENGTH_SHORT).show()
                onFontSizeChanged()
            }
        }
        dialog.showTracked()
    }

    // ===== 实时页「实际文字配置」：船名 / 实际 / 计划 / 剩余 =====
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

    /** 入口：选择浅色 / 深色模式，再点某一项修改颜色。浅、深两套分开保存。 */
    private fun showRealtimeTextColorDialog() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        var editDark = ThemeUtils.isDarkMode(this)

        val rbLight = RadioButton(this).apply { id = View.generateViewId(); text = "浅色模式" }
        val rbDark = RadioButton(this).apply { id = View.generateViewId(); text = "深色模式" }
        val modeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(rbLight)
            addView(rbDark)
            check(if (editDark) rbDark.id else rbLight.id)
        }
        val rowsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(this@SettingsDialogHost).apply {
                text = "设置实时页的文字颜色；浅色、深色模式分别保存。自定义颜色会覆盖该项的所有状态色（表头同步变化）。"
                textSize = 12f
            })
            addView(modeGroup)
            addView(rowsBox)
        }

        fun refreshRows() {
            rowsBox.removeAllViews()
            rtFields.forEach { (field, label) ->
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
                    layoutParams = LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginStart = (12 * density).toInt() }
                }
                val status = TextView(this).apply {
                    text = if (savedColor != null) saved else "默认"
                    textSize = 13f
                }
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, (10 * density).toInt(), 0, (10 * density).toInt())
                    addView(swatch)
                    addView(name)
                    addView(status)
                    setOnClickListener {
                        showRealtimeColorPicker(field, label, editDark) { refreshRows() }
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

        android.app.AlertDialog.Builder(this)
            .setTitle("实际文字配置")
            .setView(box)
            .setPositiveButton("完成", null)
            .showTracked()
    }

    /** 单项取色：预设色板 + HEX 输入；可恢复默认；对比度过低时提示。 */
    private fun showRealtimeColorPicker(
        field: String,
        label: String,
        dark: Boolean,
        onDone: () -> Unit
    ) {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val modeName = if (dark) "深色" else "浅色"
        // 预览行底色与默认文字色（原 WidgetTheme 的 BG_ROW_ODD / TEXT_PRIMARY）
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
                    setOnClickListener { et.setText(hex); et.setSelection(et.text.length) }
                }
                line.addView(cell)
            }
            grid.addView(line)
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(TextView(this@SettingsDialogHost).apply {
                text = "预览背景为${modeName}模式的行底色"
                textSize = 12f
            })
            addView(preview)
            addView(grid)
            addView(et)
        }

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("${label}颜色（${modeName}模式）")
            .setView(box)
            .setPositiveButton("保存", null)
            .setNeutralButton("恢复默认", null)
            .setNegativeButton("取消", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = et.text.toString().trim()
                val hex = if (raw.isNotEmpty() && !raw.startsWith("#")) "#$raw" else raw
                val ok = Regex("^#[0-9A-Fa-f]{6}$").matches(hex)
                val color = if (ok) Color.parseColor(hex) else null
                if (color == null) {
                    Toast.makeText(this, "请输入 6 位十六进制颜色，如 #FF9800", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (ColorUtils.calculateContrast(color, if (isSummary) defaultTextColor else bgColor) < 3.0) {
                    Toast.makeText(this, "该颜色在${modeName}背景上对比度偏低，可能不易看清", Toast.LENGTH_LONG).show()
                }
                PrefManager.saveRealtimeTextColor(this, dark, field, hex.uppercase())
                onRealtimeColorChanged()
                onDone()
                dialog.dismiss()
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                PrefManager.saveRealtimeTextColor(this, dark, field, null)
                onRealtimeColorChanged()
                onDone()
                dialog.dismiss()
            }
        }
        dialog.showTracked()
    }
}
