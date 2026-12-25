<p align="center">
  <img src=".github/assets/aeri.png" width="128" alt="Aeri">
</p>

<h1 align="center">Aeri</h1>

<p align="center">玻璃质感的 Android 代理客户端</p>

<p align="center">
  <a href="https://github.com/joyfange/Aeri/releases/latest">下载</a> ·
  <a href="#功能">功能</a> ·
  <a href="#从源码构建">构建</a>
</p>

## 功能

- 个性背景：图库、六种效果与预览、取景、壁纸 / 顶部 / 页面遮罩、模糊、卡片与底栏不透明度，自适应底色按壁纸颜色保证文字可读，每张壁纸可单独保存设置
- 配色：夜间模式、颜色主题、动态取色、自定义主色、调色板风格与对比度
- 玻璃质感界面：卡片、底部导航、对话框与菜单跟随壁纸
- 节点、分组与订阅管理，延迟测试，路由规则与代理链
- 日志、流量统计、网络工具与备份恢复

支持的协议：Shadowsocks / Shadowsocks 2022（含 SIP003 插件）、Trojan、Hysteria 2、AnyTLS、mieru、NaïveProxy（独立插件）、TUIC、Juicity、VMess、VLESS、WireGuard、MASQUE、TrustTunnel、Snell v4 / v6、ShadowQUIC、SSH、HTTP CONNECT（HTTP/1.1、HTTP/2、HTTP/3，支持 CONNECT-UDP）、SOCKS4 / 4A / 5。

## 下载

在 [Releases](https://github.com/joyfange/Aeri/releases) 下载对应架构的 APK：

| 文件 | 适用设备 |
| --- | --- |
| `Aeri-版本-arm64-v8a.apk` | 绝大多数手机（推荐） |
| `Aeri-版本-armeabi-v7a.apk` | 较旧的 32 位手机 |
| `Aeri-版本-x86_64.apk` / `x86.apk` | 模拟器、x86 设备 |
| 带 `-legacy` 后缀的文件 | Android 5.0 – 6.0 的旧设备 |

默认版本支持 Android 7.0 及以上；`-legacy` 版本支持 Android 5.0 及以上，仅建议旧设备使用。

## 来源与许可

Aeri 基于 [Exclave](https://github.com/ExclaveNetwork/Exclave)（dyhkwong）开发，Exclave 源自 [SagerNet](https://github.com/SagerNet/SagerNet)（nekohasekai），代理核心为 [exclave-core](https://github.com/ExclaveNetwork/exclave-core)。个性背景的交互参考了 [Bettbox](https://github.com/appshubcc/Bettbox) 的设计，代码为原生重新实现。Aeri 沿用 GNU 通用公共许可证第 3 版（GPL-3.0）。

## License / 许可证

    Copyright (C) 2026  Aeri contributors
    Copyright (C) 2023  dyhkwong
    Copyright (C) 2021 by nekohasekai <contact-sagernet@sekai.icu>

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.

## Notice

Exclave is licensed under the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. However, Exclave optionally incorporates code covered by the GNU General Public License as published by the Free Software Foundation, version 3. If `github.com/exclavenetwork/libexclavecore` is compiled with `with_clash` tag, the GNU General Public License as published by the Free Software Foundation, version 3, applies to all of Exclave.

## 从源码构建

- Install and configure JDK 21 or 25, Go 1.27 and Go Mobile.
- Install and configure Android SDK Platform 37.2, Android SDK Build-Tools 37.0.0, Android SDK Platform-Tools and Android NDK r30 through Android Studio or Android SDK Command-line Tools.
- Replace `release.keystore` with your own. It can be generated with Java `keytool`.
- Create a new `local.properties` file if it does not exist. Append the following lines to `local.properties`.
```
    KEYSTORE_PASS=your_keystore_pass
    ALIAS_NAME=your_alias_name
    ALIAS_PASS=your_alias_pass
```

- Linux (x64) or macOS (x64/arm64):

  - Build libexclavecore:
  ```
  pushd ./library/core
  ./build.sh
  popd
  ```
  - Download assets: `./gradlew :app:downloadAssets`, or update assets to the latest version: `./gradlew :app:updateAssets`
  - Build Aeri: `./gradlew :app:assembleOssRelease` (default flavor) or `./gradlew :app:assembleLegacyRelease` (legacy flavor)

- Windows (x64):

  - Build libexclavecore:
  ```
  pushd .\library\core
  .\build.bat
  popd
  ```
  - Download assets: `.\gradlew.bat :app:downloadAssets`, or update assets to the latest version: `.\gradlew.bat :app:updateAssets`
  - Build Aeri: `.\gradlew.bat :app:assembleOssRelease` (default flavor) or `.\gradlew.bat :app:assembleLegacyRelease` (legacy flavor)

- APK files are located in `.\app\build\outputs\apk\oss\release` (default flavor) or `.\app\build\outputs\apk\legacy\release` (legacy flavor).

## Acknowledgment

- [Shadowsocks](https://github.com/shadowsocks/shadowsocks-android)
- [SagerNet](https://github.com/SagerNet/SagerNet)
- [husi](https://github.com/xchacha20-poly1305/husi)
- Other forks of SagerNet
