# MyMiJia

一个极简的安卓手表版米家 App。手表上没有官方米家,这个 App 自己登录小米账号,
打开后**只有一页米家「手动控制」**,即你在米家 App 里创建的手动控制快捷项,
没有设备列表、自动化、房间、设置等其他页面。

## 功能

- 首次打开:显示登录二维码,用手机米家 App 扫码登录(与米屋一致);会话保存在本机,之后自动登录
- 登录后:列出账号下所有家庭里「手动控制」创建的手动场景
- 点击卡片即执行该手动控制
- 长按顶部标题:刷新手动控制列表 / 退出登录(唯一的隐藏入口)

## 技术说明

- Wear OS App(Kotlin + View),`minSdk 26`,支持圆形手表屏幕
- 登录、家庭 / 手动控制列表与场景执行复用自 [MiWu(米屋)](https://github.com/sky130/MiWu)
  的 MIT 许可代码,已裁剪为无 Koin 依赖的最小 MIOT 客户端(见 `miot/` 模块)
- 手动控制来自米家 `AppSceneService/GetSimpleSceneList` 返回的 `manual_scene_info_list`,
  执行使用 `AppSceneService/NewRunScene`(与米屋场景页相同)

## 构建

使用 Android Studio 打开本目录,或命令行:

```bash
./gradlew :app:assembleDebug
```

生成的 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。

构建需要 JDK 17+、Android SDK Platform 35。

## 安装

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

如果通过蓝牙调试手表,请先在手表上开启无线调试 / ADB 调试。

## 许可

本项目基于 MIT 许可发布。`miot/` 目录中的代码来自 MiWu,版权归原作者所有,
详见 [NOTICE.md](NOTICE.md)。
