# ShipWidget4 项目长期约定

Android 桌面小组件（AppWidget + RemoteViews），包名 `com.example.shipwidget`。
compileSdk 34 / minSdk 26 / Kotlin / Gradle 项目，无 Gradle Wrapper 之外的额外构建工具。

## 构建
- 命令行构建（不依赖 Android Studio）：
  ```bash
  cd D:/doc/haitong/ShipWidget4
  export JAVA_HOME="/c/Users/41833/.jdks/jbr-21.0.11"
  ./gradlew :app:assembleDebug
  ```
- 产物：`app/build/outputs/apk/debug/app-debug.apk`
- Android SDK 路径在 `local.properties`（`D:\androidsdk`）。
- 首次/新增依赖需联网。
- 工具链：AGP 9.4.0 / Kotlin 2.2.10 / KSP 2.2.10-2.0.2 / Gradle 9.9.0-milestone-1（腾讯镜像）。

## 依赖版本红线
- **Room 不得低于 2.7.0**（当前 2.8.5）。Room 2.6.x 的 KSP 处理器在「返回 Unit 的 DAO 方法」上会崩：
  `IllegalStateException: unexpected jvm signature V`（KSP2 给 `Unit` 的 JVM 签名是 `"V"`，旧 Room 不认；
  上游修复见 google/ksp#2177，Room 2.7.0-alpha11）。
- **AGP 9.x 下 KSP1 已不可用**（`ksp.useKSP2=false` 不是可选项），此类 KSP/Room 兼容问题只能从 Room 侧修。
- Room 2.7.0 起 `room-ktx` 已并入 `room-runtime`，不要再单独声明 `room-ktx`。
- 升级 Room 前先查 aar-metadata：`room-runtime-android:2.8.5` 是 `minCompileSdk=34`，
  即**不需要**动 compileSdk（仍为 34）。

## 两条数据链路必须严格分离（重要架构约定）
- **「全部」标签**：`api_data`（`ShipApiResponse`）→ `ShipRemoteViewsService` +
  `ShipRemoteViewsFactory` → `widget_row_item.xml`。列：码头/泊位|船名|装/卸|实际|计划|剩余。
- **「明日计划」标签**：`GET /DayPlan/Next` → `NextDayPlanResponse` →
  `NextDayPlanRemoteViewsService` + `NextDayPlanRemoteViewsFactory` →
  `widget_tomorrow_summary.xml` + `widget_tomorrow_row.xml`。
- 禁止把「明日计划」转成 `ShipApiResponse`，禁止复用「全部」的行布局与列表服务。

## 「明日计划」功能规则
- 数据源唯一：`http://wx.haitongauto.com/DayPlan/Next`（HTML，Jsoup 解析）。
- 会话：先 `GET /?openid={OPENID}&hex={hex}` 拿 `ASP.NET_SessionId`，由 OkHttp CookieJar 动态管理，
  **绝不写死 SessionId**。
- hex：`Random.nextInt()`（32 位有符号，可为负），缓存 hex + 生成时间，
  `DayPlanConfig.HEX_TTL_MS = 5min` 内复用、超时才重生成。**无后台轮询/定时器**。
- 请求时机：切入「明日计划」即请求（每次切入都重新拉）；离开该标签立即取消在途请求；
  其他标签下对 `/DayPlan/Next` 与首页的请求数必须为 0。
- 失败：保留上一次成功数据（`next_day_plan_response`），仅标记 `day_plan_failed`，
  UI 提示"更新失败/上次更新"。
- 解析：保持服务器原始顺序；**不去重、不按港区重新分组、不自行按日期筛选**；
  泊位名/序号/船名"为空则继承最近一次出现值"；汇总保留服务器原始串（如 `2847+0`）不换算。
- `OPEN_ID` 集中在 `DayPlanConfig.kt`，失效（页面出现"请先注册"）时只改这一处。

## 主题
`WidgetTheme.Dark` / `WidgetTheme.Light` 两套色板，经 `ITheme` 接口取色；
明暗由 `ThemeUtils.isDarkMode()` 决定。新增 UI 必须两套 theme 都取色，不要硬编码单色。

## 交互
`seg_all`（「全部 ▾」/「明日计划 ▼」）是视图模式入口：
- ALL 模式 → 经 PendingIntent 拉起透明 `FilterMenuActivity`（`@style/Theme.Transparent`）弹
  PopupMenu（全部/明日计划），写 `widget_plan_mode` 后发 `ACTION_REFRESH_MODE` 广播。
- TOMORROW 模式 → 广播 `ACTION_TOGGLE_AREA_MENU` 开关「区域」下拉面板（`area_menu_panel`，
  Widget 内嵌，紧贴标签下方，非 Dialog）。菜单项 全部/太仓/临港/其他 + 底部「退出明日计划」。

外六/临港/太仓三标签留在 `segment_container` 内，仅 ALL 模式可见。

## 明日计划区域（纯 UI）
- `NextDayPlanArea { ALL, TAICANG, LINGANG, OTHER }`，`NextDayPlanAreaResolver.resolve(berth)`
  只看 berth 字段（含"太仓"/"临港"分别归类，其余→OTHER）。
- 区域只用于**行背景着色 + 本地过滤 + 区域标题行**，**绝不重排** `NextDayPlanResponse.plans`。
- 区域筛选写每实例偏好 `next_day_area_$id`（默认 ALL）；切换区域**不发起任何网络请求**。
- 区域配色在 `ITheme.AREA_*`，深/浅主题各一套低饱和色，保证文字对比度。
