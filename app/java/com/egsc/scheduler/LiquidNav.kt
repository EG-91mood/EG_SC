package com.egsc.scheduler

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.icons.GlasmioIconProvider
import io.github.neoruaa.glasmio.icons.GlasmioIconResolver
import io.github.neoruaa.glasmio.icons.MaterialGlasmioIconResolver
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBar
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import java.util.function.IntConsumer
import kotlin.math.roundToInt

/**
 * 液态玻璃悬浮底栏：严格采用 LiquidTab v3.0.2 所使用的 Glasmio Compose 库
 * （io.github.neoruaa.glasmio 0.1.7），按官方示例以
 * GlasmioTheme + GlasmioBackdropHost + GlasmioNavigationBar 组合实现。
 *
 * 玻璃的模糊、折射（lens）、高光、阴影、选中透镜、按压回弹与拖动切换全部由
 * Glasmio 组件内部的原生材质管线渲染，这里不再手写任何模拟玻璃效果。
 * 页面仍是原生 View，因此把页面内容画成位图交给 GlasmioBackdropHost 作为采样源。
 */
object NavBridge {
    val selected = androidx.compose.runtime.mutableIntStateOf(0)
    val backdropBitmap = androidx.compose.runtime.mutableStateOf<Bitmap?>(null)
    val backdropScreenW = androidx.compose.runtime.mutableIntStateOf(0)
    val backdropScreenH = androidx.compose.runtime.mutableIntStateOf(0)
    val backdropTopPx = androidx.compose.runtime.mutableFloatStateOf(0f)
    val bottomInsetPx = androidx.compose.runtime.mutableIntStateOf(0)

    @Volatile
    var onTabSelected: IntConsumer? = null

    @JvmStatic
    fun setListener(listener: IntConsumer?) {
        onTabSelected = listener
    }

    @JvmStatic
    fun setSelectedTab(index: Int) {
        selected.intValue = index
    }

    @JvmStatic
    fun setBottomInset(px: Int) {
        bottomInsetPx.intValue = px
    }

    @JvmStatic
    fun setBackdrop(bitmap: Bitmap?, screenW: Int, screenH: Int, topPx: Float) {
        backdropScreenW.intValue = screenW
        backdropScreenH.intValue = screenH
        backdropTopPx.floatValue = topPx
        backdropBitmap.value = bitmap
    }

    @JvmStatic
    fun attach(view: ComposeView) {
        backdropBitmap.value = null
        view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        view.setContent { LiquidNavBar() }
    }
}

private val NavLabels = listOf("控制", "应用", "杂项")
private val NavSymbols = listOf(
    SfSymbol.Waveform,
    SfSymbol.SquareStack,
    SfSymbol.Sparkles
)

// 底栏玻璃胶囊尺寸（与 GlasmioNavigationBar Portrait + 外层 padding 一致）
private val BarHeight = 58.dp
private val BarBottomGap = 14.dp
private val BarSideGap = 18.dp
private val BarMaxWidth = 344.dp

/** 底栏点击震感：优先走系统触感反馈，失败时回退到短振动 */
private fun hapticTabClick(view: View) {
    val ok = try {
        if (Build.VERSION.SDK_INT >= 31) {
            view.performHapticFeedback(
                HapticFeedbackConstants.CONTEXT_CLICK,
                HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
            )
        } else {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        }
    } catch (_: Throwable) {
        false
    }
    if (ok) return
    try {
        val vib: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
            val vm = view.context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator ?: (view.context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
        } else {
            view.context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vib != null && vib.hasVibrator()) {
            vib.vibrate(VibrationEffect.createOneShot(12L, 150))
        }
    } catch (_: Throwable) {
    }
}

@Composable
fun LiquidNavBar() {
    val selectedIndex = NavBridge.selected.intValue
    val insetPx = NavBridge.bottomInsetPx.intValue
    val hostView = LocalView.current

    val isLightTheme = colorResource(R.color.bg).let { bg ->
        (0.2126f * bg.red + 0.7152f * bg.green + 0.0722f * bg.blue) >= 0.5f
    }
    val accentColor = colorResource(R.color.accent)
    val isDark = !isLightTheme

    // 图标沿用本项目原有底栏矢量图标：通过 Glasmio 的自定义解析器按符号名返回
    val controlIcon = ImageVector.vectorResource(R.drawable.ic_nav_control)
    val appsIcon = ImageVector.vectorResource(R.drawable.ic_nav_apps)
    val miscIcon = ImageVector.vectorResource(R.drawable.ic_nav_misc)
    val resolver = remember(controlIcon, appsIcon, miscIcon) {
        val vectors: Map<String, ImageVector> = mapOf(
            SfSymbol.Waveform.systemName to controlIcon,
            SfSymbol.SquareStack.systemName to appsIcon,
            SfSymbol.Sparkles.systemName to miscIcon
        )
        GlasmioIconResolver { systemName ->
            vectors[systemName] ?: MaterialGlasmioIconResolver.resolve(systemName) ?: controlIcon
        }
    }
    val items = remember {
        NavLabels.indices.map { i -> GlasmioTabItem(i, NavLabels[i], NavSymbols[i]) }
    }
    val compactProgress = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val density = LocalDensity.current

    GlasmioTheme(
        isDark = isDark,
        colors = defaultGlassColors(isDark, accentColor)
    ) {
        GlasmioBackdropHost(
            modifier = Modifier.fillMaxSize(),
            sampledContent = {
                // 采样源：页面底部一条位图（MainActivity 只截底栏所在的那一段）。
                // GlasmioBackdropHost 会把 sampledContent 原样显示，因此只在与玻璃胶囊
                // 重合的矩形里绘制：否则玻璃外会露出一条滞后的旧截图，滚动/刷新时一抽一抽。
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val bmp = NavBridge.backdropBitmap.value ?: return@drawBehind
                            val bw = NavBridge.backdropScreenW.intValue
                            val bh = NavBridge.backdropScreenH.intValue
                            if (bw <= 0 || bh <= 0) return@drawBehind
                            val top = NavBridge.backdropTopPx.floatValue
                            val inset = NavBridge.bottomInsetPx.intValue.toFloat()
                            val barBottom = size.height - inset - BarBottomGap.toPx()
                            val barTop = barBottom - BarHeight.toPx()
                            val barWidth = (size.width - BarSideGap.toPx() * 2f)
                                .coerceAtMost(BarMaxWidth.toPx())
                                .coerceAtLeast(0f)
                            val barLeft = (size.width - barWidth) / 2f
                            // 采样位图只画在玻璃胶囊的圆角轮廓内（不是矩形）：矩形四角会露出
                            // 玻璃之外的旧截图，滚动时看起来就是边缘一抽一抽的错位色块。
                            val radius = BarHeight.toPx() / 2f
                            val path = Path().apply {
                                addRoundRect(
                                    RoundRect(
                                        rect = Rect(barLeft, barTop, barLeft + barWidth, barBottom),
                                        cornerRadius = CornerRadius(radius, radius)
                                    )
                                )
                            }
                            clipPath(path) {
                                drawImage(
                                    image = bmp.asImageBitmap(),
                                    dstOffset = IntOffset(0, -top.roundToInt()),
                                    dstSize = IntSize(bw, bh),
                                    filterQuality = FilterQuality.Low
                                )
                            }
                        }
                )
            },
            overlayContent = {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = with(density) { insetPx.toDp() }),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    GlasmioIconProvider(resolver = resolver) {
                        GlasmioNavigationBar(
                            items = items,
                            selectedKey = selectedIndex,
                            onSelected = { index ->
                                hapticTabClick(hostView)
                                if (index != NavBridge.selected.intValue) {
                                    NavBridge.onTabSelected?.accept(index)
                                }
                            },
                            onReselect = { index ->
                                hapticTabClick(hostView)
                                NavBridge.onTabSelected?.accept(index)
                            },
                            onExpand = {},
                            compactProgress = compactProgress,
                            compactSize = 58.dp,
                            modifier = Modifier
                                .padding(start = 18.dp, end = 18.dp, bottom = 14.dp)
                                .widthIn(max = 344.dp)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        )
    }
}
