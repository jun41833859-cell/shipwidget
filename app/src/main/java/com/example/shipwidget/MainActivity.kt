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
    private lateinit var allControls: View
    private lateinit var tomorrowControls: View
    private lateinit var bottomNav: View
    private lateinit var settingsOverlay: View
    private lateinit var settingsPanel: View

    private var allPortNames = listOf<String>()
    private var currentFilter = "全部"
    private var isUpdatingSpinner = false
    private var isUpdatingAreaSpinner = false
    private var isRefreshing = false
    private var currentMode = MODE_LIVE

    // 现场作业点击船舶展开的靠离泊行（同一时间只展开一艘，5 秒后自动收起）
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
            view.setPadding(0, bars.top, 0, bars.bottom)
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
        allControls = findViewById(R.id.all_controls)
        tomorrowControls = findViewById(R.id.tomorrow_controls)
        bottomNav = findViewById(R.id.bottom_nav)
        settingsOverlay = findViewById(R.id.settings_overlay)
        settingsPanel = findViewById(R.id.settings_panel)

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
        findViewById<ImageButton>(R.id.btn_settings_back).setOnClickListener { closeSettingsPanel() }
        findViewById<View>(R.id.settings_scrim).setOnClickListener { closeSettingsPanel() }

        findViewById<TextView>(R.id.setting_port).setOnClickListener { showSettingItem(0) }
        findViewById<TextView>(R.id.setting_salary_account).setOnClickListener { showSettingItem(1) }
        findViewById<TextView>(R.id.setting_salary_days).setOnClickListener { showSettingItem(2) }
        findViewById<TextView>(R.id.setting_realtime_color).setOnClickListener { showSettingItem(3) }
        findViewById<TextView>(R.id.setting_font_size).setOnClickListener { showSettingItem(4) }

        pullToRefresh.setOnRefreshListener { refreshCurrentMode(fromPull = true) }
        switchMode(MODE_LIVE, initial = true)
    }

    override fun onResume() {
        super.onResume()
        if (::root.isInitialized) {
            applySystemBarStyle()
            updateBottomSelection()
        }
        if (::llContent.isInitialized && settingsOverlay.visibility != View.VISIBLE) {
            renderCurrentMode()
        }
    }

    override fun onPortSettingsChanged() {
        renderCurrentMode()
    }

    override fun onFontSizeChanged() {
        if (::llContent.isInitialized) renderCurrentMode()
    }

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

    private fun renderCurrentMode() {
        when (currentMode) {
            MODE_TOMORROW -> renderTomorrow()
            MODE_SALARY -> renderSalary()
            else -> renderLive()
        }
    }

    private fun refreshCurrentMode(fromPull: Boolean = false) {
        if (isRefreshing) return
        isRefreshing = true
        tvStatus.text = when (currentMode) {
            MODE_TOMORROW -> "正在刷新明日计划…"
            MODE_SALARY -> "正在同步工资…"
            else -> "正在刷新现场数据…"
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
                renderCurrentMode()
                if (fromPull) pullToRefresh.finishRefresh()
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
        allControls.visibility = View.VISIBLE
        tomorrowControls.visibility = View.GONE
        tvLastUpdate.text = "更新 ${PrefManager.getLastUpdate(this)}"
        collapseBerthTime()
        llContent.removeAllViews()
        val response = PrefManager.getApiData(this)
        if (response == null) {
            tvStatus.text = "暂无数据，下拉或点击刷新"
            updateFilter(emptyList())
            addEmptyRow("暂无数据，下拉或点击刷新")
            return
        }
        val ports = response.data ?: emptyList()
        val names = listOf("全部") + ports.mapNotNull { it.pamDesc }.distinct()
        updateFilter(names)
        if (!isRefreshing && (tvStatus.text.isNullOrBlank() || tvStatus.text == "暂无数据，下拉或点击刷新")) tvStatus.text = ""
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
                        text = shipName
                        textSize = liveFont.toFloat()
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
                            setTextColor(runCatching { Color.parseColor(ship.colorValue ?: "#0F1B33") }.getOrDefault(Color.parseColor("#0F1B33")))
                        }
                        opRow.findViewById<TextView>(R.id.tv_plan).apply {
                            text = "/ ${strip(ship.planLoadAndUnloadNum)}"
                            textSize = (liveFont - 2).toFloat()
                        }
                        opRow.findViewById<TextView>(R.id.tv_remaining).apply {
                            text = (num(ship.planLoadAndUnloadNum) - num(ship.actualLoadAndUnloadNum)).coerceAtLeast(0).toString()
                            textSize = (liveFont - 1).toFloat()
                        }
                        opsBox.addView(opRow)
                    }
                    row.isClickable = true
                    row.setOnClickListener { toggleBerthTime(row, group, liveFont) }
                    llContent.addView(row)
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
            setTextColor(getColor(R.color.w_text_secondary))
            setBackgroundColor(getColor(R.color.w_menu_bg))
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
        val lines = group.map { ship ->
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
            if (plan == null) {
                // 诊断：显示缓存条数和船名含首字的记录，便于定位对不上的原因。
                val firstChar = shipName.firstOrNull()?.toString().orEmpty()
                val similar = records
                    .filter { firstChar.isNotEmpty() && normShip(it.shipName).contains(firstChar) }
                    .take(5)
                    .joinToString("、") { "${it.shipName}/${it.voyage}" }
                    .ifBlank { "无" }
                "$op $voyage  暂无靠离泊时间（明日计划未匹配）\n" +
                    "诊断：靠离泊缓存${records.size}条，船名含「$firstChar」：$similar"
            } else {
                "$op $voyage  靠 ${fmt(plan.arrivalTime)}   离 ${fmt(plan.departureTime)}"
            }
        }.distinct()
        return lines.joinToString("\n")
    }

    private fun renderTomorrow() {
        allControls.visibility = View.GONE
        tomorrowControls.visibility = View.VISIBLE
        val area = NextDayPlanArea.fromKey(PrefManager.getNextDayArea(this, APP_INSTANCE_ID))
        isUpdatingAreaSpinner = true
        findViewById<Spinner>(R.id.spinner_tomorrow_area).setSelection(NextDayPlanArea.values().indexOf(area).coerceAtLeast(0), false)
        isUpdatingAreaSpinner = false
        tvLastUpdate.text = "更新 ${PrefManager.getDayPlanLastOk(this)}"
        llContent.removeAllViews()
        val response = PrefManager.getNextDayPlanResponse(this)
        if (response == null || response.plans.isEmpty()) {
            tvStatus.text = "暂无明日计划，下拉刷新"
            addEmptyRow("暂无明日计划，下拉刷新")
            return
        }
        if (!isRefreshing && !PrefManager.isDayPlanFailed(this)) tvStatus.text = ""
        response.summary?.let { summary ->
            val box = card()
            box.addView(text(summary.timeRange, 13, true))
            box.addView(text("卸 ${summary.unload}    装 ${summary.load}    总计 ${summary.total}", 13, false))
            llContent.addView(box)
        }
        val selected = NextDayPlanArea.fromKey(PrefManager.getNextDayArea(this, APP_INSTANCE_ID))
        val visible = if (selected == NextDayPlanArea.ALL) response.plans else response.plans.filter { NextDayPlanAreaResolver.resolve(it.berth) == selected }
        if (visible.isEmpty()) {
            addEmptyRow("该区域暂无计划")
            return
        }
        var lastArea: NextDayPlanArea? = null
        visible.forEach { plan ->
            val area = NextDayPlanAreaResolver.resolve(plan.berth)
            if (area != lastArea) {
                llContent.addView(text("${area.label}", 14, true).apply {
                    setPadding(16, 16, 16, 8)
                })
                lastArea = area
            }
            llContent.addView(buildPlanRow(plan))
        }
    }

    private fun buildPlanRow(plan: NextDayPlan): View {
        val box = card()
        box.addView(text("${plan.berth}  ${plan.berthNo}    ${plan.shipName}", 14, true))
        box.addView(text(plan.voyage.ifBlank { "--" } + if (plan.opType.isNotBlank()) "  ${plan.opType}" else "", 12, false))
        box.addView(text("靠 ${dateTime(plan.arrivalTime)}   离 ${dateTime(plan.departureTime)}", 12, false))
        box.addView(text("开 ${dateTime(plan.startTime)}   完 ${dateTime(plan.endTime)}   ${plan.cargo}", 12, false))
        return box
    }

    private fun renderSalary() {
        allControls.visibility = View.GONE
        tomorrowControls.visibility = View.GONE
        tvLastUpdate.text = "同步 ${PrefManager.getSalaryLastSync(this).ifBlank { "--" }}"
        llContent.removeAllViews()

        val query = PrefManager.getSalaryQuery(this, APP_INSTANCE_ID)

        // 工资页面顶部操作栏
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 8, 12, 8)
        }

        val queryBtn = Button(this).apply {
            text = query.label()
            textSize = 13f
            setOnClickListener {
                showSalaryQueryDialog()
            }
        }

        controls.addView(
            queryBtn,
            LinearLayout.LayoutParams(0, 44.dp(), 1f)
        )

        val syncBtn = Button(this).apply {
            text = "同步"
            textSize = 13f
            setOnClickListener {
                refreshCurrentMode()
            }
        }

        controls.addView(
            syncBtn,
            LinearLayout.LayoutParams(82.dp(), 44.dp()).apply {
                marginStart = 8.dp()
            }
        )

        val hideBtn = Button(this).apply {
            text = if (
                PrefManager.isSalaryHidden(
                    this@MainActivity,
                    APP_INSTANCE_ID
                )
            ) {
                "显示金额"
            } else {
                "隐藏金额"
            }

            textSize = 12f

            setOnClickListener {
                val hidden = !PrefManager.isSalaryHidden(
                    this@MainActivity,
                    APP_INSTANCE_ID
                )

                PrefManager.setSalaryHidden(
                    this@MainActivity,
                    APP_INSTANCE_ID,
                    hidden
                )

                renderSalary()
            }
        }

        controls.addView(
            hideBtn,
            LinearLayout.LayoutParams(82.dp(), 44.dp()).apply {
                marginStart = 8.dp()
            }
        )

        llContent.addView(controls)

        /*
         * Room 查询不能在主线程执行。
         *
         * SalaryDao 的 itemsBetween() / dayTotalsBetween()
         * 是同步 DAO 方法，因此这里切换到 Dispatchers.IO。
         *
         * 查询完成后再切回主线程更新界面。
         */
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {

            val dao = SalaryRepository.dao(this@MainActivity)
            val (start, end) = query.range()

            val days = dao.dayTotalsBetween(start, end)

            val itemsByDay = dao
                .itemsBetween(start, end)
                .groupBy { it.workDate }

            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {

                // 防止用户在数据库查询期间已经切换到其他页面
                if (currentMode != MODE_SALARY) {
                    return@withContext
                }

                // 防止查询期间页面已经重新创建
                if (isFinishing) {
                    return@withContext
                }

                if (days.isEmpty()) {
                    val err = PrefManager.getSalaryLastError(
                        this@MainActivity
                    )

                    addEmptyRow(
                        if (err.isBlank()) {
                            "暂无工资数据，点击同步"
                        } else {
                            err
                        }
                    )

                    return@withContext
                }

                val hidden = PrefManager.isSalaryHidden(
                    this@MainActivity,
                    APP_INSTANCE_ID
                )

                days
                    .groupBy { it.workDate.substring(0, 7) }
                    .forEach { (month, monthDays) ->

                        val monthBox = card()

                        monthBox.addView(
                            text(
                                "${SalaryFormat.monthLabel(month)}    ${monthDays.size} 天",
                                14,
                                true
                            )
                        )

                        monthBox.addView(
                            text(
                                SalaryFormat.money(
                                    monthDays.sumOf { it.totalCents },
                                    hidden
                                ),
                                16,
                                true
                            )
                        )

                        llContent.addView(monthBox)

                        monthDays.forEach { day ->

                            val bills = itemsByDay[
                                day.workDate
                            ].orEmpty()

                            val expanded =
                                day.workDate in
                                        PrefManager.getSalaryExpandedDays(
                                            this@MainActivity,
                                            APP_INSTANCE_ID
                                        )

                            val dayBox = card()

                            dayBox.setOnClickListener {

                                PrefManager.toggleSalaryExpandedDay(
                                    this@MainActivity,
                                    APP_INSTANCE_ID,
                                    day.workDate
                                )

                                renderSalary()
                            }

                            dayBox.addView(
                                text(
                                    "${if (expanded) "▾" else "▸"}  " +
                                            SalaryFormat.dayLabel(day.workDate),
                                    14,
                                    true
                                )
                            )

                            dayBox.addView(
                                text(
                                    buildString {
                                        append(
                                            bills
                                                .groupBy { it.typeName }
                                                .entries
                                                .joinToString("  ") {
                                                    "${it.key} ×${it.value.size}"
                                                }
                                        )

                                        append("    ")

                                        append(
                                            SalaryFormat.money(
                                                day.totalCents,
                                                hidden
                                            )
                                        )
                                    },
                                    12,
                                    false
                                )
                            )

                            if (expanded) {

                                bills.forEach { item ->

                                    val bill =
                                        LinearLayout(this@MainActivity).apply {
                                            orientation =
                                                LinearLayout.HORIZONTAL

                                            setPadding(
                                                28,
                                                8,
                                                8,
                                                8
                                            )

                                            addView(
                                                text(
                                                    item.billName.ifBlank {
                                                        "--"
                                                    },
                                                    12,
                                                    false
                                                ),
                                                LinearLayout.LayoutParams(
                                                    0,
                                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                                    1f
                                                )
                                            )

                                            addView(
                                                text(
                                                    SalaryFormat.money(
                                                        item.cents,
                                                        hidden
                                                    ),
                                                    12,
                                                    true
                                                )
                                            )
                                        }

                                    dayBox.addView(bill)
                                }
                            }

                            llContent.addView(dayBox)
                        }
                    }
            }
        }
    }

    private fun showSalaryQueryDialog() {
        val current = PrefManager.getSalaryQuery(this, APP_INSTANCE_ID)
        AlertDialogBuilder(this).setTitle("工资查询")
            .setItems(arrayOf("按日期查询", "按月份查询", "全部月份")) { _, which ->
                when (which) {
                    0 -> showSalaryDatePicker(current)
                    1 -> showSalaryMonthPicker(current)
                    2 -> { PrefManager.saveSalaryQuery(this, APP_INSTANCE_ID, SalaryQuery(SalaryQueryType.ALL, "")); PrefManager.clearSalaryExpandedDays(this, APP_INSTANCE_ID); renderSalary() }
                }
            }.show()
    }

    private fun showSalaryDatePicker(current: SalaryQuery) {
        val init = runCatching { if (current.type == SalaryQueryType.DAY) LocalDate.parse(current.value) else LocalDate.now() }.getOrDefault(LocalDate.now())
        android.app.DatePickerDialog(this, { _, y, m, d ->
            PrefManager.saveSalaryQuery(this, APP_INSTANCE_ID, SalaryQuery(SalaryQueryType.DAY, LocalDate.of(y, m + 1, d).toString()))
            PrefManager.clearSalaryExpandedDays(this, APP_INSTANCE_ID)
            renderSalary()
            refreshCurrentMode()
        }, init.year, init.monthValue - 1, init.dayOfMonth).apply {
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }

    private fun showSalaryMonthPicker(current: SalaryQuery) {
        val now = YearMonth.now()
        val init = runCatching { if (current.type == SalaryQueryType.MONTH) YearMonth.parse(current.value) else now }.getOrDefault(now)
        val year = NumberPicker(this).apply { minValue = now.year - 10; maxValue = now.year; value = init.year.coerceIn(minValue, maxValue) }
        val month = NumberPicker(this).apply { minValue = 1; maxValue = if (year.value == now.year) now.monthValue else 12; value = init.monthValue.coerceIn(minValue, maxValue) }
        year.setOnValueChangedListener { _, _, y -> month.maxValue = if (y == now.year) now.monthValue else 12 }
        val box = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(40, 20, 40, 10); addView(year); addView(text("年", 16, false)); addView(month); addView(text("月", 16, false)) }
        android.app.AlertDialog.Builder(this).setTitle("选择月份").setView(box)
            .setPositiveButton("确定") { _, _ ->
                PrefManager.saveSalaryQuery(this, APP_INSTANCE_ID, SalaryQuery(SalaryQueryType.MONTH, YearMonth.of(year.value, month.value).toString()))
                PrefManager.clearSalaryExpandedDays(this, APP_INSTANCE_ID)
                renderSalary(); refreshCurrentMode()
            }.setNegativeButton("取消", null).show()
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(14, 10, 14, 10)
        background = GradientDrawable().apply {
            cornerRadius = 12.dp().toFloat()
            setColor(getColor(R.color.w_menu_bg))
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

    private fun openSettingsPanel() {
        val panel = settingsPanel
        panel.post {
            val targetWidth = (root.width * 0.70f).toInt().coerceAtLeast(1)
            panel.layoutParams = panel.layoutParams.apply { width = targetWidth }
            panel.requestLayout()
            panel.translationX = targetWidth.toFloat()
            settingsOverlay.visibility = View.VISIBLE
            panel.animate().translationX(0f).setDuration(260).start()
        }
    }

    private fun closeSettingsPanel() {
        val panel = settingsPanel
        panel.animate().translationX(panel.width.toFloat()).setDuration(220).withEndAction {
            settingsOverlay.visibility = View.GONE
        }.start()
    }

    private fun Int.dp(): Int = (this * resources.displayMetrics.density).toInt()
    private fun AlertDialogBuilder(context: android.content.Context) = android.app.AlertDialog.Builder(context)
}
