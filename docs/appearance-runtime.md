# 应用级界面替换接口

## 目标与边界

界面层提供统一请求入口，应用内另一个 Kotlin/Java 模块可以替换颜色、背景、图标、字体、静态标签、控件形状和尺寸；不再限定在首页或歌曲卡片。保留原 View、ViewBinding、点击监听器、输入内容、可见性、启用状态及权限/调试开关。默认没有请求时保持原界面。

这不是让外部应用发送广播就能改界面，也不下载执行任意代码。调用方必须是编译进同一应用进程的可信模块。请求和 Drawable 工厂只在内存中保存，不自动持久化，不导出用户内容。

## 调用方式（可直接复制）

```kotlin
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.ImageView
import www.xdyl.hygge.com.appearance.*

// 每个功能使用自己的 owner；同 owner 再提交会整体替换它之前的请求。
UiAppearance.submit(UiRequest(
    owner = "music.effects",
    priority = 20,
    palette = mapOf(
        Color.parseColor("#1E1E1E") to Color.parseColor("#141024"),
        Color.parseColor("#2A2A2A") to Color.parseColor("#29203C"),
        Color.parseColor("#A0C4FF") to Color.parseColor("#D0AAFF")
    ),
    rules = listOf(
        UiRule(UiTarget(id = "pageHome"), UiStyle(
            background = UiDrawable {
                GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.parseColor("#161025"), Color.parseColor("#34294A")))
            }
        )),
        UiRule(UiTarget(id = "cardSong"), UiStyle(
            backgroundTint = ColorStateList.valueOf(Color.parseColor("#CC29203C")),
            cornerDp = 22f, strokeDp = 1f, strokeColor = Color.parseColor("#AA9977CC")
        )),
        UiRule(UiTarget(id = "tvSongTitle"), UiStyle(
            textColor = ColorStateList.valueOf(Color.parseColor("#F4E9FF")),
            textSizeSp = 18f
        )),
        UiRule(UiTarget(type = ImageView::class.java), UiStyle(
            tint = ColorStateList.valueOf(Color.parseColor("#D0AAFF"))
        ))
    )
))

// 切歌后传入另一套请求；不支持的歌曲撤回，而非重置别的模块。
UiAppearance.remove("music.effects")
```

图标替换：`UiStyle(icon = UiDrawable.resource(R.drawable.你的图标))`。工厂也可返回独立的 AnimatedVectorDrawable/其他 Animatable；离开前台或节点脱离时停止，返回时继续。普通 Bitmap/Drawable 也可由内部模块的工厂提供。不要在工厂中执行网络请求或磁盘解码，先异步加载资源，再提交请求。每次工厂应返回独立 Drawable，不能同时绑定多个节点。

## 元素定位与覆盖顺序

- `UiTarget()`：全部节点；谨慎用于全局视觉属性。
- `id`：资源 entry name，例如 `cardSong`；同名重复项会全部匹配。
- `key`：稳定业务标识。动态列表/气泡先调用 `UiAppearance.bind(view, "你的模块.稳定标识")`；不占用普通 `view.tag`。
- `screen`：Activity 简单类名，例如 `MainActivity`，同时限定页面。
- `type`：View 类型及其子类。多个条件取交集。
- 同一请求内规则按列表顺序覆盖；高 priority 胜出，相同 priority 后提交胜出。不同属性可来自不同请求。
- `UiAppearance.inspect(root)` 在主线程返回 id/key/type/screen，不返回文本和账号数据。每个窗口根节点默认 key 为 `window.root`；不要把它当成所有子页面根节点。

原有 XML 资源名与 ViewBinding 无需改名。无 ID 动态元素可按类型匹配；需要单独定位时必须 bind 稳定 key，不能依赖列表位置。

## 已接入的视觉能力

通用节点：背景、前景、背景 tint、内外边距、宽高、透明度、阴影、旋转、缩放和偏移。TextView/Button：字体、字号、文本色、提示色、静态标签、起始复合图标；ImageView/ImageButton：图片与 tint；MaterialButton/MaterialCardView：图标、圆角、描边、卡片颜色；CompoundButton/Switch/SeekBar/ProgressBar：状态着色；Toolbar：导航图标。

宽高/间距为 dp，字号为 sp，宽高支持 -1/-2。ColorStateList 可保留禁用/按下等状态。全局 palette 是精确 ARGB 映射，覆盖标准文本状态、纯色/渐变/分层背景与原有 tint；不猜测照片像素或矢量内部绘制颜色。需要重绘矢量/图片时用 icon 或显式 tint。第三方自定义 drawable state 使用显式 ColorStateList 或适配器，不依赖默认 palette 的标准状态枚举。普通渐变背景的描边须同时给出 strokeDp 和 strokeColor。

输入框的输入值从不替换。静态标签 label 必须精确指定 id 或 key，不允许全局/按类型批量改文字。外观请求没有 enabled/visibility/点击动作/密钥/调试开关字段。

## 自绘与第三方控件

自绘颜色不能靠改 XML 覆盖，提供两条正式扩展路径：

1. 在 onDraw 中使用 `UiAppearance.color(view, token, originalColor)`、`dimension(view, token, originalPx)`。当前 RingProgressView 已接入 `ring.track`、`ring.progress`、`ring.stroke`；LrcView 已接入 `lyrics.current`、`lyrics.normal`、`lyrics.secondary`、`lyrics.timelineText`、`lyrics.time`、`lyrics.timeline`。dimension 的自绘值单位为像素。
2. 给第三方控件注册 UiAdapter：

```kotlin
UiAppearance.registerAdapter("my.renderer", MyCustomView::class.java, UiAdapter { view, style, properties ->
    val custom = view as MyCustomView
    style.colors["custom.grid"]?.let { color ->
        properties.set("my.renderer.grid", color, { custom.gridColor }, { custom.gridColor = it })
    }
})
// 模块卸载前注销；用 properties.set 才能自动恢复原值。
UiAppearance.unregisterAdapter("my.renderer")
```

适配器属性名应带模块前缀，不能与内置属性名冲突。适配器只在有有效外观请求时执行，不应读写业务状态。不可在回调内再次提交请求。异常时该节点回退原样，本代请求不反复重试；修正后提交新请求。

## 生命周期与恢复

App 已安装 Activity 生命周期接入，现有 Material 弹窗统一经过 UiDialogBuilder，手写聊天 Dialog 也已挂接。新增弹窗优先走 AppDialogs；新增底层 Dialog/PopupWindow 可调用 attach(dialog) 或 attachRoot(contentView, screenName)。Android 10+ 另外通过公开 WindowInspector 发现其他窗口；Android 9 新增第三方弹窗必须显式挂接。

请求允许后台线程提交，操作排到主线程；打开新页面、弹窗、动态增删控件和业务换图后自动重新应用。保留原业务最新属性，撤回请求不会用启动时的陈旧文字/图标覆盖业务更新。原地修改 Drawable 内部状态等没有替换属性对象的情况不能通用识别，模块应提交新 Drawable 或专用适配器。

不持久化请求；进程重启后由功能模块重新提交。`remove(owner)` 只撤回自己，`reset()` 撤回所有模块（仅全局管理者/测试使用）。返回原色不等于清空界面或重建 Activity。

这是视觉替换层，不会自动重写 WebView 的 HTML/CSS、播放器视频内容、系统桌面图标、通知 RemoteViews 或业务导航结构；这些独立渲染面需要相应渲染器适配。新增控件通过适配器接入，而不是承诺任何第三方绘制都能零适配替换。

## 回归

单元测试：`:app:testDebugUnitTest`，覆盖请求优先级、同 owner 替换、撤回、业务更新保护、归一化 setter 防循环和参数校验。

真机：`:app:assembleDebugAndroidTest` 生成专用测试 APK，安装 debug 主包和测试包后执行：

```sh
am instrument -w www.xdyl.hygge.com.test/www.xdyl.hygge.com.appearance.AppearanceInstrumentation
```

测试只操作不导出的 debug 隔离页面，不读写账号/私聊/配置；检查默认外观、调色、图标、优先级、回撤、动态节点、原按钮功能、输入值、弹窗、适配器及可见性保护。release 不包含测试页。
