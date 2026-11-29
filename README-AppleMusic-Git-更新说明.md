# AM 音乐源码：Beta #253.1 基线与后续更新

本仓库以 MeiloX 上游 GitHub 仓库 `NEORUAA/MeiloX` 的 Beta #253.1 构建源码提交 `0c9f09db0a902a7d0edab61426ba7e3778163c4b` 为基线。Apple Music 风格导航、应用名称/包名和启动图标作为本地定制提交保留；网易云音源采用 #253.1 上游内容。

字体使用官方 Beta #253.1 APK 内嵌的完整 SF Pro Variable 字体，替换源码仓库里较小的子集版。它包含约 35,571 个字形，并带有字重、宽度和光学尺寸轴。该字体仅作为个人项目内的字体资源，不应单独提取或公开再分发；公开发布构建版本前应重新核对字体许可。

## 后续同步上游

先确保自己的改动已提交或暂存，再在项目目录运行：

```bash
./update-upstream.sh
```

脚本会获取上游 `main` 并合并到当前定制分支，不会重置或覆盖本地提交。若同一处代码被上下游同时修改，Git 会停在冲突状态；处理后运行 `git add <文件>` 和 `git commit` 完成合并。也可以手动执行：

```bash
git fetch upstream main
git merge upstream/main
```

不要把内容推送到上游仓库。如果要把 Git 历史备份到自己拥有的远程仓库（从 bundle 克隆后，`origin` 默认指向本地 bundle），先改为自己的地址：

```bash
git remote set-url origin <自己的仓库地址>
git push -u origin am-music-beta253
```

## 本地构建

需要 Android SDK、Android NDK 27.1.12297006 和 Java 21。默认构建使用已发布的 Glasmio 依赖：

```bash
./gradlew testDebugUnitTest assembleRelease
```

若要像上游 CI 一样从旁置的 Glasmio 源码构建，先将 `NEORUAA/Glasmio` 克隆到此项目的同级目录 `../Glasmio`，再运行：

```bash
./gradlew testDebugUnitTest assembleRelease -Pglasmio.source=true
```

APK 输出在 `app/build/outputs/apk/release/`。项目默认应用 ID 为 `com.kenny.melox.music`。本地构建是定制版，不是上游签名的官方 Beta APK；要安装覆盖已有版本，必须使用相同签名证书，并保证 `versionCode` 不低于已安装版本。
