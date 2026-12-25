package com.example.shipwidget

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.YearMonth
import java.util.*

class MainActivity : SettingsDialogHost() {

    companion object {
        // App 本身没有 widgetId；沿用原工资/明日计划的数据结构时使用固定实例键。
        private const val APP_INSTANCE_ID = 0
        private const val MODE_LIVE = 0
        private const val MODE_TOMORROW = 1
        private const val MODE_SALARY = 2
    }

    private lateinit var root: View
    private lateinit var spinnerFilter: Spinner
    private lateinit var llContent: LinearLayout
    private lateinit var tvLastUpdate: TextView
    private lateinit var tvStatus: TextView
    private lateinit var pullToRefresh: PullToRefreshLayout
    private lateinit var appHeader: View
    private lateinit var allControls: View
    private lateinit var tomorrowControls: View
    private lateinit var bottomNav: View
    private lateinit var settingsOverlay: View
    private lateinit var settingsPanel: View
    private lateinit var settingsTitle: TextView
    private lateinit var settingsList: View
    private lateinit var settingsDetailScroll: ScrollView
    private lateinit var settingsDetailContent: LinearLayout
    private lateinit var settingsActionBar: LinearLayout

    /** 设置抽屉内的一页二级页；栈为空时显示一级设置列表。 */
    private class SettingsPage(
        val title: String,
        val content: View,
        val actions: List<SettingsPageAction>
    )

    private val settingsPageStack = mutableListOf<SettingsPage>()
    private var settingsPageAnimating = false
    private var settingsPanelAnimating = false

    /** 设置抽屉打开时接管系统返回：二级页逐级退回，一级列表时关闭抽屉。 */
    private val settingsBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = onSettingsBack()
    }

    private var allPortNames = listOf<String>()
    private var currentFilter = "全部"
    private var isUpdatingSpinner = false
    private var isUpdatingAreaSpinner = false
    private var isRefreshing = false
    private var currentMode = MODE_LIVE
    private var lastRenderSignature: String? = null
    private var salaryMonth: YearMonth? = null
    private var selectedSalaryDate: String? = null
    // 当前月工资数据缓存：点日期只用缓存同步重绘，不再异步查库，避免内容先塌陷再恢复的抖动。
    private var salaryCacheMonth: YearMonth? = null
    private var salaryCacheDays: List<SalaryDayTotal> = emptyList()
    private var salaryCacheItems: Map<String, List<SalaryItemEntity>> = emptyMap()
    private var salaryCacheDirty = true

    // 现场作业点击船舶展开的靠离泊行（同一时间只展开一艘，5 秒后自动收起）
    // 现场作业刷新结果在顶部状态行显示 5 秒后自动消失。
    private val statusHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val clearStatusRunnable = Runnable { tvStatus.text = "" }

    private var expandedBerthRow: View? = null
    private var expandedBerthView: View? = null
    private val berthHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val collapseBerthRunnable = Runnable { collapseBerthTime() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        setContentView(R.layout.activity_main)
        root = findViewById(R.id.root_layout)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(0, bars.top, 0, bars.bottom)
            // 键盘弹起时把设置抽屉整体上推，二级页底部操作栏不被键盘遮住。
            if (::settingsOverlay.isInitialized) {
                settingsOverlay.setPadding(0, 0, 0, (ime.bottom - bars.bottom).coerceAtLeast(0))
            }
            insets
        }
        ViewCompat.requestApplyInsets(root)
        applySystemBarStyle()

        spinnerFilter = findViewById(R.id.spinner_filter)
        llContent = findViewById(R.id.ll_main_content)
        tvLastUpdate = findViewById(R.id.tv_last_update)
        tvStatus = findViewById(R.id.tv_status)
        tvStatus.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                tvStatus.visibility = if (s.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        pullToRefresh = findViewById(R.id.pull_to_refresh)
        appHeader = findViewById(R.id.app_header)
        allControls = findViewById(R.id.all_controls)
        tomorrowControls = findViewById(R.id.tomorrow_controls)
        bottomNav = findViewById(R.id.bottom_nav)
        settingsOverlay = findViewById(R.id.settings_overlay)
        settingsPanel = findViewById(R.id.settings_panel)
        settingsTitle = findViewById(R.id.settings_title)
        settingsList = findViewById(R.id.settings_list)
        settingsDetailScroll = findViewById(R.id.settings_detail_scroll)
        settingsDetailContent = findViewById(R.id.settings_detail_content)
        settingsActionBar = findViewById(R.id.settings_action_bar)
        onBackPressedDispatcher.addCallback(this, settingsBackCallback)
        ViewCompat.requestApplyInsets(root)

        findViewById<Button>(R.id.btn_live_refresh).setOnClickListener { refreshCurrentMode() }
        findViewById<Button>(R.id.btn_tomorrow_refresh).setOnClickListener { refreshCurrentMode() }

        val areaSpinner = findViewById<Spinner>(R.id.spinner_tomorrow_area)
        val areaNames = NextDayPlanArea.values().map { it.label }
        areaSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, areaNames).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        areaSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                if (!isUpdatingAreaSpinner && position in NextDayPlanArea.values().indices && currentMode == MODE_TOMORROW) {
                    PrefManager.saveNextDayArea(this@MainActivity, APP_INSTANCE_ID, NextDayPlanArea.values()[position].key)
                    renderTomorrow()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }

        spinnerFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                if (isUpdatingSpinner || pos !in allPortNames.indices || currentMode != MODE_LIVE) return
                val newFilter = allPortNames[pos]
                if (newFilter == currentFilter) return
                currentFilter = newFilter
                renderLive()
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }

        findViewById<TextView>(R.id.nav_live).setOnClickListener { switchMode(MODE_LIVE) }
        findViewById<TextView>(R.id.nav_tomorrow).setOnClickListener { switchMode(MODE_TOMORROW) }
        findViewById<TextView>(R.id.nav_salary).setOnClickListener { switchMode(MODE_SALARY) }

        findViewById<TextView>(R.id.btn_settings).setOnClickListener { openSettingsPanel() }
        findViewById<ImageButton>(R.id.btn_settings_back).setOnClickListener { onSettingsBack() }
        // 左侧灰色区域只在一级列表时关闭抽屉；二级页时点击不做任何事，防止误触丢修改。
        findViewById<View>(R.id.settings_scrim).setOnClickListener {
            if (settingsPageStack.isEmpty()) closeSettingsPanel()
        }

        findViewById<TextView>(R.id.setting_port).setOnClickListener { openSettingItem(0) }
        findViewById<TextView>(R.id.setting_salary_account).setOnClickListener { openSettingItem(1) }
        findViewById<TextView>(R.id.setting_salary_days).setOnClickListener { openSettingItem(2) }
        findViewById<TextView>(R.id.setting_realtime_color).setOnClickListener { openSettingItem(3) }
        findViewById<TextView>(R.id.setting_font_size).setOnClickListener { openSettingItem(4) }

        pullToRefresh.setOnRefreshListener { refreshCurrentMode(fromPull = true) }
        switchMode(MODE_LIVE, initial = true)
    }

    override fun onResume() {
        super.onResume()
        if (::root.isInitialized) {
            applySystemBarStyle()
            updateBottomSelection()
        }
        // 只在数据或相关设置变化时重渲染，避免每次回到前台都全量重建列表。
        if (::llContent.isInitialized && settingsOverlay.visibility != View.VISIBLE &&
            renderSignature() != lastRenderSignature
        ) {
            renderCurrentMode()
        }
    }

    override fun onDestroy() {
        berthHandler.removeCallbacks(collapseBerthRunnable)
        statusHandler.removeCallbacks(clearStatusRunnable)
        navColorAnimations.values.forEach { it.cancel() }
        navColorAnimations.clear()
        super.onDestroy()
    }

    override fun onPortSettingsChanged() {
        renderCurrentMode()
    }

    override fun onFontSizeChanged() {
        if (::llContent.isInitialized) renderCurrentMode()
    }

    override fun onRealtimeColorChanged() {
        if (::llContent.isInitialized && currentMode != MODE_SALARY) renderCurrentMode()
    }

    /** 「实际文字配置」自定义色；未设置或解析失败返回 null，表示用默认色。 */
    private fun realtimeColor(field: String): Int? =
        PrefManager.getRealtimeTextColor(this, isDarkUi(), field)
            ?.let { runCatching { Color.parseColor(it) }.getOrNull() }

    /** 当前界面的数据字号（sp）；三个界面各设一个，默认 13。 */
    private fun fontSizeFor(mode: Int = currentMode): Int = PrefManager.getFontSize(
        this,
        when (mode) {
            MODE_TOMORROW -> "tomorrow"
            MODE_SALARY -> "salary"
            else -> "live"
        }
    )

    private fun switchMode(mode: Int, initial: Boolean = false) {
        if (!initial && currentMode == mode) return
        currentMode = mode
        val title = findViewById<TextView>(R.id.tv_title)
        title.text = when (mode) {
            MODE_TOMORROW -> "📅 明日计划"
            MODE_SALARY -> "💰 工资"
            else -> "🚢 现场作业"
        }
        pullToRefresh.holdRefreshSeparation = mode == MODE_LIVE || mode == MODE_TOMORROW
        updateBottomSelection(animate = !initial)
        renderCurrentMode()
    }

    private fun isDarkUi(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun applySystemBarStyle() {
        // 透明系统栏由根布局背景着色，兼容 Edge-to-Edge。
            val bg = getColor(R.color.w_bg_root)
            root.setBackgroundColor(bg)
            window.navigationBarColor = bg
            WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = !isDarkUi()
            isAppearanceLightNavigationBars = !isDarkUi()
        }
    }

    private fun navBackground(color: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = 40.dp().toFloat()
        setColor(color)
    }

    private val navColorAnimations = mutableMapOf<Int, android.animation.ValueAnimator>()

    private fun updateBottomSelection(animate: Boolean = false) {
        val dark = isDarkUi()
        val normal = Color.parseColor(if (dark) "#E5E7EB" else "#202124")
        val accent = Color.parseColor(if (dark) "#83A6FF" else "#4778EF")
        val selectedBg = Color.parseColor(if (dark) "#29364F" else "#E9EDFC")
        bottomNav.background = navBackground(Color.parseColor(if (dark) "#25282E" else "#FFFFFF"))
        val ids = listOf(R.id.nav_live, R.id.nav_tomorrow, R.id.nav_salary, R.id.btn_settings)
        val indicators = listOf(R.id.indicator_live, R.id.indicator_tomorrow, R.id.indicator_salary)
        ids.forEachIndexed { index, id ->
            val label = findViewById<TextView>(id)
            val selected = index == currentMode
            val color = if (selected) accent else normal
            val wasSelected = label.isSelected
            label.isSelected = selected
            label.setTypeface(android.graphics.Typeface.DEFAULT, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            // 图标和文字仅改变颜色，不参与背景缩放。
            navColorAnimations.remove(id)?.cancel()
            fun applyColor(value: Int) {
                label.setTextColor(value)
                label.compoundDrawables.forEach { it?.mutate()?.setTint(value) }
            }
            if (animate && label.currentTextColor != color) {
                val animator = android.animation.ValueAnimator.ofObject(
                    android.animation.ArgbEvaluator(), label.currentTextColor, color
                )
                animator.duration = 180L
                animator.addUpdateListener { applyColor(it.animatedValue as Int) }
                navColorAnimations[id] = animator
                animator.start()
            } else {
                applyColor(color)
            }
            if (index < indicators.size) {
                val indicator = findViewById<View>(indicators[index])
                indicator.animate().cancel()
                indicator.background = navBackground(selectedBg)
                val targetScale = if (selected) 1f else 0.4f
                val targetAlpha = if (selected) 1f else 0f
                if (!animate) {
                    indicator.scaleX = targetScale
                    indicator.scaleY = targetScale
                    indicator.alpha = targetAlpha
                } else if (selected || wasSelected || indicator.alpha > 0f) {
                    // 快速切换时从当前动画进度继续，避免背景跳变。
                    indicator.animate()
                        .scaleX(targetScale)
                        .scaleY(targetScale)
                        .alpha(targetAlpha)
                        .setDuration(if (selected) 240L else 150L)
                        .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
                        .start()
                }
            }
        }
    }

    /** 当前页渲染所依赖的数据/设置指纹（只读轻量偏好，不解析整表 JSON）。 */
    private fun renderSignature(): String = listOf(
        currentMode.toString(),
        PrefManager.getLastUpdate(this),
        PrefManager.getDayPlanLastOk(this),
        PrefManager.getSalaryLastSyncMs(this).toString(),
        fontSizeFor(MODE_LIVE).toString(),
        fontSizeFor(MODE_TOMORROW).toString(),
        fontSizeFor(MODE_SALARY).toString(),
        PrefManager.getEnabledPorts(this)?.sorted()?.joinToString(",") ?: "all",
        currentFilter,
        PrefManager.getEnabledTomorrowAreas(this)?.sorted()?.joinToString(",") ?: "all",
        PrefManager.isSalaryHidden(this, APP_INSTANCE_ID).toString(),
        PrefManager.getSalaryQuery(this, APP_INSTANCE_ID).label()
    ).joinToString("|")

    private fun renderCurrentMode() {
        lastRenderSignature = renderSignature()
        when (currentMode) {
            MODE_TOMORROW -> renderTomorrow()
            MODE_SALARY -> renderSalary()
            else -> renderLive()
        }
    }

    private fun refreshCurrentMode(fromPull: Boolean = false) {
        if (isRefreshing) return
        isRefreshing = true
        statusHandler.removeCallbacks(clearStatusRunnable)
        tvStatus.text = when (currentMode) {
            MODE_SALARY -> "正在同步工资…"
            else -> "" // 现场作业/明日计划刷新中由下拉分离区域显示「正在刷新数据」
        }
        lifecycleScope.launch {
            try {
                when (currentMode) {
                    MODE_TOMORROW -> refreshTomorrow()
                    MODE_SALARY -> refreshSalary()
                    else -> refreshLive()
                }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    tvStatus.text = "刷新失败：${e.message ?: "请重试"}"
                }
            } finally {
                isRefreshing = false
                salaryCacheDirty = true
                renderCurrentMode()
                if (fromPull) pullToRefresh.finishRefresh()
                // 现场作业/明日计划刷新结果在顶部状态行显示 5 秒后自动消失（成功/失败都一样）。
                if (currentMode != MODE_SALARY && tvStatus.text.isNotBlank()) {
                    statusHandler.removeCallbacks(clearStatusRunnable)
                    statusHandler.postDelayed(clearStatusRunnable, 5_000L)
                }
            }
        }
    }

    private suspend fun refreshLive() {
        val response = ShipRepository.fetchData(ShipRepository.API_UUID)
        if (response != null) {
            PrefManager.saveApiData(this, response)
            val time = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date())
            PrefManager.saveLastUpdate(this, time)
            tvStatus.text = "刷新成功"
        } else {
            tvStatus.text = ShipRepository.lastFailure?.kind?.hint ?: "网络错误，请重试"
        }
    }

    private suspend fun refreshTomorrow() {
        val response = NextDayPlanRepository.fetch(this)
        if (response != null) {
            PrefManager.saveNextDayPlanResponse(this, response)
            PrefManager.setDayPlanFailed(this, false)
            val time = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date())
            PrefManager.saveDayPlanLastOk(this, time)
            tvStatus.text = "刷新成功"
        } else {
            PrefManager.setDayPlanFailed(this, true)
            tvStatus.text = "明日计划刷新失败，保留上次数据"
        }
    }

    private suspend fun refreshSalary() {
        val query = PrefManager.getSalaryQuery(this, APP_INSTANCE_ID)
        val result = when (query.type) {
            SalaryQueryType.MONTH -> {
                val month = runCatching { YearMonth.parse(query.value) }.getOrNull() ?: YearMonth.now()
                SalaryRepository.syncMonth(this, month)
            }
            SalaryQueryType.DAY -> {
                val day = runCatching { LocalDate.parse(query.value) }.getOrNull() ?: LocalDate.now()
                SalaryRepository.syncRange(this, day, day)
            }
            SalaryQueryType.ALL -> SalaryRepository.syncCurrentWindow(this)
        }
        val now = System.currentTimeMillis()
        if (result.aborted) {
            PrefManager.saveSalaryLastError(this, result.abortReason.orEmpty())
            tvStatus.text = result.abortReason ?: "工资同步失败"
        } else if (result.failedDates.isNotEmpty()) {
            PrefManager.saveSalaryLastError(this, "有 ${result.failedDates.size} 天同步失败")
            tvStatus.text = "工资同步完成，但有 ${result.failedDates.size} 天失败"
        } else if (!result.skippedBecauseRunning) {
            PrefManager.saveSalaryLastSync(this, SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date()), now)
            PrefManager.saveSalaryLastError(this, "")
            tvStatus.text = if (result.requested == 0) "暂无需要同步的数据" else "工资同步成功"
        } else {
            tvStatus.text = "已有工资同步任务正在运行"
        }
    }

    private fun renderLive() {
        // 现场作业不再显示标题行和码头/刷新控制行，表格直接贴顶，空出位置为根布局背景。
        appHeader.visibility = View.GONE
        allControls.visibility = View.GONE
        tomorrowControls.visibility = View.GONE
        tvLastUpdate.text = "更新 ${PrefManager.getLastUpdate(this)}"
        collapseBerthTime()
        llContent.removeAllViews()
        val response = PrefManager.getApiData(this)
        if (response == null) {
            tvStatus.text = "暂无数据，下拉刷新"
            updateFilter(emptyList())
            addEmptyRow("暂无数据，下拉刷新")
            return
        }
        val ports = response.data ?: emptyList()
        val names = listOf("全部") + ports.mapNotNull { it.pamDesc }.distinct()
        updateFilter(names)
        if (!isRefreshing && (tvStatus.text.isNullOrBlank() || tvStatus.text == "暂无数据，下拉刷新")) tvStatus.text = ""
        renderLiveRows(response, PrefManager.getEnabledPorts(this))
    }

    private fun updateFilter(names: List<String>) {
        if (names == allPortNames && spinnerFilter.adapter != null) return
        allPortNames = names
        val safe = if (names.isEmpty()) listOf("全部") else names
        if (currentFilter !in safe) currentFilter = "全部"
        isUpdatingSpinner = true
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, safe)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerFilter.adapter = adapter
        spinnerFilter.setSelection(safe.indexOf(currentFilter).coerceAtLeast(0), false)
        isUpdatingSpinner = false
    }

    private fun renderLiveRows(response: ShipApiResponse, enabledPorts: Set<String>?) {
        val inflater = layoutInflater
        val ports = response.data ?: emptyList()
        val visiblePorts = ports.filter { port ->
            val enabled = enabledPorts == null || port.pamDesc in enabledPorts
            val filtered = currentFilter == "全部" || port.pamDesc == currentFilter
            enabled && filtered
        }
        val portLabel = visiblePorts.mapNotNull { it.pamDesc }.distinct().joinToString("·")
        findViewById<TextView>(R.id.tv_current_port).text = if (portLabel.isBlank()) "" else "📍 $portLabel"
        if (visiblePorts.isEmpty()) {
            addEmptyRow("该码头暂无作业数据")
            return
        }
        val liveFont = fontSizeFor(MODE_LIVE)
        val header = inflater.inflate(R.layout.main_row_header, llContent, false)
        header.layoutParams = header.layoutParams.apply {
            height = (32f * liveFont / PrefManager.DEFAULT_FONT_SIZE * resources.displayMetrics.density + 0.5f).toInt()
        }
        fun applyHeaderFont(view: View) {
            if (view is TextView) view.textSize = (liveFont - 1).toFloat()
            if (view is ViewGroup) for (i in 0 until view.childCount) applyHeaderFont(view.getChildAt(i))
        }
        applyHeaderFont(header)
        // 列宽随字号等比缩放，避免大字号下表头和数字被挤压。
        listOf(R.id.tv_header_ship to 92, R.id.tv_header_op to 52).forEach { (id, baseDp) ->
            val v = header.findViewById<View>(id)
            v.layoutParams = v.layoutParams.apply {
                width = (baseDp.toFloat() * liveFont / PrefManager.DEFAULT_FONT_SIZE).toInt().dp()
            }
        }
        // 「实际文字配置」自定义色：有设置才覆盖默认色，表头同步变色。
        val shipColor = realtimeColor("ship")
        val actualColor = realtimeColor("actual")
        val planColor = realtimeColor("plan")
        val diffColor = realtimeColor("diff")
        shipColor?.let { header.findViewById<TextView>(R.id.tv_header_ship).setTextColor(it) }
        planColor?.let { header.findViewById<TextView>(R.id.tv_header_plan).setTextColor(it) }
        actualColor?.let { header.findViewById<TextView>(R.id.tv_header_actual).setTextColor(it) }
        diffColor?.let { header.findViewById<TextView>(R.id.tv_header_remaining).setTextColor(it) }
        llContent.addView(header)
        visiblePorts.forEach { port ->
            val byBerth = (port.statisticsList ?: emptyList()).groupBy { it.vbtDesc ?: "未知泊位" }
            byBerth.forEach { (berth, ships) ->
                fun num(v: String?): Int = v?.replace(",", "")?.replace("吨", "")?.replace("辆", "")?.substringBefore("+")?.trim()?.toDoubleOrNull()?.toInt() ?: 0
                // 同一泊位、同一船名合并为一行：只显示船名，数字不相加，
                // 不同作业上下排列；两项作业时行高为普通行的 1.7 倍（44dp -> 75dp）。
                val byShip = ships.groupBy { (it.spmVvyDesc ?: "未知船舶").substringBefore("/").trim() }
                byShip.forEach { (shipName, group) ->
                    val row = inflater.inflate(R.layout.main_row_ship, llContent, false)
                    val baseHeightDp = if (group.size > 1) 58 + (group.size - 2) * 24 else 40
                    row.layoutParams = row.layoutParams.apply {
                        height = (baseHeightDp.toFloat() * liveFont / PrefManager.DEFAULT_FONT_SIZE *
                            resources.displayMetrics.density + 0.5f).toInt()
                    }
                    row.findViewById<TextView>(R.id.tv_berth).apply {
                        text = if (berth.length > 2) berth.substring(0, 2) else berth
                        textSize = (liveFont - 1).toFloat()
                    }
                    row.findViewById<TextView>(R.id.tv_ship_name).apply {
                        shipColor?.let { setTextColor(it) }
                        text = shipName
                        textSize = liveFont.toFloat()
                        layoutParams = layoutParams.apply {
                            width = (92f * liveFont / PrefManager.DEFAULT_FONT_SIZE).toInt().dp()
                        }
                    }
                    val opsBox = row.findViewById<LinearLayout>(R.id.ll_ship_ops)
                    group.forEach { ship ->
                        val opRow = inflater.inflate(R.layout.main_row_ship_op, opsBox, false)
                        opRow.findViewById<TextView>(R.id.tv_op_type).apply {
                            text = if (ship.operateTypeDesc == "卸") "⬇ 卸" else "⬆ 装"
                            textSize = (liveFont - 1).toFloat()
                        }
                        fun strip(v: String?): String = v?.substringBefore("+")?.trim() ?: "0"
                        opRow.findViewById<TextView>(R.id.tv_actual).apply {
                            textSize = (liveFont - 1).toFloat()
                            text = strip(ship.actualLoadAndUnloadNum)
                            // 自定义色覆盖服务端红绿状态色；未设置时用服务端色。
                            setTextColor(actualColor ?: runCatching { Color.parseColor(ship.colorValue ?: "#0F1B33") }.getOrDefault(Color.parseColor("#0F1B33")))
                        }
                        opRow.findViewById<TextView>(R.id.tv_plan).apply {
                            planColor?.let { setTextColor(it) }
                            text = strip(ship.planLoadAndUnloadNum)
                            textSize = (liveFont - 2).toFloat()
                        }
                        opRow.findViewById<TextView>(R.id.tv_remaining).apply {
                            diffColor?.let { setTextColor(it) }
                            text = (num(ship.planLoadAndUnloadNum) - num(ship.actualLoadAndUnloadNum)).coerceAtLeast(0).toString()
                            textSize = (liveFont - 1).toFloat()
                        }
                        // 装/卸、实际、剩余列宽随字号等比缩放，斜杠位置保持对齐。
                        listOf(R.id.tv_op_type to 52).forEach { (id, baseDp) ->
                            val v = opRow.findViewById<View>(id)
                            v.layoutParams = v.layoutParams.apply {
                                width = (baseDp.toFloat() * liveFont / PrefManager.DEFAULT_FONT_SIZE).toInt().dp()
                            }
                        }
                        opsBox.addView(opRow)
                    }
                    row.isClickable = true
                    row.setOnClickListener { toggleBerthTime(row, group, liveFont) }
                    llContent.addView(row)
                    // 行间分隔线，避免多艘船时看串行。
                    llContent.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, 1.dp()
                        ).apply { marginStart = 12.dp() }
                        setBackgroundColor(getColor(R.color.w_divider))
                    })
                }
            }
        }
    }

    /** 点击船舶行：在该行下方展开靠离泊时间，5 秒后自动收起，再点立即收起。 */
    private fun toggleBerthTime(row: View, group: List<ShipStatistics>, liveFont: Int) {
        if (expandedBerthRow === row) {
            collapseBerthTime()
            return
        }
        collapseBerthTime()
        val detail = TextView(this).apply {
            text = berthTimeText(group)
            textSize = (liveFont - 1).toFloat()
            setTextColor(getColor(R.color.w_text_primary))
            setBackgroundColor(getColor(R.color.w_berth_expand_bg))
            setPadding(64.dp(), 6.dp(), 12.dp(), 8.dp())
            setLineSpacing(0f, 1.15f)
        }
        val index = llContent.indexOfChild(row)
        if (index < 0) return
        llContent.addView(detail, index + 1)
        expandedBerthRow = row
        expandedBerthView = detail
        berthHandler.postDelayed(collapseBerthRunnable, 5_000L)
    }

    private fun collapseBerthTime() {
        berthHandler.removeCallbacks(collapseBerthRunnable)
        expandedBerthView?.let { llContent.removeView(it) }
        expandedBerthView = null
        expandedBerthRow = null
    }

    /**
     * 靠离泊时间来自明日计划缓存，按船名 + 航次匹配。
     * 合并行里装、卸航次不同时逐行显示；匹配不到时明确提示，不编造时间。
     */
    private fun berthTimeText(group: List<ShipStatistics>): String {
        val records = PrefManager.getBerthTimes(this)
        fun normShip(s: String) = PrefManager.normalizeShipName(s)
        fun normVoyage(s: String) = PrefManager.normalizeVoyage(s)
        fun fmt(time: String) = when {
            time.isBlank() -> "--"
            time.length >= 16 -> time.substring(5, 16)
            else -> time
        }
        // 船名精确相等，或一方包含另一方（如“开元口”对“开元口轮”）且航次相同。
        fun shipMatches(recordShip: String, shipName: String): Boolean {
            val a = normShip(recordShip)
            return a.isNotEmpty() && shipName.isNotEmpty() &&
                (a == shipName || a.contains(shipName) || shipName.contains(a))
        }
        val blocks = group.map { ship ->
            val desc = ship.spmVvyDesc.orEmpty()
            val shipName = normShip(desc.substringBefore("/"))
            val voyage = normVoyage(desc.substringAfter("/", ""))
            var plan = records.firstOrNull {
                normShip(it.shipName) == shipName && normVoyage(it.voyage) == voyage
            } ?: records.firstOrNull {
                shipMatches(it.shipName, shipName) && normVoyage(it.voyage) == voyage
            } ?: records.singleOrNull { normShip(it.shipName) == shipName }
            if (plan == null) {
                // 自愈：靠离泊缓存没有时，去明日计划整表缓存找，找到就补回缓存。
                val whole = PrefManager.getNextDayPlanResponse(this)?.plans.orEmpty()
                val found = whole.firstOrNull {
                    normShip(it.shipName) == shipName && normVoyage(it.voyage) == voyage
                } ?: whole.firstOrNull {
                    shipMatches(it.shipName, shipName) && normVoyage(it.voyage) == voyage
                } ?: whole.singleOrNull { normShip(it.shipName) == shipName }
                if (found != null) {
                    PrefManager.backfillBerthTime(this, found)
                    plan = PrefManager.BerthTimeRecord(
                        shipName = found.shipName,
                        voyage = normVoyage(found.voyage),
                        arrivalTime = found.arrivalTime,
                        departureTime = found.departureTime
                    )
                }
            }
            val op = if (ship.operateTypeDesc == "卸") "卸" else "装"
            // 标签单独一行，下面靠、离各一行；没有靠离泊时间的作业返回 null。
            plan?.takeIf { it.arrivalTime.isNotBlank() || it.departureTime.isNotBlank() }
                ?.let { "$op\n靠 ${fmt(it.arrivalTime)}\n离 ${fmt(it.departureTime)}" }
        }
        val shown = blocks.filterNotNull().distinct()
        if (shown.isNotEmpty()) return shown.joinToString("\n")
        // 全部作业都没有靠离泊时间时保留提示，避免扩展区域空白。
        val op = if (group.firstOrNull()?.operateTypeDesc == "卸") "卸" else "装"
        return "$op  暂无靠离泊时间"
    }

    private fun renderTomorrow() {
        // 明日计划与现场作业相同：不显示标题行和控制行，表格直接贴顶。
        appHeader.visibility = View.GONE
        allControls.visibility = View.GONE
        tomorrowControls.visibility = View.GONE
        llContent.removeAllViews()
        val response = PrefManager.getNextDayPlanResponse(this)
        if (response == null || response.plans.isEmpty()) {
            tvStatus.text = "暂无明日计划，下拉刷新"
            addEmptyRow("暂无明日计划，下拉刷新")
            return
        }
        if (!isRefreshing && !PrefManager.isDayPlanFailed(this)) tvStatus.text = ""
        // 区域显示由设置「码头显示设置-明日计划」多选决定，默认全选。
        val enabledAreas = PrefManager.getEnabledTomorrowAreas(this)
        val visible = if (enabledAreas == null) response.plans
            else response.plans.filter { NextDayPlanAreaResolver.resolve(it.berth).key in enabledAreas }
        // 顶部汇总只算选中区域：品牌数量里带「辆」的数字按装/卸相加。
        response.summary?.let { summary ->
            fun cargoCount(plan: NextDayPlan): Int =
                Regex("(\\d+)\\s*辆").findAll(plan.cargo).sumOf { it.groupValues[1].toIntOrNull() ?: 0 }
            fun opOf(plan: NextDayPlan): String = plan.opType.ifBlank {
                when {
                    plan.voyage.contains("装") -> "装"
                    plan.voyage.contains("卸") -> "卸"
                    else -> ""
                }
            }
            val unload = visible.filter { opOf(it) == "卸" }.sumOf { cargoCount(it) }
            val load = visible.filter { opOf(it) == "装" }.sumOf { cargoCount(it) }
            val box = card(realtimeColor("summary"))
            box.addView(text(summary.timeRange, 13, true))
            box.addView(text("卸 $unload    装 $load    总计 ${unload + load}", 13, false))
            llContent.addView(box)
        }
        if (visible.isEmpty()) {
            addEmptyRow("所选区域暂无计划")
            return
        }
        lastShipColorIndex = -1
        // 同区域、同泊位、同船名的装/卸记录合并成一张卡片，避免船名和靠离泊重复显示。
        val groups = LinkedHashMap<String, MutableList<NextDayPlan>>()
        visible.forEach { plan ->
            val area = NextDayPlanAreaResolver.resolve(plan.berth)
            val key = "${area.key}|${plan.berth}|${plan.berthNo}|${plan.shipName}"
            groups.getOrPut(key) { mutableListOf() }.add(plan)
        }
        var lastArea: NextDayPlanArea? = null
        groups.values.forEach { group ->
            val area = NextDayPlanAreaResolver.resolve(group.first().berth)
            if (area != lastArea) {
                llContent.addView(text("${area.label}", 14, true).apply {
                    setPadding(16, 16, 16, 8)
                })
                lastArea = area
            }
            llContent.addView(buildPlanRow(group, shipCardColor(group.first().shipName)))
        }
    }

    /**
     * 明日计划卡片：同船装/卸合并在同一区域。
     * 泊位+船名 / 靠泊离泊（只显示一次）/ 每条作业的航次+装卸+开工完工 / 汽车品牌。
     */
    // 船舶卡片背景色：按船名哈希从色板取色，同一艘船颜色固定，刷新不跳色。
    private var lastShipColorIndex = -1
    private fun shipCardColor(shipName: String): Int {
        val palette = if (isDarkUi()) listOf(
            "#24365E", "#1E3A3A", "#3A2E4F", "#4A3226", "#2E4423", "#4F2436",
            "#263F4F", "#3F3A1E", "#33254F", "#1E4438", "#4F3A24", "#2A2E55"
        ) else listOf(
            "#E3ECFD", "#E0F2F1", "#F3E5F5", "#FFF3E0", "#E8F5E9", "#FCE4EC",
            "#E1F5FE", "#FFFDE7", "#EDE7F6", "#E0F7FA", "#FFF8E1", "#E8EAF6"
        )
        var index = (shipName.hashCode() and Int.MAX_VALUE) % palette.size
        if (index == lastShipColorIndex) index = (index + 1) % palette.size
        lastShipColorIndex = index
        return android.graphics.Color.parseColor(palette[index])
    }

    private fun buildPlanRow(group: List<NextDayPlan>, bgColor: Int): View {
        val first = group.first()
        val box = card(bgColor)
        box.addView(text("${first.berth}  ${first.berthNo}    ${first.shipName}", 14, true))
        box.addView(text("靠泊 ${dateTime(first.arrivalTime)} ─── 离泊 ${dateTime(first.departureTime)}", 12, false))
        group.forEach { plan ->
            // 只显示装/卸标签和品牌数量，航次、开工、完工不再显示。
            val tag = plan.opType.ifBlank {
                when {
                    plan.voyage.contains("装") -> "装"
                    plan.voyage.contains("卸") -> "卸"
                    else -> ""
                }
            }
            if (tag.isNotBlank()) box.addView(text(tag, 12, true))
            if (plan.cargo.isNotBlank()) box.addView(text(plan.cargo, 12, false))
        }
        return box
    }


    private fun renderSalary() {
        appHeader.visibility = View.VISIBLE
        allControls.visibility = View.GONE
        tomorrowControls.visibility = View.GONE
        tvLastUpdate.text = "同步 ${PrefManager.getSalaryLastSync(this).ifBlank { "--" }}"
        llContent.removeAllViews()

        // 日历按月显示；存储的查询条件同步为当前显示月份，工资同步即同步该月。
        val stored = PrefManager.getSalaryQuery(this, APP_INSTANCE_ID)
        val month = salaryMonth ?: runCatching {
            if (stored.type == SalaryQueryType.MONTH) YearMonth.parse(stored.value) else YearMonth.now()
        }.getOrDefault(YearMonth.now()).also { salaryMonth = it }
        if (stored.type != SalaryQueryType.MONTH || stored.value != month.toString()) {
            PrefManager.saveSalaryQuery(this, APP_INSTANCE_ID, SalaryQuery(SalaryQueryType.MONTH, month.toString()))
        }
        val hidden = PrefManager.isSalaryHidden(this, APP_INSTANCE_ID)
        val salaryFont = fontSizeFor(MODE_SALARY)

        // 顶部操作栏：翻月 + 同步 + 隐藏金额
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 8, 12, 8)
        }
        fun navButton(label: String, delta: Long): Button = Button(this).apply {
            text = label
            textSize = 16f
            isEnabled = delta < 0 || month.isBefore(YearMonth.now())
            setOnClickListener {
                val target = month.plusMonths(delta)
                if (!target.isAfter(YearMonth.now())) {
                    salaryMonth = target
                    selectedSalaryDate = null
                    renderSalary()
                }
            }
        }
        controls.addView(navButton("‹", -1), LinearLayout.LayoutParams(48.dp(), 44.dp()))
        controls.addView(text("${month.year}年${month.monthValue}月", 17, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener { salaryMonth = YearMonth.now(); selectedSalaryDate = null; renderSalary() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(navButton("›", 1), LinearLayout.LayoutParams(48.dp(), 44.dp()))
        controls.addView(Button(this).apply {
            text = "同步"; textSize = 13f
            setOnClickListener { refreshCurrentMode() }
        }, LinearLayout.LayoutParams(72.dp(), 44.dp()).apply { marginStart = 8.dp() })
        controls.addView(Button(this).apply {
            text = if (hidden) "显示金额" else "隐藏金额"; textSize = 12f
            setOnClickListener {
                PrefManager.setSalaryHidden(this@MainActivity, APP_INSTANCE_ID, !hidden)
                renderSalary()
            }
        }, LinearLayout.LayoutParams(82.dp(), 44.dp()).apply { marginStart = 8.dp() })
        llContent.addView(controls)

        if (!salaryCacheDirty && salaryCacheMonth == month) {
            buildSalaryCalendar(month, hidden, salaryFont, salaryCacheDays, salaryCacheItems)
            return
        }
        val start = month.atDay(1).toString()
        val end = month.atEndOfMonth().toString()
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val dao = SalaryRepository.dao(this@MainActivity)
            val days = dao.dayTotalsBetween(start, end)
            val itemsByDay = dao.itemsBetween(start, end).groupBy { it.workDate }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (currentMode != MODE_SALARY || isFinishing || salaryMonth != month) return@withContext
                salaryCacheMonth = month
                salaryCacheDays = days
                salaryCacheItems = itemsByDay
                salaryCacheDirty = false
                buildSalaryCalendar(month, hidden, salaryFont, days, itemsByDay)
            }
        }
    }

    private fun buildSalaryCalendar(
        month: YearMonth,
        hidden: Boolean,
        salaryFont: Int,
        days: List<SalaryDayTotal>,
        itemsByDay: Map<String, List<SalaryItemEntity>>
    ) {
    val totalByDate = days.associate { it.workDate to it.totalCents }
    val monthTotal = days.sumOf { it.totalCents }

    // 本月合计
    llContent.addView(text(
        "本月合计 ${SalaryFormat.money(monthTotal, hidden)}    ${days.size} 天",
        14, true
    ).apply { setPadding(16.dp(), 4.dp(), 16.dp(), 8.dp()) })

    // 星期表头
    val header = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
    listOf("一", "二", "三", "四", "五", "六", "日").forEachIndexed { i, w ->
        header.addView(text(w, 13, false).apply {
            gravity = Gravity.CENTER
            if (i >= 5) setTextColor(Color.parseColor(if (isDarkUi()) "#83A6FF" else "#4778EF"))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
    llContent.addView(header)

    // 日期格子：日期 + 当天总金额
    val today = LocalDate.now()
    val firstDow = month.atDay(1).dayOfWeek.value // 1=周一
    val cellCount = firstDow - 1 + month.lengthOfMonth()
    val rows = (cellCount + 6) / 7
    val cellHeight = ((52f * salaryFont / PrefManager.DEFAULT_FONT_SIZE) + 0.5f).toInt().dp()
    for (r in 0 until rows) {
        val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
        for (c in 0 until 7) {
            val dayNum = r * 7 + c - (firstDow - 1) + 1
            if (dayNum !in 1..month.lengthOfMonth()) {
                row.addView(View(this@MainActivity), LinearLayout.LayoutParams(0, cellHeight, 1f))
                continue
            }
            val date = month.atDay(dayNum)
            val dateStr = date.toString()
            val total = totalByDate[dateStr]
            val cell = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = 10.dp().toFloat()
                    when {
                        date == today -> setColor(Color.parseColor(if (isDarkUi()) "#2B4A8F" else "#4778EF"))
                        dateStr == selectedSalaryDate -> {
                            setColor(getColor(R.color.w_menu_bg))
                            setStroke(2.dp(), Color.parseColor(if (isDarkUi()) "#83A6FF" else "#4778EF"))
                        }
                    }
                }
                setOnClickListener {
                    selectedSalaryDate = if (selectedSalaryDate == dateStr) null else dateStr
                    renderSalary()
                }
            }
            cell.addView(text(dayNum.toString(), 16, date == today).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
                when {
                    date == today -> setTextColor(Color.WHITE)
                    c >= 5 -> setTextColor(Color.parseColor(if (isDarkUi()) "#83A6FF" else "#4778EF"))
                }
            })
            cell.addView(text(
                if (total == null) "" else SalaryFormat.money(total, hidden),
                10, true
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
                maxLines = 1
                if (date == today) setTextColor(Color.WHITE)
                else setTextColor(getColor(R.color.w_text_secondary))
            })
            row.addView(cell, LinearLayout.LayoutParams(0, cellHeight, 1f).apply {
                setMargins(2.dp(), 2.dp(), 2.dp(), 2.dp())
            })
        }
        llContent.addView(row)
    }

    // 选中日期详情（日历下方）
    val sel = selectedSalaryDate
    if (sel == null || !sel.startsWith(month.toString())) {
        llContent.addView(text("点击日期查看当天详情", 12, false).apply {
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.w_text_secondary))
            setPadding(16.dp(), 16.dp(), 16.dp(), 16.dp())
        })
    } else {
        val bills = itemsByDay[sel].orEmpty()
        val box = card()
        box.addView(text(
            "${SalaryFormat.dayLabel(sel)}    ${SalaryFormat.money(totalByDate[sel] ?: 0L, hidden)}",
            15, true
        ))
        if (bills.isEmpty()) {
            box.addView(text("当天暂无工资数据", 12, false))
        } else {
            bills.groupBy { it.typeName }.forEach { (type, list) ->
                box.addView(text("$type ×${list.size}", 12, false).apply {
                    setTextColor(getColor(R.color.w_text_secondary))
                })
                list.forEach { item ->
                    val bill = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(16.dp(), 4.dp(), 8.dp(), 4.dp())
                        addView(text(item.billName.ifBlank { "--" }, 12, false),
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        addView(text(SalaryFormat.money(item.cents, hidden), 12, true))
                    }
                    box.addView(bill)
                }
            }
        }
        llContent.addView(box)
    }
    if (days.isEmpty()) {
        val err = PrefManager.getSalaryLastError(this@MainActivity)
        if (err.isNotBlank()) addEmptyRow(err)
    }
    }

    private fun card(bgColor: Int? = null): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(14, 10, 14, 10)
        background = GradientDrawable().apply {
            cornerRadius = 12.dp().toFloat()
            setColor(bgColor ?: getColor(R.color.w_menu_bg))
            setStroke(1.dp(), getColor(R.color.w_divider))
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(10.dp(), 6.dp(), 10.dp(), 2.dp()) }
        layoutParams = lp
    }

    private fun text(value: String, size: Int, bold: Boolean): TextView = TextView(this).apply {
        text = value
        // size 是默认字号 13 时的相对大小；按当前界面设置的字号整体偏移。
        textSize = (size + fontSizeFor() - PrefManager.DEFAULT_FONT_SIZE).toFloat()
        setTextColor(getColor(R.color.w_text_primary))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, 2.dp(), 0, 2.dp())
    }

    /** "2026-12-21 06:30" -> "12月21日 06:30"；格式异常时原样返回，空值显示 --。 */
    private fun dateTime(value: String): String {
        val v = value.trim()
        if (v.isEmpty()) return "--"
        if (v.length < 16 || v[4] != '-' || v[7] != '-') return v
        val month = v.substring(5, 7).toIntOrNull() ?: return v
        val day = v.substring(8, 10).toIntOrNull() ?: return v
        return "${month}月${day}日 ${v.substring(11, 16)}"
    }

    private fun addEmptyRow(message: String) {
        llContent.addView(text(message, 14, false).apply {
            gravity = Gravity.CENTER
            setPadding(24, 48, 24, 48)
        })
    }

    // ===== 设置抽屉：80% 宽，一级列表与二级页在同一面板内切换 =====

    private fun openSettingsPanel() {
        if (settingsOverlay.visibility == View.VISIBLE || settingsPanelAnimating) return
        // 每次打开都从一级设置列表开始。
        settingsPageStack.clear()
        renderSettingsPage(forward = true, animate = false)
        val panel = settingsPanel
        panel.post {
            if (settingsOverlay.visibility == View.VISIBLE) return@post
            val targetWidth = (root.width * 0.80f).toInt().coerceAtLeast(1)
            panel.layoutParams = panel.layoutParams.apply { width = targetWidth }
            panel.requestLayout()
            panel.translationX = targetWidth.toFloat()
            settingsOverlay.visibility = View.VISIBLE
            settingsBackCallback.isEnabled = true
            settingsPanelAnimating = true
            panel.animate().translationX(0f).setDuration(260).withEndAction {
                settingsPanelAnimating = false
            }.start()
        }
    }

    private fun closeSettingsPanel() {
        if (settingsOverlay.visibility != View.VISIBLE || settingsPanelAnimating) return
        hideKeyboard()
        val panel = settingsPanel
        settingsPanelAnimating = true
        panel.animate().translationX(panel.width.toFloat()).setDuration(220).withEndAction {
            settingsOverlay.visibility = View.GONE
            settingsBackCallback.isEnabled = false
            settingsPanelAnimating = false
            panel.translationX = 0f
            // 关闭后复位到一级列表，下次打开不残留二级页。
            settingsPageStack.clear()
            renderSettingsPage(forward = false, animate = false)
        }.start()
    }

    /** 一级列表点某一项：只在列表页且无动画时响应，防连点叠页。 */
    private fun openSettingItem(index: Int) {
        if (settingsOverlay.visibility != View.VISIBLE) return
        if (settingsPageStack.isNotEmpty() || settingsPageAnimating || settingsPanelAnimating) return
        showSettingItem(index)
    }

    /** [SettingsDialogHost] 组装好二级页内容后由此入栈显示。 */
    override fun showSettingsPage(
        title: String,
        content: View,
        actions: List<SettingsPageAction>
    ) {
        if (settingsOverlay.visibility != View.VISIBLE || settingsPageAnimating) return
        settingsPageStack.add(SettingsPage(title, content, actions))
        renderSettingsPage(forward = true)
    }

    private fun popSettingsPage() {
        if (settingsPageStack.isEmpty() || settingsPageAnimating) return
        hideKeyboard()
        settingsPageStack.removeAt(settingsPageStack.lastIndex)
        renderSettingsPage(forward = false)
    }

    /** 标题栏返回箭头与系统返回共用：二级页退回上一页（未保存修改直接放弃），一级列表关闭抽屉。 */
    private fun onSettingsBack() {
        if (settingsPageAnimating || settingsPanelAnimating) return
        if (settingsPageStack.isNotEmpty()) popSettingsPage() else closeSettingsPanel()
    }

    /** 按页面栈顶渲染：标题、列表/二级页二选一、底部操作栏按钮。 */
    private fun renderSettingsPage(forward: Boolean, animate: Boolean = true) {
        val page = settingsPageStack.lastOrNull()
        settingsTitle.text = page?.title ?: "设置"
        settingsList.visibility = if (page == null) View.VISIBLE else View.GONE
        settingsDetailScroll.visibility = if (page == null) View.GONE else View.VISIBLE
        settingsActionBar.visibility = if (page == null) View.GONE else View.VISIBLE

        settingsDetailContent.removeAllViews()
        if (page != null) {
            (page.content.parent as? ViewGroup)?.removeView(page.content)
            settingsDetailContent.addView(
                page.content,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            settingsDetailScroll.post { settingsDetailScroll.scrollTo(0, 0) }
        }

        settingsActionBar.removeAllViews()
        page?.actions?.forEachIndexed { index, action ->
            val button = Button(this).apply {
                text = action.label
                minWidth = 72.dp()
                setPadding(12.dp(), 0, 12.dp(), 0)
                setTextColor(getColor(R.color.w_text_primary))
                // 最后一个是主操作（保存/确定/完成），加粗区分。
                if (index == page.actions.lastIndex) {
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                setOnClickListener {
                    // 只响应当前栈顶页的按钮，防连点重复保存/退页。
                    if (settingsPageAnimating || settingsPageStack.lastOrNull() !== page) {
                        return@setOnClickListener
                    }
                    if (action.onClick()) popSettingsPage()
                }
            }
            settingsActionBar.addView(
                button,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = 4.dp() }
            )
        }

        val target = if (page == null) settingsList else settingsDetailScroll
        target.animate().cancel()
        if (animate) {
            settingsPageAnimating = true
            target.translationX = (if (forward) 48 else -48).dp().toFloat()
            target.alpha = 0f
            target.animate().translationX(0f).alpha(1f).setDuration(180).withEndAction {
                target.translationX = 0f
                target.alpha = 1f
                settingsPageAnimating = false
            }.start()
        } else {
            target.translationX = 0f
            target.alpha = 1f
            settingsPageAnimating = false
        }
    }

    private fun hideKeyboard() {
        currentFocus?.clearFocus()
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()
}
