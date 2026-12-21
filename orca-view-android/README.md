# OrcaView Android（原生 Kotlin + Jetpack Compose + OpenGL ES 3.0）

> 面向手机触屏体验重新设计的 OrcaView 移动伴侣（位于独立分支 `android` 的 `orca-view-android/` 目录，与桌面 Python / C++20 发行线完全隔离）。

## 设计原则（以手机端用户体验为第一目标）

1. **不做本地 ORCA 计算**：手机端专注「超算 SSH 随身监控 + 实时输出同步 + 触屏 3D 查看 + 极简建模板提交」。
2. **取消桌面轮盘与右键交互**：分子编辑改为底部单手拇指区（`连接原子` / `替换元素` / `删除原子` / `一键补氢` + 常用元素色点胶囊条 + 撤销重做 + 一键生成 `.inp` 并提交超算）。
3. **超算 SSH 实时同步与省电优化**：
   - 纯客户端 SSH2 / SFTP v3（内置 `JSch 0.2.21`，支持密码、导入私钥与跳板机）；
   - 采用 SFTP `STAT` 快路径（无新输出时零字节下载）+ 可调延迟（`3s / 5s / 10s / 30s`）与空闲退避；
   - 保留「资源说明」标签页，透明告知计算节点 CPU/内存不可直接采样，并继续展示从 `.out` 解析的各模块峰值内存；
   - 支持将远端同步的 `.out` 实时热更新到三维结构与优化曲线视图。
4. **原生 OpenGL ES 3.0 三维渲染**：单指旋转、双指缩放与平移、点击原子自动测键长/键角/二面角、多帧轨迹滑块播放，支持从微信/QQ/文件管理器直接「用 OrcaView 打开」。

## 本地构建与测试

需安装 JDK 17 与 Android SDK（API 35）：

```bash
cd orca-view-android
gradle testDebugUnitTest
gradle assembleDebug
```

生成的安装包位于 `orca-view-android/app/build/outputs/apk/debug/app-debug.apk`。
