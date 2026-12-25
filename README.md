# 壳图 FrameShot

轻量的 Android 截图加壳工具。选择或分享截图后，可选择手机外框、背景、画布比例、阴影和 3D 透视，并在本机完成编辑和导出。

当前版本为 **1.2.7**（versionCode 10），最低支持 Android 10。

在线下载页：[https://meirl-cn.github.io/frameshot-android/](https://meirl-cn.github.io/frameshot-android/)

## 界面预览

<table>
  <tr>
    <td align="center"><img src="docs/previews/home.png" width="240" alt="首页与示例样机"><br><sub>首页 · 液态玻璃导航</sub></td>
    <td align="center"><img src="docs/previews/about.png" width="240" alt="关于页与版本更新入口"><br><sub>关于 · 远程版本更新</sub></td>
    <td align="center"><img src="docs/previews/editor.png" width="240" alt="深色编辑器与 3D 倾斜"><br><sub>编辑 · 3D 倾斜</sub></td>
    <td align="center"><img src="docs/previews/settings.png" width="240" alt="外观与后台设置"><br><sub>设置 · 外观与后台</sub></td>
  </tr>
</table>

## 主要功能

- 内置 iPhone、小米 / 红米、OPPO / 一加、vivo / iQOO、华为 / 荣耀、三星、Pixel、通用 Android 与平板等设备外框
- 识别截图比例、设备信息与本机显示参数，给出初始机型匹配
- 液态玻璃底部导航、关于页、编辑器和弹窗，支持浅色、深色与动态取色
- 截图自动加壳，支持「自动保存 / 预览优先」两种流程，左下角跨应用预览小窗可保存、查看、编辑或删除，并可只保留加壳成品
- 快捷设置磁贴、系统分享菜单入口、批量编辑与透明 PNG 导出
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

发布新版本时，将 APK 上传到网盘或 GitHub Release，再修改 `update.json` 中的 `versionCode`、`versionName`、`downloadUrl` 和 `changelog`。已安装客户端每次进入或返回前台时立即自动检查，前台停留期间每 10 分钟复查，也可手动检查；发现更高的 `versionCode` 后显示更新弹窗，按钮优先调起手机厂商自带浏览器打开 `downloadUrl`，未匹配到时回退系统默认浏览器。

`update.json` 与 `downloadUrl` 均要求 HTTPS。清单格式与边界见 [docs/update-manifest.example.json](docs/update-manifest.example.json)，完整规则见 [docs/产品策划与开发.md](docs/产品策划与开发.md)。

## 验证

```powershell
.\gradlew.bat -p work/ui-verification testDebugUnitTest --offline
.\gradlew.bat -p work/renderer-verification testDebugUnitTest --offline
```

`work/` 为本地验证目录，不包含在源码仓库中。
