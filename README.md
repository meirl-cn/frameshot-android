# 壳图 FrameShot · Android 截图加壳与手机样机生成器

壳图是一款适用于 Android 10 及以上的截图美化工具。把截图放进 iPhone、安卓手机或横版平板外框，调整背景、阴影和 3D 透视，直接在本机导出应用展示图。支持截图自动加壳，也能一次处理最多 20 张图片。

**[下载最新版 APK](https://github.com/meirl-cn/frameshot-android/releases/latest)** · [预览与下载](https://meirl-cn.github.io/frameshot-android/) · [历史版本](https://github.com/meirl-cn/frameshot-android/releases)

FrameShot is an Android screenshot editor and device mockup generator built with Kotlin and Jetpack Compose. Add phone or tablet frames, adjust perspective, and batch export PNG, JPEG or WebP images on your device.

## 界面预览

<table>
  <tr>
    <td align="center"><img src="docs/previews/home.png" width="240" alt="壳图 Android 截图加壳首页与手机样机示例"><br><sub>首页 · 毛玻璃导航</sub></td>
    <td align="center"><img src="docs/previews/about.png" width="240" alt="关于页与版本更新入口"><br><sub>关于 · 远程版本更新</sub></td>
    <td align="center"><img src="docs/previews/editor.png" width="240" alt="手机外框与截图 3D 透视编辑器"><br><sub>编辑 · 3D 倾斜</sub></td>
    <td align="center"><img src="docs/previews/settings.png" width="240" alt="外观与后台设置"><br><sub>设置 · 外观与后台</sub></td>
  </tr>
</table>

## 怎样给截图加壳

1. 从系统相册分享截图到「壳图」，或在首页点「选择图片」。也可以左右滑动首页样机，点「试用示例」体验编辑器。
2. 确认机型，调整外框、背景、画布比例、阴影和倾斜角度。
3. 导出 PNG、JPEG 或 WebP。需要透明背景时，选择透明画布并导出 PNG。

## 设备外框与自动加壳

- 内置 iPhone、小米 / 红米、OPPO / 一加、vivo / iQOO、华为 / 荣耀、三星、Pixel、通用 Android 与平板等设备外框
- 识别截图比例、设备信息与本机显示参数，给出初始机型匹配
- 「预览优先」会在截图后显示左下角小窗，确认后再保存。可在小窗中编辑或删除草稿
- 「自动保存」会将成品写入相册，可在小窗查看、编辑或删除。开启「只保留加壳成品」后，应用会在保存成功并具备权限时清理系统原截图
- 支持快捷设置磁贴、系统分享菜单和后台运行加锁引导
- 悬浮毛玻璃导航、横屏双栏编辑器和长按对比原图，支持浅色、深色及 Android 12 以上系统动态取色
- GitHub `update.json` 远程版本检查与下载页弹窗

## 构建

需要 JDK 17、Android SDK 35 和 Android Gradle Plugin 8.7.3。

```powershell
$env:JAVA_HOME = 'D:/tools_jdk21'
$env:ANDROID_HOME = 'C:/Users/Administrator/AppData/Local/Android/Sdk'
.\gradlew.bat :app:assembleRelease :app:lintAnalyzeRelease --offline
```

Release APK 生成在 `app/build/outputs/apk/release/app-release.apk`。

## 远程更新

客户端读取根目录 `update.json`：

```text
https://raw.githubusercontent.com/meirl-cn/frameshot-android/main/update.json
```

发布新版本时，将 APK 上传到网盘或 GitHub Release，再修改 `update.json` 中的 `versionCode`、`versionName`、`downloadUrl` 和 `changelog`。已安装客户端每次进入或返回前台时立即自动检查，前台停留期间每 10 分钟复查，也可手动检查；发现更高的 `versionCode` 后显示更新弹窗，按钮通过系统外部浏览器打开 `downloadUrl`。

`update.json` 与 `downloadUrl` 均要求 HTTPS。清单格式与边界见 [docs/update-manifest.example.json](docs/update-manifest.example.json)，完整规则见 [docs/产品策划与开发.md](docs/产品策划与开发.md)。

## 验证

```powershell
.\gradlew.bat -p work/ui-verification testDebugUnitTest --offline
.\gradlew.bat -p work/renderer-verification testDebugUnitTest --offline
```

`work/` 为本地验证目录，不包含在源码仓库中。
