# 欧路生词本（oulu-client）

替代官方客户端的桌面生词本。登录后查看自己的生词，划词即可记录。

## 技术栈

| 层 | 选择 |
| --- | --- |
| 语言 | Kotlin 2.4.10 |
| UI | Compose Multiplatform 1.12.0 (Material 3) |
| 桌面壳 | Nucleus 2.5.18（窗口装饰、全局热键、开机自启） |
| 网络 | Ktor 3.6.2（OkHttp 引擎） |
| 全局输入 | QInput 0.2.0（鼠标钩子） |
| 取词 | 模拟复制 + 剪贴板快照恢复 |
| 构建 | Gradle 9.9.3 / JDK 25 |

## 为什么这样取词

JVM 进程读不到其他进程的无障碍树，所以取词走「快照剪贴板 → 合成 Ctrl+C → 轮询变化 → 恢复原内容」。
这条路线与维护中的开源实现 [ahatem/QTranslate](https://github.com/ahatem/QTranslate) 一致。

代价是剪贴板会被短暂占用；`设置 → 取词后恢复剪贴板` 可以关闭恢复行为。

## 目录

```
core/src/main/kotlin/com/oulu/core/
  eudic/Models.kt        数据类型与错误分类
  eudic/EudicClient.kt   欧路 OpenAPI 客户端（16 个接口）
  selection/             取词、手势识别、节流、选区归一化
  storage/Settings.kt    JSON 配置持久化

app/src/main/kotlin/com/oulu/app/
  Main.kt                入口：Nucleus 应用、托盘、钩子装配
  AppState.kt            单一状态源
  TrayIcon.kt            系统托盘
  input/                 Robot 注入、全局钩子、自启动
  ui/                    登录 / 主界面 / 设置
```

## 构建

需要 JDK 21+（本仓库锁定 25）与 Gradle 9+。

```bash
./gradlew :core:test        # 单元测试
./gradlew :app:run          # 本地运行
./gradlew :app:packageDistributionForCurrentOS   # 打安装包
```

打包用 `jpackage`，**不支持交叉编译**：Windows 的 MSI/EXE 必须在 Windows 上构建。

## 配置

首次启动在设置里填入授权码（`https://my.eudic.net/OpenAPI/Authorization`，以 `NIS ` 开头）。
配置存放于：

- Windows：`%APPDATA%\oulu-client\settings.json`
- macOS：`~/Library/Application Support/oulu-client/`
- Linux：`~/.config/oulu-client/`

## API 说明

- 端点：`https://api.frdic.com/api/open/v1`
- 认证：`Authorization: NIS <token>`
- 限流：30 次/分钟、500 次/30 分钟，超限封停 1h / 24h
- `/studylist/word` 只读个人生词本记录，404 不代表词典没有该词

## 已知限制

- 划词链路需要真实图形界面，WSL / 无头环境无法验证
- 管理员权限运行的窗口，普通权限进程无法取词
- 自绘 UI（游戏、部分图像软件）模拟复制可能失败
