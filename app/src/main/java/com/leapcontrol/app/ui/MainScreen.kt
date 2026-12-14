package com.leapcontrol.app.ui

import android.graphics.Matrix
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.leapcontrol.app.AppUpdateInfo
import com.leapcontrol.app.R
import com.leapcontrol.app.SessionVerdict
import com.leapcontrol.app.UpdateCheckResult
import com.leapcontrol.app.VehicleReminders
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// ============================================================================
// 雾化遮罩（以车模正中心为圆心的椭圆）—— 调参入口，改这里即可，不用动下面的布局
// ----------------------------------------------------------------------------
// 作用：场景主景（山脊 / 云团 / 星点 / 灯）落在上半屏 38% 以上，而首页文字（车名 /
//       续航大字 / 里程行）正好在它后面，不加这层小字会被画面细节吃掉。
// 形状：圆心在「车模正中心」，越往外越浓。车模所在的位置最通透，往四周呈圆弧发散
//       逐渐起雾 —— 过渡是一条圆弧而不是一条横直线，衔接更自然，车模也不会被压灰。
// ============================================================================

/** 车模上沿到内容顶部的距离（照 HomeScreen 的实际布局量出来）：
 *  车名 33 + 更新时间行 16 + 间距 16 + 续航区 78 + 充电中心 24 + 间距 4。
 *  v0.2.1 起顶栏固定在顶部、车模与上方模块间距被压缩（充电中心 14→8、车模前 8→4、快捷控车上 10→6），
 *  车模整体上移约 12dp，这里同步减 12。 */
private val HEADER_VEIL_CONTENT_HEIGHT = 176.dp

/** 车模自身高度（HomeScreen 里固定 200dp）。圆心 = 车模上沿 + 一半。 */
private val CAR_ARTWORK_HEIGHT = 200.dp

/** 椭圆的纵向半径：从车模中心到最外圈。屏幕顶端大致正好落在最外圈上。 */
private val HEADER_VEIL_RADIUS_Y = 320.dp

/**
 * 横向半径 = 纵向半径 × 该倍率。
 * 竖屏是「高远大于宽」，用正圆的话画面左右两侧会跟着一起糊死；把横向拉开（>1）之后，
 * 左右两侧只走到过渡曲线的前 40% 左右，发散更缓，更像环境雾而不是一个圆洞。
 * 调小 = 两侧更浓，调大 = 两侧更透。
 */
private val HEADER_VEIL_RADIUS_X_RATIO = 1.55f

/**
 * 雾化曲线：Pair(归一化椭圆半径 0~1, 该处不透明度 0~1)。
 *   · 想整体更糊 / 更透：同步增减每一行第二个数（保持曲线形状）
 *   · 想让雾扩得更大 / 收得更紧：改 HEADER_VEIL_RADIUS_Y
 *   · 想让左右两侧更浓 / 更淡：改 HEADER_VEIL_RADIUS_X_RATIO
 * 圆心处是 0 —— 车模正中最通透，从它往外才逐渐起雾。
 */
private val HEADER_VEIL_STOPS = arrayOf(
    0.00f to 0.00f,   // 车模正中：完全通透
    0.15f to 0.04f,   // 车模内部
    0.28f to 0.16f,   // 车模上 / 下沿附近
    0.40f to 0.36f,
    0.52f to 0.55f,   // 里程行 13sp
    0.66f to 0.68f,   // 续航大字 40sp
    0.80f to 0.75f,   // 车名 20sp
    0.92f to 0.78f,
    1.00f to 0.78f,   // 屏幕顶端：最浓，再往外保持不变
)

/**
 * 所有「指向外部」的入口是否显示：
 * 开源协议与致谢（「我的」页、隐私条款页）、意见反馈、开源项目地址（「关于」页）。
 *
 * 2026-11-09 按用户要求全部隐藏 —— 这个包只在小圈子里自用，
 * 任何把用户往外引的入口（问卷、GitHub、致谢名单）都不该出现在界面上。
 * 页面与路由都保留：将来若要重新开放，把这里改回 true 即可，不用翻改四处代码。
 */
internal const val SHOW_EXTERNAL_ENTRIES = false

internal const val SHOW_UPDATE_CHECK = false

/** 二级页路由：「我的」页 → 设置 / 个性化 / 玩法说明 / 关于（内嵌 免责声明、隐私条款）/ 车模外观 / 开源协议 */
enum class SettingsPage {
    SETTINGS,
    PERSONALIZATION,
    PLAYBOOK,
    CAR_APPEARANCE,
    /** 个性化 → 车模外观 → 车辆行驶动效。 */
    CAR_MOTION,
    ABOUT,
    DISCLAIMER,
    PRIVACY,
    OPEN_SOURCE,

    /**
     * 「支持作者」：展示收款码、可保存到相册。
     *
     * 只在公开版（[PERSONAL_EDITION]）的路由里出现 —— 完整版的「我的」页不显示
     * 这个入口，但路由保留着，省得分叉处的差异从「一个开关」扩散成两套导航。
     */
    SUPPORT,
}

/** 底部 Dock：零控 / 零记 / 我的 */
@Composable
fun MainScreen(
    runtime: AppRuntime,
    onLogout: () -> Unit,
) {
    val reminderContext = LocalContext.current
    val reminderRevision by VehicleReminders.revision.collectAsState()
    val reminderVin = runtime.session.selectedVin
    val unreadReminders = remember(reminderVin, reminderRevision) {
        VehicleReminders.unread(reminderContext, reminderVin)
    }
    var tab by remember { mutableIntStateOf(0) }
    // 零记总开关（设置 → 零记）。关掉后底部只剩「零控 / 我的」两格。
    val journalEnabled by runtime.journalEnabled
    // 选中项用「目标 tab 编号」存（0 零控 / 1 零记 / 2 我的），DockBar 要下标时再换算：
    // 直接把下标当状态的话，零记一关，下标 1 就从「零记」变成「我的」，页面会突然自己切走。
    val tabIds = remember(journalEnabled) {
        if (journalEnabled) listOf(0, 1, 2) else listOf(0, 2)
    }
    LaunchedEffect(journalEnabled) {
        // 正停在零记那一格时把它关掉 —— 回到首页，别留在一个已经不存在的 tab 上
        if (!journalEnabled && tab == 1) tab = 0
    }
    var settingsPage by remember { mutableStateOf<SettingsPage?>(null) }
    // 二级页返回栈：「关于 → 隐私条款 → 开源协议」这种链条要能逐级退回。
    // 之前没有栈，系统返回手势（或返回键）找不到可退的层级，会直接把 Activity 关掉。
    val settingsStack = remember { mutableStateListOf<SettingsPage>() }
    /**
     * 进入二级页：把当前页压栈，返回时就能原路回到上一级。
     *
     * 目标页若已经在栈里（比如「隐私条款 ⇄ 开源协议」），
     * 就当成「回退到它」处理并截断栈，否则来回点几次会叠出一长串重复项，
     * 返回键要按很多下才出得来。
     */
    fun openSettings(target: SettingsPage) {
        val current = settingsPage
        if (current == null) {
            settingsPage = target
            return
        }
        if (current == target) return
        val existing = settingsStack.indexOf(target)
        if (existing >= 0) {
            while (settingsStack.size > existing) settingsStack.removeAt(settingsStack.lastIndex)
            settingsPage = target
            return
        }
        settingsStack.add(current)
        settingsPage = target
    }
    /** 退一级：栈空则回「我的」页本体（settingsPage = null）。 */
    fun closeSettings() {
        settingsPage = if (settingsStack.isEmpty()) {
            null
        } else {
            settingsStack.removeAt(settingsStack.lastIndex)
        }
    }

    // 「从 App 外面点进来」要直达的页面：桌面小组件 / 磁贴发现没设控车密码时，
    // 会带着 extra 把 App 拉起来，这里接住并直接落到密码设置。
    // 只弹 toast 不够 —— 后台 toast 在不少 ROM 上会被吞掉，用户看到的就是「点了没反应」。
    var startWithPin by remember { mutableStateOf(false) }
    // 「登录已失效」对话框：由桌面小组件 / 控制中心磁贴带 RELOGIN 进来时弹出。
    // 光靠 toast 和卡片上的一行小字，用户不知道「哪个操作能修好它」——
    // 这里给一个明确的按钮，点完直接回登录页。
    var showRelogin by remember { mutableStateOf(false) }
    val reloginScope = rememberCoroutineScope()
    val navContext = LocalContext.current.applicationContext

    /**
     * 核实一次「是不是真的登录失效」，真的才允许弹那个不可关闭的框。
     *
     * 为什么不能只信本地标记：标记是**过去某次失败**留下的记忆。控车那条路以前
     * 不会提前续期 token，token 一过期就回 result=39，被记成「登录失效」；
     * 而同一时刻后台任何一次车况刷新都会把 token 续上 —— 用户就这样落进
     * 「弹了失效、点稍后照样能控车」的怪圈（2026-11-08 反馈）。
     *
     * 现在弹之前先问一次鉴权接口（[AppRuntime.verifySessionVerdict]，轻量、不耗车电）：
     * - 续得上 → 撤标记、不弹，控车照常；
     * - 续不上 → 弹，且这次**没有「稍后」**；
     * - 判不了（弱网）→ 不弹：离线时连登录都做不到，把人锁进框里只会更没法用。
     *
     * 用 Mutex 串一下：桌面点进来的 nav 意图和 [ControlFailure.expiredEvents] 常常同时到，
     * 不串会连发两次探针。
     */
    val probeMutex = remember { Mutex() }
    suspend fun confirmExpired(): Boolean = probeMutex.withLock {
        if (showRelogin) return@withLock true
        runtime.verifySessionVerdict() == SessionVerdict.EXPIRED
    }

    val navTarget by AppNavRequest.target.collectAsState()
    LaunchedEffect(navTarget) {
        val target = navTarget ?: return@LaunchedEffect
        AppNavRequest.consume()
        when (target) {
            AppNavRequest.OP_PASSWORD -> {
                // 先切到「我的」，这样从设置退回时人是站在对的 tab 上
                tab = 2
                startWithPin = true
                openSettings(SettingsPage.SETTINGS)
            }
            // 只有**核实过**确实失效才弹：万一用户刚重新登录过，
            // 桌面上那张旧卡片的 RELOGIN 就不该再吓人一跳
            AppNavRequest.RELOGIN -> if (ControlFailure.isSessionExpired(navContext)) {
                showRelogin = confirmExpired()
            }
        }
    }

    /**
     * 「登录已失效」的两个非桌面来源：
     *
     * 1. **进 App 时标记还在**（上次被拒过，或者刚在别处失败过）→ 核实后补弹一次。
     *    不弹的话，用户从桌面点进来什么提示都没有，可一按控车就被拒，像是 App 坏了。
     * 2. **App 内又发现失效**（[ControlFailure.expiredEvents]：控车被本地门禁拦下、
     *    或磁贴在本进程里失败）→ 当场核实并弹框。
     *
     * 2026-11-08 用户要求：报了这个错就必须重新登录，不能点一下「稍后」继续用。
     * 所以这个框没有「稍后」，也点不掉（见 [ReloginDialog]）。
     */
    LaunchedEffect(Unit) {
        if (ControlFailure.isSessionExpired(navContext)) showRelogin = confirmExpired()
        ControlFailure.expiredEvents.collect { showRelogin = confirmExpired() }
    }
    // 首页是否停在「主界面」（打开充电中心 / 空调 / 体检等二级页时为 false）。
    // 动态场景只在零控首页主界面跑动画，其余界面一律用主题色渐变。
    var homeOnMainPage by remember { mutableStateOf(true) }
    // 车模是否滑出视口：HomeScreen 通过 onCarModelGoneChange 上报。
    // 车模消失后场景层也要跟着隐去、换成纯色，避免画面细节干扰下方文字，提高可读性。
    // 刻意**不**用 by 解包：这两个值每次滑动都会变一次，在 MainScreen 的组合期读它们，
    // 会让整页（HomeScreen 两百多个节点）跟着重组 —— 而那一刻用户正好在滑动。
    // 以 State 形式传给下面专门的小 composable，让它们各自在自己的作用域里读。
    val carModelGone = remember { mutableStateOf(false) }
    // 首页是否正在滑动：滑动期间冻结动态场景。
    // 24s 一循环的慢动画在滑动时根本看不清，却要和滚动抢同一帧预算，冻结它最划算。
    val homeScrolling = remember { mutableStateOf(false) }
    // 首页下拉过一屏后，底部「零控」那一格换成用户给的「回到顶部」图标。
    // 只在越过阈值时变一次（HomeScreen 用 snapshotFlow 上报），不是每帧都变，
    // 所以 MainScreen 不会跟着滚动反复重组。
    var homePastOneScreen by remember { mutableStateOf(false) }
    LaunchedEffect(tab) {
        // 切到别的 tab 时清掉：回来后 HomeScreen 会按它恢复出来的滚动位置重新上报，
        // 免得在别的页面（甚至刚切回来那一瞬）还挂着「回到顶部」。
        if (tab != 0) homePastOneScreen = false
    }
    val dockBackToTop = tab == 0 && homeOnMainPage && homePastOneScreen
    // 设置 → 首页外观 → 回到顶部按钮：默认只回顶，选了「回顶 + 刷新」才额外拉车况。
    // 读 runtime 的 State，设置里一改、退回首页立刻生效。
    val backToTopWithRefresh by runtime.backToTopWithRefresh
    var appearance by remember { mutableStateOf(runtime.appearanceMode()) }
    // 两个主题槽位：浅色槽 / 深色槽。外观模式只决定「现在取哪一格」。
    // 跟随系统时两格都参与（白天一格、夜里一格），锁定模式只用得到对应那一格。
    var lightThemeId by remember { mutableStateOf(runtime.lightThemeId()) }
    var darkThemeId by remember { mutableStateOf(runtime.darkThemeId()) }
    // 快捷切换配置（小白点 / 点击切换 / 关闭）：读 State 才能「设置里一改、退回首页立刻生效」
    val quickSwitch by runtime.quickSwitch
    // 自定义背景的版本号（0 = 那张图不存在）。用来判断「车模这一块是不是正显示用户自己的壁纸」，
    // 攒在 MainScreen 里算一次，别让 HomeScreen 里那几个分支各算一遍。
    val customBackdropState by runtime.customBackdrop
    // 实时帧率浮层（设置 → 显示 → 显示帧率）
    val frameStatsVisible by runtime.frameStatsVisible
    // App 是否在前台：进后台就暂停解码，别在看不见的时候继续耗电
    var resumed by remember { mutableStateOf(true) }
    // 版本更新弹窗：检测到 GitHub 新版本且未忽略该版本时，启动后自动弹出
    var showUpdateDialog by remember { mutableStateOf(false) }
    var pendingUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    // 更新包下载状态：仓库已公开，下载全程匿名走 GitHub API
    var updateDownloading by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableStateOf<Float?>(null) }
    var updateDownloadError by remember { mutableStateOf<String?>(null) }
    // 最小化：弹窗收起、下载照跑，底部留一条悬浮进度条
    var updateMinimized by remember { mutableStateOf(false) }
    val updateScope = rememberCoroutineScope()

    val systemInDark = isSystemInDarkTheme()
    // 明暗来源只有一处：始终浅色/始终深色由模式锁死，跟随系统看手机
    val dark = ThemeResolver.isDark(appearance, systemInDark)
    // 生效主题：按明暗取对应槽位，槽里类型不对时自动回落到该类型默认主题
    val season = ThemeResolver.activeTheme(appearance, dark, lightThemeId, darkThemeId)
    val activeSeasonId = season.id
    // 用户自己的壁纸正在生效 → 车模侧的快捷换壁纸入口收起（原因见 QuickSwitchLock）。
    // 两个条件都必需：主题槽位选的是「我的壁纸」**且**当前明暗那一侧确实有图；
    // 图被移除后槽位还指着 custom，这时铺出来的是纯渐变，再锁住入口就没法换了。
    val themeCustomLocked = season.custom &&
        (if (dark) customBackdropState.night else customBackdropState.day) > 0L
    // ---- 快捷换壁纸（车模右上角的呼吸小白点）----
    // 在当前壁纸所属的池子里随机换一套：浅色只在日间池、深色只在夜间池、
    // 只在当前明暗那一侧的主题池里换，规则见 ThemeResolver.randomSwitch。
    // 只写「正在显示的那一侧槽位」，也不改外观模式 —— 用户点的是换张壁纸，不是换模式。
    // 注意：相伴卡上的那个点是换「卡片背景」，走 runtime.randomizeOwnershipBackdrop，别接到这里。
    val randomizeTheme = {
        val pick = ThemeResolver.randomSwitch(appearance, systemInDark, lightThemeId, darkThemeId)
        if (pick.lightThemeId != lightThemeId) {
            runtime.setLightThemeId(pick.lightThemeId)
            lightThemeId = pick.lightThemeId
        }
        if (pick.darkThemeId != darkThemeId) {
            runtime.setDarkThemeId(pick.darkThemeId)
            darkThemeId = pick.darkThemeId
        }
    }
    // ---- 壁纸自动反色（用户说的「字跟着背景反色」）----
    // 用户上传的图完全不可控：浅色模式配一张夜景，深色字就直接糊在黑图上。
    // 按壁纸的平均亮度决定内容色：亮底配深字、暗底配浅字。
    // 只对「我的壁纸」生效 —— 内置 50 套主题的底色与文字本来就配套，
    // 不参与判定，免得换主题时观感莫名变了。
    val wallpaperAutoContrast by runtime.wallpaperAutoContrast
    LaunchedEffect(season.custom, dark, customBackdropState.revision) {
        if (!season.custom) return@LaunchedEffect
        // 补算老壁纸的亮度：要解码位图，只能在协程里做，绝不能落进组合期
        runtime.ensureWallpaperLuma(
            if (dark) CustomBackdropKind.WALLPAPER_NIGHT else CustomBackdropKind.WALLPAPER_DAY,
        )
    }
    val contentDark = WallpaperContrast.contentDark(
        luminance = if (season.custom) customBackdropState.luma(dark) else null,
        fallbackDark = dark,
        enabled = season.custom && wallpaperAutoContrast,
    )

    // 主题色跟着季节走：卡片描边、柱状图、强调元素都用它。
    // 自定义壁纸（season.custom）例外：颜色从壁纸里提取，取不到再退回主题自带的那一档 ——
    // 否则一张蓝色海景壁纸配默认的灰绿强调色，整页会显得脏。
    val wallpaperAccent = if (season.custom) {
        // 壁纸主色按明暗存了两份，各自规整到可用明度区间（浅色 0.44~0.58 / 深色 0.66~0.80）。
        // 反色后要取对应那一档，否则深底上顶着一个中明度的强调色，会闷得看不出是强调色。
        (runtime.customWallpaperAccent(contentDark) ?: runtime.customWallpaperAccent(dark))
            ?.let { Color(it) }
    } else {
        null
    }
    val themeAccent = wallpaperAccent ?: season.accent(contentDark)
    val colors = remember(contentDark, themeAccent) { appColors(contentDark, themeAccent) }
    // 页面底色渐变与 Material 配色只在「主题 / 明暗」变化时重建。
    // 每次重组都 new 一个 Brush 会让下层所有 draw 缓存失效，等于白做优化。
    val pageGradient = remember(season.id, contentDark) {
        Brush.verticalGradient(season.gradient(contentDark))
    }
    val materialScheme = remember(contentDark, themeAccent, colors.bgTop) {
        if (contentDark) {
            darkColorScheme(primary = themeAccent, background = colors.bgTop)
        } else {
            lightColorScheme(primary = themeAccent, background = colors.bgTop)
        }
    }

    // 状态栏/导航栏透明，图标颜色随主题；关闭手势条对比度蒙层，让渐变一直透到底
    // 前后台事件：回前台恢复播放，进后台暂停
    LaunchedEffect(Unit) {
        ForegroundSignal.events.collect { resumed = true }
    }
    LaunchedEffect(Unit) {
        ForegroundSignal.pauseEvents.collect { resumed = false }
    }
    // 启动后检测一次 GitHub 更新；确有新版本且未对该版本选择「不再提醒」才弹窗。
    // 开关 SHOW_UPDATE_CHECK 关闭时整段不执行，App 不会主动联网查版本。
    // 频率由「我的 → 检查更新」右侧的「设置更新频率」决定（关闭 / 每次启动 / 7 / 14 / 30 天）：
    // 只有距上次成功检测期满才联网，OFF 档直接跳过 —— 这就是「仅手动检查更新」。
    LaunchedEffect(Unit) {
        if (!SHOW_UPDATE_CHECK) return@LaunchedEffect
        if (!runtime.shouldAutoCheckUpdate()) return@LaunchedEffect
        val result = runCatching { runtime.checkForUpdate() }.getOrNull()
        if (result is UpdateCheckResult.Newer && result.info.version != runtime.dismissedVersion()) {
            pendingUpdate = result.info
            updateMinimized = false
            showUpdateDialog = true
        }
    }

    val view = LocalView.current
    val activity = LocalContext.current as? ComponentActivity
    val density = LocalDensity.current
    // 状态栏高度（px）：圆弧遮罩的圆心要按它往下偏移，不同机型才对得齐。
    // 组合期拿不到 insets 时兜底 24dp（Android 状态栏的最小高度）
    val statusBarTopPx = remember(view, density) {
        val insetPx = androidx.core.view.ViewCompat.getRootWindowInsets(view)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())?.top ?: 0
        if (insetPx > 0) insetPx.toFloat() else with(density) { 24.dp.toPx() }
    }
    DisposableEffect(contentDark) {
        activity?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !contentDark
                isAppearanceLightNavigationBars = !contentDark
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
        }
        onDispose { }
    }

    // ---- 系统返回（返回键 / 左右滑返回手势）----
    // 层级：二级页 → 二级页的上一级 → 所属 Tab 回到零控首页 → 最后才交给系统退出。
    // 以前完全没有拦截，在任意二级页划一下手势就直接 finish 掉 Activity，
    // 看起来就像「一滑就退出 App」。内层页面（HomeScreen / JournalScreen）自己注册的
    // BackHandler 会覆盖这里，因为它在组合顺序上更靠后。
    BackHandler(enabled = settingsPage != null) { closeSettings() }
    BackHandler(enabled = settingsPage == null && tab != 0) { tab = 0 }

    ProvideAppColors(dark = contentDark, accent = themeAccent) {
        MaterialTheme(
            colorScheme = materialScheme,
        ) {
            // 二级页（设置 / 个性化 / 车模外观 / 关于 / 开源协议与致谢，
            // 关于内嵌 免责声明 与 隐私条款 两个子页）：
            // 非首页一律铺当前主题的主题色渐变（不跑场景动画）
            if (settingsPage != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(pageGradient),
                ) {
                    when (settingsPage) {
                        SettingsPage.SETTINGS -> SettingsScreen(
                            runtime = runtime,
                            onBack = { closeSettings() },
                            startWithPin = startWithPin,
                            onPinDialogShown = { startWithPin = false },
                        )

                        SettingsPage.PERSONALIZATION -> PersonalizationScreen(
                            runtime = runtime,
                            mode = appearance,
                            onModeChange = { mode ->
                                runtime.setAppearanceMode(mode)
                                appearance = mode
                            },
                            lightThemeId = lightThemeId,
                            darkThemeId = darkThemeId,
                            activeThemeId = activeSeasonId,
                            systemDark = systemInDark,
                            // 选完主题由 ThemeResolver 统一算出「模式 + 两槽」，
                            // 这里只负责落盘并同步内存状态，不做第二套判断
                            onApplyPick = { pick ->
                                if (pick.mode != appearance) {
                                    runtime.setAppearanceMode(pick.mode)
                                    appearance = pick.mode
                                }
                                runtime.setLightThemeId(pick.lightThemeId)
                                runtime.setDarkThemeId(pick.darkThemeId)
                                lightThemeId = pick.lightThemeId
                                darkThemeId = pick.darkThemeId
                            },
                            onOpenCarAppearance = { openSettings(SettingsPage.CAR_APPEARANCE) },
                            onOpenMotion = { openSettings(SettingsPage.CAR_MOTION) },
                            onBack = { closeSettings() },
                        )

                        // 玩法说明：「我的」页的常驻入口（首页右上角那个图标可以被关掉，
                        // 关掉之后这一页就没有别的入口了，所以这里必须留一个）
                        SettingsPage.PLAYBOOK -> PlaybookScreen(
                            onBack = { closeSettings() },
                            journalEnabled = journalEnabled,
                            onOpenAmapConsole = { runtime.openExternal(AmapConsoleUrl) },
                        )

                        // 车模外观从个性化进，返回也回个性化 —— 别让用户按一次返回直接掉回「我的」
                        SettingsPage.CAR_APPEARANCE -> CarAppearanceScreen(
                            runtime = runtime,
                            onBack = { closeSettings() },
                        )

                        // 动效设置：从个性化里的「行驶动效」进，返回也回个性化（closeSettings 出栈）
                        SettingsPage.CAR_MOTION -> CarMotionScreen(
                            runtime = runtime,
                            onBack = { closeSettings() },
                        )

                        SettingsPage.ABOUT -> AboutScreen(
                            runtime = runtime,
                            onBack = { closeSettings() },
                            onOpenDisclaimer = { openSettings(SettingsPage.DISCLAIMER) },
                            onOpenPrivacy = { openSettings(SettingsPage.PRIVACY) },
                        )

                        SettingsPage.DISCLAIMER -> DisclaimerScreen(onBack = { closeSettings() })

                        SettingsPage.PRIVACY -> PrivacyScreen(
                            onBack = { closeSettings() },
                            onOpenOpenSource = { openSettings(SettingsPage.OPEN_SOURCE) },
                        )

                        SettingsPage.OPEN_SOURCE -> OpenSourceScreen(
                            onBack = { closeSettings() },
                        )

                        SettingsPage.SUPPORT -> SupportScreen(
                            onBack = { closeSettings() },
                            onOpenOpenSource = { openSettings(SettingsPage.OPEN_SOURCE) },
                        )

                        null -> Unit
                    }
                }
                return@MaterialTheme
            }

            // 根布局铺四季渐变，系统栏区域与内容同源
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(pageGradient),
            ) {
                // ---- 自定义壁纸：铺满整页（只有选中「我的壁纸」时才画）----
                // 画在最底层、渐变之上：上面那层薄纱按内容色选白/黑，
                // 保证车名与卡片在任意壁纸上都能读清。
                CustomWallpaperLayer(
                    runtime = runtime,
                    // 取哪张图跟外观模式走（日间图 / 夜间图）
                    dark = dark,
                    enabled = season.custom,
                    // 薄纱颜色跟内容色走：反色后深字配白纱、浅字配黑纱
                    contentDark = contentDark,
                )

                // ---- 主题场景：只画在页面上半部分，往下淡出到看不见 ----
                // 场景覆盖「屏幕顶端 → 空调控件上沿」，车模与快捷控车压在已经淡化的画面上；
                // 不在首页主界面 / 进后台 / 正在滑动时都改用固定相位，完全静止、省电、也省帧。
                //
                // 「是否在滑动」「车模是否滑出」这两个值都会在滑动过程中变化，绝不能在本函数
                // 的组合期直接读：一读就让整个 MainScreen 重组（连带 HomeScreen 两百多个节点），
                // 而那一刻正好是用户手指在屏上的时候，表现出来就是「滑动一起手先卡一下」。
                // 所以把它们以 State 形式交给下面两个小 composable，让重组只发生在它们内部。
                val sceneAlpha: State<Float> = rememberSceneAlpha(carModelGone)
                // ---- 雾化遮罩：以车模正中心为圆心，向外圆弧发散 ----
                // 圆心处完全通透（车模不被压灰），越往四周越浓，屏幕顶端最浓。
                // 取内容色那一档：反色后背景深浅变了，雾色也得跟着换，
                // 否则深底上压一层浅雾，反而把车名糊掉。
                val veilColor = season.gradient(contentDark).first()
                val veilRadiusY = with(density) { HEADER_VEIL_RADIUS_Y.toPx() }
                val veilCenterY = statusBarTopPx + with(density) {
                    (HEADER_VEIL_CONTENT_HEIGHT + CAR_ARTWORK_HEIGHT / 2).toPx()
                }
                val veilBrush = remember(veilColor, veilRadiusY, veilCenterY, season.veilAlphaScale) {
                    radialVeilBrush(veilColor, veilCenterY, veilRadiusY, season.veilAlphaScale)
                }
                // 场景层统一用 graphicsLayer 做透明度，动画期间不触发重组
                val sceneModifier = Modifier.graphicsLayer { alpha = sceneAlpha.value }

                SceneLayer(
                    theme = season,
                    dark = dark,
                    // 这里读的是低频状态（切 Tab、进出二级页、前后台），不会每帧变
                    active = tab == 0 && homeOnMainPage && resumed,
                    scrolling = homeScrolling,
                    veilBrush = veilBrush,
                    modifier = sceneModifier,
                )
                Scaffold(
                    containerColor = Color.Transparent,
                    // 关掉 Scaffold 自带的状态栏/导航栏 inset，避免和页面内 statusBarsPadding 叠加
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    bottomBar = {
                        DockBar(
                            // 零记被关掉时 DockBar 只有两项，下标要跟着重算
                            selectedIndex = tabIds.indexOf(tab).coerceAtLeast(0),
                            onSelect = { index ->
                                val target = tabIds[index]
                                if (target == tab) {
                                    // 第一格重复点：走一次性事件，不用 tab 状态当触发器 ——
                                    // 切 Tab 回来时首页子树重建会把旧状态当成新请求重放一遍。
                                    // 只有两种情形顺带刷新：① 点的是普通「零控」格（老口径）；
                                    // ② 已是回顶图标、且设置里选了「回顶 + 刷新」。
                                    // **默认回顶按钮只滚回顶部**，不拉车况、不费车电（2026-11-07 用户定稿）。
                                    // 另外两格重复点不做任何事，避免误触拉车况。
                                    if (target == 0) {
                                        if (!dockBackToTop || backToTopWithRefresh) {
                                            HomeActions.refresh()
                                        }
                                        HomeActions.scrollToTop()
                                    }
                                } else {
                                    tab = target
                                }
                            },
                            items = buildList {
                                // 下拉过一屏后第一格变成「回到顶部」：图标直接用用户给的那张 PNG，
                                // 不自绘、不染色，图标下面不写文案（用户 2026-11-07 定稿），
                                // 用 BACK_TO_TOP_ICON_SIZE（36dp 的 125%）并在导航栏里高度居中。
                                // 浅色 / 深色各一版同形状素材（颜色分别调柔和），DockBar 按主题挑；
                                // 切换由 DockBar 做淡入淡出。点击默认只回顶，是否刷新看设置。
                                add(
                                    if (dockBackToTop) {
                                        NavItem(
                                            "回到顶部",
                                            iconRes = R.drawable.ic_nav_back_to_top,
                                            iconResDark = R.drawable.ic_nav_back_to_top_dark,
                                            tintIcon = false,
                                            showLabel = false,
                                            iconSize = BACK_TO_TOP_ICON_SIZE,
                                        )
                                    } else {
                                        NavItem("零控", iconRes = R.drawable.ic_nav_car)
                                    },
                                )
                                // 「零记」：用车目标 / 用车成本 / 城市打卡，数据全部只存本机。
                                // 设置里可以整个关掉，关掉后这一格不再出现。
                                if (journalEnabled) {
                                    add(NavItem("零记", iconRes = R.drawable.ic_nav_map))
                                }
                                add(NavItem("我的", iconRes = R.drawable.ic_nav_person))
                            },
                        )
                    },
                ) { padding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                    ) {
                        when (tab) {
                            0 -> HomeScreen(
                                runtime = runtime,
                                onLogout = onLogout,
                                onOpenSkin = { openSettings(SettingsPage.PERSONALIZATION) },
                                // 两处快捷切换各管一摊：车模换主题壁纸，相伴卡换卡片背景
                                onRandomTheme = randomizeTheme,
                                onRandomBackdrop = { runtime.randomizeOwnershipBackdrop() },
                                quickSwitch = quickSwitch,
                                themeCustomLocked = themeCustomLocked,
                                onMainPageChange = { homeOnMainPage = it },
                                onCarModelGoneChange = { carModelGone.value = it },
                                onScrollingChange = { homeScrolling.value = it },
                                onPastOneScreenChange = { homePastOneScreen = it },
                            )

                            1 -> JournalScreen(runtime = runtime)

                            else -> ProfileScreen(
                                runtime = runtime,
                                onLogout = onLogout,
                                onOpenPage = { openSettings(it) },
                            )
                        }
                    }
                }
            }

            // ---- 实时帧率浮层（设置里可关，默认不显示）----
            // 放在 Scaffold 之后：要盖在内容与 Dock 之上，才看得到真实出帧情况。
            // 采样到的数字只在浮层内部读（FrameStatsOverlay 自己是一个独立作用域），
            // 不在这里解包 —— 否则每 500ms 一次刷新会把整页（含首页）重组一遍，
            // 等于探针自己在制造卡顿。
            FrameStatsOverlay(enabled = frameStatsVisible)

            // ---- 登录已失效：重新登录确认 ----
            // 用户是从桌面卡片 / 控制中心被带进来的，到这里必须给一个「怎么修」的按钮，
            // 否则他只看到满屏报错，不知道该退出去重登
            if (showRelogin) {
                ReloginDialog(
                    onConfirm = {
                        showRelogin = false
                        reloginScope.launch {
                            // 只退会话，**不动**位置缓存 / 停车位照片 / 位置校准：
                            // 重新登录的还是同一个账号，那些都是用户自己攒的东西，删了要他白干一遍
                            runCatching { runtime.endExpiredSession() }
                            onLogout()
                        }
                    },
                )
            }

            if (resumed && unreadReminders.isNotEmpty() && !showUpdateDialog) {
                val dismissReminders = {
                    unreadReminders.keys.forEach { VehicleReminders.dismiss(reminderContext, reminderVin, it) }
                }
                AlertDialog(
                    onDismissRequest = dismissReminders,
                    title = { Text("车辆安全提醒") },
                    text = { Text(unreadReminders.values.joinToString("\n\n")) },
                    confirmButton = { TextButton(onClick = dismissReminders) { Text("知道了") } },
                )
            }

            // ---- 版本更新提醒弹窗（覆盖全局，最高层级）----
            // 最小化时不画弹窗，改由下面的悬浮条接管（下载协程不受影响，继续跑）
            if (showUpdateDialog && pendingUpdate != null && !updateMinimized) {
                UpdateDialog(
                    info = pendingUpdate!!,
                    currentVersion = runtime.currentVersion(),
                    downloading = updateDownloading,
                    progress = updateProgress,
                    downloadError = updateDownloadError,
                    onMinimize = { updateMinimized = true },
                    onOpenDownload = {
                        val info = pendingUpdate
                        if (info != null && !updateDownloading) {
                            updateDownloading = true
                            updateProgress = null
                            updateDownloadError = null
                            updateScope.launch {
                                val result = runtime.downloadUpdate(info) { p ->
                                    updateProgress = p.fraction
                                }
                                updateDownloading = false
                                result.fold(
                                    onSuccess = { file ->
                                        if (runtime.installUpdate(file)) {
                                            showUpdateDialog = false
                                            updateMinimized = false
                                        } else {
                                            updateDownloadError =
                                                "安装包已下载，但需要先在系统里允许「安装未知应用」，授权后回来再点一次"
                                        }
                                    },
                                    onFailure = { e ->
                                        updateDownloadError = "下载失败：${UserMessage.of(e, "网络异常")}"
                                    },
                                )
                            }
                        }
                    },
                    onDismiss = {
                        // 下载中收起弹窗＝转最小化：进度条还在，别让用户以为下载没了
                        if (updateDownloading) updateMinimized = true else showUpdateDialog = false
                    },
                    onNeverAgain = {
                        runtime.setDismissedVersion(pendingUpdate!!.version)
                        updateMinimized = false
                        showUpdateDialog = false
                    },
                )
            }

            // ---- 最小化后的更新悬浮条：贴在底部导航上方 ----
            val miniInfo = pendingUpdate
            if (updateMinimized && miniInfo != null) {
                // 外面套一层 Box 只为拿 BoxScope（父级是 Column，没有 align）
                Box(modifier = Modifier.fillMaxSize()) {
                    UpdateMiniBar(
                        version = miniInfo.version,
                        downloading = updateDownloading,
                        progress = updateProgress,
                        error = updateDownloadError,
                        onExpand = { updateMinimized = false },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 22.dp, end = 22.dp, bottom = 104.dp),
                    )
                }
            }
        }
    }
}

/**
 * 背景场景层（手绘静态 / 动态主题）。
 *
 * 单独抽成一个 composable 只为一件事：`scrolling` 这个 State 在[这里]读，
 * 而不是在 [MainScreen] 里读。开始/结束滑动各会改一次这个值，如果在 MainScreen 读，
 * 每次都要把整页（含 HomeScreen）重组一遍 —— 那一下正好发生在手指刚按下的时候，
 * 手感上就是「滑动起步顿一下」。收进这里之后，重组只影响这一小块背景。
 */
@Composable
private fun SceneLayer(
    theme: SeasonTheme,
    dark: Boolean,
    active: Boolean,
    scrolling: State<Boolean>,
    veilBrush: Brush?,
    modifier: Modifier = Modifier,
) {
    val scrollingNow by scrolling
    val animate = active && !scrollingNow
    if (theme.scene != SceneKind.NONE) {
        ThemeBackdrop(
            theme = theme,
            dark = dark,
            animate = animate,
            veilBrush = veilBrush,
            modifier = modifier,
        )
    }
}

/**
 * 场景层透明度：车模滑出视口后淡到 30%。
 *
 * 同样要单独成一个 composable：`gone` 在读的这一刻属于本函数的重组作用域，
 * 车模滑出时只有这里重组 + 420ms 的动画在 graphicsLayer 里跑，不会牵动整页。
 */
@Composable
private fun rememberSceneAlpha(gone: State<Boolean>): State<Float> =
    animateFloatAsState(
        targetValue = if (gone.value) 0.30f else 1f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "sceneAlpha",
    )

/**
 * 以「车模正中心」为圆心的椭圆形雾化遮罩。
 *
 * Compose 的 `Brush.radialGradient` 只支持正圆，而竖屏高远大于宽 —— 用正圆会让画面
 * 左右两侧跟着顶部一起糊死。所以这里用原生 `RadialGradient`（正圆）+ 横向缩放矩阵，
 * 把它拉成椭圆：纵向半径保持 [radiusYPx]，横向半径 = [radiusYPx] ×
 * HEADER_VEIL_RADIUS_X_RATIO。
 *
 * 超出半径的部分用 CLAMP 停在最外圈颜色上，所以屏幕四角与最浓处一致，不会漏出硬边。
 */
private fun radialVeilBrush(
    color: Color,
    centerYPx: Float,
    radiusYPx: Float,
    alphaScale: Float = 1f,
): Brush {
    // 色表与位置只跟颜色有关，提到闭包外算一次，别在每次 createShader 时重复分配
    val argbColors = IntArray(HEADER_VEIL_STOPS.size) { i ->
        color.copy(alpha = HEADER_VEIL_STOPS[i].second * alphaScale).toArgb()
    }
    val positions = FloatArray(HEADER_VEIL_STOPS.size) { i -> HEADER_VEIL_STOPS[i].first }
    return object : ShaderBrush() {
        override fun createShader(size: Size): Shader {
            val cx = size.width / 2f
            val rx = radiusYPx * HEADER_VEIL_RADIUS_X_RATIO
            val gradient = RadialGradient(
                cx,
                centerYPx,
                radiusYPx,
                argbColors,
                positions,
                Shader.TileMode.CLAMP,
            )
            // 正圆 → 椭圆：只横向拉伸，纵向不动
            gradient.setLocalMatrix(Matrix().apply { setScale(rx / radiusYPx, 1f, cx, centerYPx) })
            return gradient
        }
    }
}

/**
 * 「登录已失效」确认框 —— **强制重新登录，没有「稍后」**。
 *
 * 为什么要一个框：这次的问题不是「报错不够明显」，而是**报错了也没告诉用户去做什么**。
 * 桌面卡片点不动时，用户的第一反应是「App 坏了」；一句「登录已失效」+ 一个「重新登录」按钮，
 * 才能把他送到能解决问题的那一步。
 *
 * 文案刻意写清「可能在其他设备上登录过」：账号被踢下线大多是这个原因，
 * 比「请重新登录」更能解释他刚才遇到的一连串失败。
 *
 * ## 为什么去掉了「稍后」（2026-11-08 第二次反馈）
 *
 * 第一版留着「稍后」，只在文案里写「点稍后也控不了车」。用户看完视频的态度很直接：
 * 只要还能把框关掉、界面看起来正常，就会以为还能用 —— 他确实在点完「稍后」之后
 * 继续开着车、继续解锁。**「解释清楚」不能代替「拦住」**。
 *
 * 所以现在：
 * - 只有一个「重新登录」按钮，没有取消；
 * - `onDismissRequest` 空实现：点框外、按返回键都关不掉；
 * - 弹之前已经在线核实过（见 MainScreen 里的 `confirmExpired`），不会因为一次
 *   偶发的 token 过期就把人锁在这里。
 *
 * 点下去只退会话、不动用户数据，登录回来位置 / 停车位照片 / 零记都还在。
 */
@Composable
private fun ReloginDialog(onConfirm: () -> Unit) {
    AlertDialog(
        // 不给关。真要退出，只能走「重新登录」→ 登录页 → 返回键退出 App。
        onDismissRequest = {},
        title = { Text("登录已失效") },
        text = {
            Text(
                "控车指令都被拒绝了：零控的登录状态已失效，通常是同一账号在其他设备上重新登录过。" +
                    "重新登录后即可恢复，位置、停车位照片这些记录都会保留。",
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("重新登录") }
        },
    )
}
