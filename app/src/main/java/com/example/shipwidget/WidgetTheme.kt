package com.example.shipwidget

/*
 * 主题说明（本次改动）：
 *  · 所有 drawable 已合并为单份，颜色来自 res/values/colors.xml 与 res/values-night/colors.xml，
 *    由系统按日夜模式选择，所以 Light / Dark 两个对象里的 *_BG（Int）现在指向同一份 drawable。
 *  · 下面用字符串写的颜色（TEXT_*、NUM_*、OP_*、BAR_*、BTN_*_TEXT、SEG_*_TEXT、TAG_*_TEXT 等）
 *    仍由 Kotlin 在运行时通过 setTextColor 设置，必须与 colors.xml 同名项保持一致：
 *      BG_ROOT→w_bg_root  BG_HEADER→w_bg_header  BG_ROW_ODD/EVEN→w_bg_row_odd/even  DIVIDER→w_divider
 *      TEXT_PRIMARY/SECONDARY/TIMESTAMP→w_text_primary/secondary/timestamp
 *      NUM_*→w_num_*  OP_*→w_op_*  BAR_*→w_bar_*  BTN_*_TEXT→w_btn_*_text
 *      SEG_ACTIVE_TEXT/SEG_IDLE_TEXT→w_text_seg_active/idle  TAG_*_TEXT→w_tag_*_text
 *      AREA_MENU_ITEM_TEXT→w_text_menu_item  AREA_MENU_ITEM_ACTIVE_TEXT→w_text_menu_item_active
 *      PLAN_SHIP_TEXT→w_plan_ship_text  PLAN_ETA_TEXT→w_plan_eta_text  PLAN_ETD_TEXT→w_plan_etd_text
 *  · 已移除没有任何引用的 THEME_BTN_* / BADGE_*（主题切换按钮、筛选徽标早已不在布局里）。
 */

interface ITheme {
    val BG_ROOT: String
    val BG_HEADER: String
    /**
     * 插件根容器 / 顶栏的**圆角**背景。
     * RemoteViews 不支持裁剪内容，圆角只能靠 shape drawable 实现，
     * 故这里用 drawable 而不是 [BG_ROOT] / [BG_HEADER] 的纯色值。
     */
    val ROOT_BG: Int
    val HEADER_BG: Int
    val BG_ROW_ODD: String
    val BG_ROW_EVEN: String
    val TEXT_PRIMARY: String
    val TEXT_SECONDARY: String
    val TEXT_TIMESTAMP: String
    val DIVIDER: String
    val NUM_POSITIVE: String
    val NUM_NEGATIVE: String
    val NUM_ZERO: String
    val NUM_PLAN: String
    val OP_LOAD: String
    val OP_UNLOAD: String
    val BAR_WAIGAO: String
    val BAR_LINGANG: String
    val BAR_TAICANG: String
    val BTN_IDLE: Int
    val BTN_LOADING: Int
    val BTN_DONE: Int
    val BTN_FAILED: Int
    val BTN_IDLE_TEXT: String
    val BTN_LOADING_TEXT: String
    val BTN_DONE_TEXT: String
    val BTN_FAILED_TEXT: String
    // 胶囊分段控件
    val SEG_CONTAINER_BG: Int
    val SEG_ACTIVE_BG: Int
    val SEG_ACTIVE_TEXT: String
    val SEG_IDLE_TEXT: String
    // 港区标签胶囊
    val TAG_WAIGAO_BG: Int
    val TAG_LINGANG_BG: Int
    val TAG_TAICANG_BG: Int
    val TAG_WAIGAO_TEXT: String
    val TAG_LINGANG_TEXT: String
    val TAG_TAICANG_TEXT: String

    // ===== 明日计划：区域行卡片背景（圆角 shape.drawable，按区域区分）=====
    val AREA_TAICANG_BG: Int
    val AREA_LINGANG_BG: Int
    val AREA_OTHER_BG: Int
    /** 明日计划顶部汇总卡片背景 */
    val AREA_SUMMARY_BG: Int

    // ===== 明日计划：区域标题胶囊 =====
    val AREA_TAG_TAICANG_BG: Int
    val AREA_TAG_LINGANG_BG: Int
    val AREA_TAG_OTHER_BG: Int
    val AREA_TAG_TAICANG_TEXT: String
    val AREA_TAG_LINGANG_TEXT: String
    val AREA_TAG_OTHER_TEXT: String

    // ===== 明日计划：船名与靠离泊时间专用文字色 =====
    val PLAN_SHIP_TEXT: String
    val PLAN_ETA_TEXT: String
    val PLAN_ETD_TEXT: String

    // ===== 明日计划：下拉区域菜单 =====
    val AREA_MENU_BG: Int
    val AREA_MENU_ITEM_TEXT: String
    val AREA_MENU_ITEM_ACTIVE_BG: Int
    val AREA_MENU_ITEM_ACTIVE_TEXT: String
    val AREA_MENU_SEPARATOR: String
}

object WidgetTheme {

    // 深色主题（夜间）
    object Dark : ITheme {
        override val BG_ROOT         = "#121A2F"
        override val BG_HEADER       = "#121A2F"
        override val ROOT_BG         = R.drawable.bg_widget_root
        override val HEADER_BG       = R.drawable.bg_widget_header
        override val BG_ROW_ODD      = "#101830"
        override val BG_ROW_EVEN     = "#162039"
        override val TEXT_PRIMARY    = "#F4F7FF"
        override val TEXT_SECONDARY  = "#9FB0D4"
        override val TEXT_TIMESTAMP  = "#E8F0FF"
        override val DIVIDER         = "#2C3857"
        override val NUM_POSITIVE    = "#2ECC71"
        override val NUM_NEGATIVE    = "#E74C3C"
        override val NUM_ZERO        = "#555E80"
        override val NUM_PLAN        = "#7888AA"
        override val OP_LOAD         = "#22D3EE"
        override val OP_UNLOAD       = "#A78BFA"
        override val BAR_WAIGAO      = "#5B9CF5"
        override val BAR_LINGANG     = "#34D399"
        override val BAR_TAICANG     = "#FBA73B"
        override val BTN_IDLE    = R.drawable.bg_btn_refresh_idle
        override val BTN_LOADING = R.drawable.bg_btn_refresh_loading
        override val BTN_DONE    = R.drawable.bg_btn_refresh_done
        override val BTN_FAILED  = R.drawable.bg_btn_refresh_failed
        override val BTN_IDLE_TEXT    = "#4A90D9"
        override val BTN_LOADING_TEXT = "#E67E22"
        override val BTN_DONE_TEXT    = "#2ECC71"
        override val BTN_FAILED_TEXT  = "#E74C3C"
        // 胶囊分段控件
        override val SEG_CONTAINER_BG  = R.drawable.bg_segment_container
        override val SEG_ACTIVE_BG     = R.drawable.bg_segment_item_active
        override val SEG_ACTIVE_TEXT = "#FFFFFF"
        override val SEG_IDLE_TEXT   = "#8899CC"
        // 港区标签胶囊
        override val TAG_WAIGAO_BG    = R.drawable.bg_tag_waigao
        override val TAG_LINGANG_BG   = R.drawable.bg_tag_lingang
        override val TAG_TAICANG_BG   = R.drawable.bg_tag_taicang
        override val TAG_WAIGAO_TEXT  = "#8DBBFA"
        override val TAG_LINGANG_TEXT = "#5EE0B0"
        override val TAG_TAICANG_TEXT = "#FDBE6B"
        // 明日计划：区域行卡片背景（深色主题下用带色调的深底，文字仍为浅色，对比充足）
        override val AREA_TAICANG_BG  = R.drawable.bg_nd_card_taicang
        override val AREA_LINGANG_BG  = R.drawable.bg_nd_card_lingang
        override val AREA_OTHER_BG    = R.drawable.bg_nd_card_other
        override val AREA_SUMMARY_BG  = R.drawable.bg_nd_card_summary
        // 明日计划：区域标题胶囊（复用已有港区标签底色）
        override val AREA_TAG_TAICANG_BG = R.drawable.bg_tag_taicang
        override val AREA_TAG_LINGANG_BG = R.drawable.bg_tag_lingang
        override val AREA_TAG_OTHER_BG   = R.drawable.bg_tag_waigao
        override val AREA_TAG_TAICANG_TEXT = "#FDBE6B"
        override val AREA_TAG_LINGANG_TEXT = "#5EE0B0"
        override val AREA_TAG_OTHER_TEXT   = "#8DBBFA"
        // 明日计划：船名与靠离泊时间专用文字色
        override val PLAN_SHIP_TEXT = "#FFFFFF"
        override val PLAN_ETA_TEXT  = "#5CC8FA"
        override val PLAN_ETD_TEXT  = "#FF8A65"
        // 明日计划：下拉区域菜单
        override val AREA_MENU_BG            = R.drawable.bg_area_menu
        override val AREA_MENU_ITEM_TEXT     = "#C8D4EE"
        override val AREA_MENU_ITEM_ACTIVE_BG   = R.drawable.bg_segment_item_active
        override val AREA_MENU_ITEM_ACTIVE_TEXT = "#FFFFFF"
        override val AREA_MENU_SEPARATOR     = "#2C3857"
    }

    // 浅色主题（白天）
    object Light : ITheme {
        override val BG_ROOT         = "#F5F7FC"
        override val BG_HEADER       = "#E9EEFB"
        override val ROOT_BG         = R.drawable.bg_widget_root
        override val HEADER_BG       = R.drawable.bg_widget_header
        override val BG_ROW_ODD      = "#F5F7FC"
        override val BG_ROW_EVEN     = "#EBF0FB"
        override val TEXT_PRIMARY    = "#0F1B33"
        override val TEXT_SECONDARY  = "#5A6A8F"
        override val TEXT_TIMESTAMP  = "#1A2F6A"
        override val DIVIDER         = "#D5DDEE"
        override val NUM_POSITIVE    = "#0A7A55"
        override val NUM_NEGATIVE    = "#C0392B"
        override val NUM_ZERO        = "#8899BB"
        override val NUM_PLAN        = "#3A4F99"
        override val OP_LOAD         = "#0E7490"
        override val OP_UNLOAD       = "#6D28D9"
        override val BAR_WAIGAO      = "#2563EB"
        override val BAR_LINGANG     = "#059669"
        override val BAR_TAICANG     = "#D97706"
        override val BTN_IDLE    = R.drawable.bg_btn_refresh_idle
        override val BTN_LOADING = R.drawable.bg_btn_refresh_loading
        override val BTN_DONE    = R.drawable.bg_btn_refresh_done
        override val BTN_FAILED  = R.drawable.bg_btn_refresh_failed
        override val BTN_IDLE_TEXT    = "#1A4F8A"
        override val BTN_LOADING_TEXT = "#7A3A05"
        override val BTN_DONE_TEXT    = "#0D5C30"
        override val BTN_FAILED_TEXT  = "#7A1515"
        // 胶囊分段控件
        override val SEG_CONTAINER_BG  = R.drawable.bg_segment_container
        override val SEG_ACTIVE_BG     = R.drawable.bg_segment_item_active
        override val SEG_ACTIVE_TEXT = "#FFFFFF"
        override val SEG_IDLE_TEXT   = "#6677AA"
        // 港区标签胶囊
        override val TAG_WAIGAO_BG    = R.drawable.bg_tag_waigao
        override val TAG_LINGANG_BG   = R.drawable.bg_tag_lingang
        override val TAG_TAICANG_BG   = R.drawable.bg_tag_taicang
        override val TAG_WAIGAO_TEXT  = "#123A8F"
        override val TAG_LINGANG_TEXT = "#05603F"
        override val TAG_TAICANG_TEXT = "#7A3E00"
        // 明日计划：区域行卡片背景（浅色低饱和，深色文字对比充足）
        override val AREA_TAICANG_BG  = R.drawable.bg_nd_card_taicang
        override val AREA_LINGANG_BG  = R.drawable.bg_nd_card_lingang
        override val AREA_OTHER_BG    = R.drawable.bg_nd_card_other
        override val AREA_SUMMARY_BG  = R.drawable.bg_nd_card_summary
        // 明日计划：区域标题胶囊（复用已有港区标签底色）
        override val AREA_TAG_TAICANG_BG = R.drawable.bg_tag_taicang
        override val AREA_TAG_LINGANG_BG = R.drawable.bg_tag_lingang
        override val AREA_TAG_OTHER_BG   = R.drawable.bg_tag_waigao
        override val AREA_TAG_TAICANG_TEXT = "#7A3E00"
        override val AREA_TAG_LINGANG_TEXT = "#05603F"
        override val AREA_TAG_OTHER_TEXT   = "#123A8F"
        // 明日计划：船名与靠离泊时间专用文字色
        override val PLAN_SHIP_TEXT = "#0F1B33"
        override val PLAN_ETA_TEXT  = "#1D4ED8"
        override val PLAN_ETD_TEXT  = "#C62828"
        // 明日计划：下拉区域菜单
        override val AREA_MENU_BG            = R.drawable.bg_area_menu
        override val AREA_MENU_ITEM_TEXT     = "#3A4F99"
        override val AREA_MENU_ITEM_ACTIVE_BG   = R.drawable.bg_segment_item_active
        override val AREA_MENU_ITEM_ACTIVE_TEXT = "#FFFFFF"
        override val AREA_MENU_SEPARATOR     = "#D5DDEE"
    }
}
