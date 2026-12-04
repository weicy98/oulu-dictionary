# oulu-dictionary — 欧路生词本桌面客户端（Tauri 版）

Windows 桌面端划词取词工具：选中英文单词即弹出释义，可一键加入欧路生词本。

## 技术栈

- Rust + Tauri 2（原生窗口、托盘、全局热键）
- 前端为纯静态 HTML/CSS/JS，无构建步骤
- 本地词典 ECDICT（41 万英汉词条，mmap 二分查找）

## 平台限制

**仅支持 Windows。** 核心功能依赖 Windows 专有接口：

| 功能 | 依赖 |
|---|---|
| 读取选中文字 | UI Automation（`uiautomation` crate，仅 Windows） |
| 全局鼠标钩子 | `rdev` |
| 开机自启动 | 注册表 `HKCU\...\Run` |
| 光标定位 | `GetCursorPos` |

Linux/macOS 需要替换为各自的选择读取实现（X11 PRIMARY selection / NSPasteboard），
目前未实现，因此无法在 Linux 上编译运行。

## 目录结构

```
tauri/
  src/                    前端（index.html / main.js / style.css / popup.*）
  src-tauri/
    src/
      main.rs             应用入口、Tauri 命令、窗口与托盘
      uia.rs              读取选中文字（UI Automation）
      hook.rs             全局鼠标手势识别（拖选 / 双击）
      dictionary.rs       本地词典查询（ECDICT，mmap 二分查找）
      translate.rs        在线翻译（有道 / MyMemory / dictionaryAPI）
      eudic.rs            欧路开放 API（词本读写）
      hotkey.rs           全局热键
      startup.rs          开机自启动
      settings.rs         设置持久化
    tauri.conf.json       窗口与打包配置
    Cargo.toml
    Cargo.lock
    ecdict.bin            本地词典数据（39MB，作为打包资源随安装包分发）
    capabilities/         权限声明
    icons/                应用图标
  scripts/                开发脚本（dev.ps1 / dev-serve.js）
  check-frontend.py       前端静态校验（未定义函数 / 缺失元素 / Tauri v1 API）
```

## 构建

前置：Rust stable（MSVC toolchain）、Visual Studio Build Tools、WebView2 运行时。

```powershell
cd src-tauri
cargo tauri build          # 生成 exe 与 msi
# 或仅编译：
cargo build --release
```

产物：

- `src-tauri/target/release/oulu-dictionary.exe`
- `src-tauri/target/release/bundle/msi/oulu-dictionary_<版本>_x64_en-US.msi`

`ecdict.bin` 已配置为打包资源（`bundle.resources`），安装后会放在 exe 同目录；
自行编译时**必须手动复制到 exe 同目录**，否则本地词典不可用。

Windows 安装目录：`C:\Program Files\oulu-dictionary`
设置目录：`%APPDATA%\oulu-dictionary`（首次运行会从旧的 `oulu-client` 目录迁移）

## 开发

```powershell
# 启动静态服务器 + tauri dev（改前端只需刷新，不必重编 Rust）
scripts\dev.ps1 -Sync
```

`devUrl` 指向 `http://127.0.0.1:5291`，由 `scripts/dev-serve.js` 提供。

## 配置项（设置页）

- 授权码：欧路开放平台 `my.eudic.net/OpenAPI/Authorization`
- HTTP 代理、直连地址
- 在线释义引擎：仅本地 / 有道 / 英文词典 / MyMemory
- 未收录时自动翻译
- 全局热键（默认 Ctrl+Alt+D）
- 主题（跟随系统 / 浅色 / 深色）、强调色
- 开机自启动、启动时显示主窗口
- 目标词本

## 已知限制

- 本地词典只收录英文词条，划到中文不会取词
- 部分程序（终端、部分自绘窗口）不暴露 TextPattern，无法读取选中文字
- 有道使用 `jsonapi` 端点（`suggest` 会返回被服务端截断的摘要）
