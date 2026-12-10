# moonlight-desk

基于 Moonlight Android 12.2 的改版，配合 Sunshine 把手机当成电脑的触屏遥控，像操作手机一样操作电脑桌面。

## 比官方多的功能

1. **两指捏合放大 1～5 倍**，放大后点哪里自动换算到电脑上的对应位置。放大后单指拖动看别处：点屏幕上的浮动按钮切到「导航模式」。
   来自 [ductai199x/moonlight-android](https://github.com/ductai199x/moonlight-android) 的 desktop-mode 分支（只摘了缩放相关的提交，没要快捷菜单等其他改动）。
2. **区分「两指捏合」和「两指滑动」**：张开 / 合拢判为缩放，两指同向滑动、两指轻点照样发给电脑（滚动、右键）。同样来自上面的社区版。
3. **电脑上点进输入框，手机自动弹出键盘**；离开输入框自动收起，不用再三指轻点。
4. **弹键盘时画面自动对准输入框**：放大到至少 2 倍，把输入框挪到键盘上方；离开后还原。

第 3、4 项需要电脑上运行 `mac-helper/`（目前只有 macOS）。

5. **按线路选码率**：连的是公网地址（出门经中转服务器）时固定 720p + 30 帧，用设置里的「远程视频码率」（默认 2 Mbps）和更小的视频包，
   局域网照旧用「视频码率」。Moonlight / Sunshine 都不支持串流中途改码率，只能开播时按线路定。
6. 串流画面右下角有半透明「✕」退出按钮（不用从底部上滑叫导航键，那样会误操作电脑）。键盘开着时点画面只收键盘不点电脑；横屏键盘不全屏盖画面；收键盘后再点同一个输入框会重新弹键盘。

缩放默认开启（设置 → 输入设置 →「Enable zoom and pan」）。包名带 `.unofficial` 后缀（官方要求改版不用官方包名），显示名「Moonlight 桌面」。

## 电脑端：mac-helper（moonlight-focus）

- 用 macOS 辅助功能接口每 0.12 秒查一次键盘焦点；进 / 出输入框时通过 TCP 48100 通知手机（一行一个 JSON，只发不收）。
- 大输入框（终端、编辑器）对准光标所在那一行；会打开 Chrome / Electron 应用的辅助功能树，网页里的输入框也能识别。
- 只接受局域网、Tailscale（100.64/10、fd7a::）和本机的连接。
- 编译：`mac-helper/build.sh`，产物 `mac-helper/build/moonlight-focus`。
- 需要「系统设置 → 隐私与安全性 → 辅助功能」授权。**每次重新编译签名都会变，要重新授权一次。**
- 开机自启：launchd 任务 `com.dexuan.moonlight-focus`（`~/Library/LaunchAgents/`，不在仓库里），日志 `mac-helper/logs/focus.log`。

## 编译安卓端

```bash
# 需要 JDK 17、Android SDK（platform 37）、NDK 29.0.14206865
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
./gradlew assembleNonRootRelease
# 产物 app/build/outputs/apk/nonRoot/release/
```

签名：在 `local.properties`（不进 git）里写 `desk.storeFile` / `desk.storePassword` / `desk.keyAlias` / `desk.keyPassword`，没写就产出未签名的包。

国内网络下 Gradle 走代理：`GRADLE_OPTS` / `JAVA_TOOL_OPTIONS` 加 `-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7890`（Java 不认 `HTTPS_PROXY` 环境变量）；Gradle 安装包下载老超时的话，用 curl 下到 `~/.gradle/wrapper/dists/gradle-<版本>-bin/<哈希>/` 再编译。

## 跟进官方更新

```bash
git fetch origin --tags
git rebase <新版本 tag>
```
