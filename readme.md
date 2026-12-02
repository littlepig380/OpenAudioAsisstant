# OpenAudio Assistant（柚子同学）

OpenAudio Assistant 是一个 Android 中文语音助手，面向手机长期驻守和时钟音箱场景。应用使用本地唤醒词检测，通过可配置的云端语音识别、大模型和语音合成完成对话，也支持文字输入、长期记忆和实时信息查询。

项目以 Android 原生 Kotlin 实现，客户端直接访问所配置的服务，无需自建后端。离线唤醒不代表整个对话链路离线：语音识别、大模型及多数实时数据功能需要网络和相应服务。

## 功能

- **语音对话**：本地唤醒、连续多轮语音对话、手动开始和停止；也可通过主界面输入文字。
- **唤醒与待机**：自定义中文唤醒词、灵敏度、唤醒应答和延迟；支持声音能量触发、ASR 内容二次确认及可选声纹门禁。
- **云服务可组合**：语音识别、语言模型、语音合成及搜索分别配置；支持 OpenAI 兼容接口及火山方舟等服务。
- **本地记忆**：管理长期记忆，可选在对话后自动提取；支持将记忆和最近的对话导出为 Markdown。
- **实时信息**：时间、日期等简单问题可本地直答；天气、空气质量、日出日落、汇率、地震及加密货币等通过工具查询，部分天气功能需要和风天气配置。
- **时钟音箱**：全屏时钟、日历和天气展示；日历支持滑动翻月、常见节日及已公布的多日休假标记。可通过界面或对话切换时钟模式，并调整主题、屏幕方向和桌面图标。

## 运行要求

| 项目 | 当前配置 |
| --- | --- |
| 应用 ID | `com.openaudio.assistant` |
| Android | 最低 Android 9（API 28），目标 API 34 |
| CPU 架构 | 仅打包 `arm64-v8a` |
| 构建工具 | Android Gradle Plugin 9.5.2、Gradle 9.9.2、JDK 17 或更高版本 |
| Android SDK | compileSdk 37、Build Tools 36.0.0 |
| 设备权限 | 语音对话需麦克风；定位、通知等按功能和系统版本授权 |

仓库未提供 Gradle Wrapper；Windows 脚本会依次查找项目内 `.temp/gradle-dist/gradle-9.9.2`、上级工作区相同路径和 PATH 中的 Gradle。构建需要 JDK 17 或更高版本：请配置 `JAVA_HOME`，或在 `gradle.properties` 中自行添加本机的 `org.gradle.java.home`。Android SDK 路径可通过 Android Studio 或本地 `local.properties` 设置。

## 构建与安装

在项目根目录的 PowerShell 中执行：

```powershell
# 仅编译 debug APK
powershell -ExecutionPolicy Bypass -File .\build_install.ps1 -NoInstall

# 编译、安装到第一台已授权的 adb 设备并启动
powershell -ExecutionPolicy Bypass -File .\build_install.ps1

# 清理后重新构建并安装
powershell -ExecutionPolicy Bypass -File .\build_install.ps1 -Clean
```

构建产物为 `app/build/outputs/apk/debug/app-debug.apk`。脚本使用 `adb install -r` 覆盖安装；连接多台设备时选择 `adb devices` 输出中的第一台。也可使用已安装的兼容 Gradle 执行 `gradle assembleDebug`，再自行通过 Android Studio 或 adb 安装。

`local.properties` 是本机配置，`sdk.dir` 必须指向当前电脑实际安装的 Android SDK，例如 `sdk.dir=C:/Users/<用户名>/AppData/Local/Android/Sdk`。可在 Android Studio 的 SDK Manager 查看路径。连接手机后用 `adb devices -l` 确认设备状态为 `device`；如显示 `unauthorized`，请在手机上确认 USB 调试授权。

debug 构建默认使用 Android 调试签名；release 构建默认输出未签名 APK，两者均可直接编译。如需跨机器保持同一签名（覆盖安装），请自行准备密钥库 `openaudio-signing.jks` 放在项目根目录，并在本机 `local.properties` 中配置口令：

```properties
openaudio.storePassword=你的密钥库口令
openaudio.keyAlias=openaudio
openaudio.keyPassword=你的密钥口令
```

满足条件时 `app/build.gradle.kts` 会自动启用该签名。`openaudio-signing.jks` 已被 `.gitignore` 忽略，不应提交到仓库；正式发布应使用独立、妥善保管的签名密钥，并注意更换签名后无法直接覆盖旧安装包。

## 首次使用

1. 安装并打开应用，按提示授予麦克风权限；如需天气定位和通知，再授予相应权限。
2. 在「设置 → 云端模型配置」选择并填写 ASR 和 LLM 的服务地址、模型及凭据；按需选择 TTS 和联网搜索。服务的模型名称、权限和计费以提供商的实际配置为准。
3. 在「设置 → 唤醒与待机」设置助手名字、唤醒词、灵敏度和应答方式；需要声纹门禁时先录入声纹。
4. 启动待机监听，等待通知或主界面显示服务运行；说出唤醒词，听到应答后提问，也可通过主界面直接开始对话或输入文字。
5. 若设备限制后台运行，按系统提示设置电池优化和后台运行权限。开机自启与息屏驻守受 Android 版本及厂商系统限制，重启或覆盖安装后如未恢复，可手动打开应用。

默认助手名为「柚子」；未单独填写唤醒词时，使用助手名重复两次，例如「柚子柚子」。设置保存在设备本地，不应将真实 API Key、个人数据或导出的记忆提交到仓库。

## 服务与配置

### 语音与大模型

| 环节 | 代码中支持的选项 | 配置要点 |
| --- | --- | --- |
| ASR 语音识别 | DeepSeek、火山引擎 SAUC、OpenAI 兼容音频转写 | 依据选项填写服务地址、Key、模型或火山资源 ID；识别音频需发往所选服务 |
| LLM | OpenAI 兼容 Chat Completions、火山方舟 Responses | 填写 Key 和模型；OpenAI 兼容模式还需设置 Base URL。方舟模式可启用内置联网搜索 |
| TTS 语音合成 | 系统 TTS、DeepSeek、火山引擎 | 云端方案需对应凭据和音色；云 TTS 缺少必要凭据时工厂回退系统 TTS |
| 独立搜索 | 关闭、百度千帆搜索/智能搜索、博查、方舟 Bot、Tavily、Google CSE、Brave、DeepSeek Search | 默认关闭；各服务的 Key、Bot ID 或搜索引擎 ID 按界面填写 |

大模型模块可添加、命名、切换和删除多个服务配置，各自保存协议、Base URL、API Key 和模型名。选择服务后可从其 `Base URL/models` 获取模型列表并选择；服务不提供兼容接口或读取失败时，可手动输入模型名。方舟 Responses 模式固定使用 `https://ark.cn-beijing.volces.com/api/v3`，联网搜索开关也按服务单独保存。原有单服务配置会自动保留为「当前配置」。切换或修改后点击页面右上角「保存」，当前选中服务用于下一次语音会话或文字请求，正在进行的语音会话继续使用原配置。

OpenAI 兼容模式可为每个服务设置推理强度；默认不指定。仅对支持 `reasoning_effort` 的模型选择其支持的档位，强度越高通常耗时和费用越高；设置后使用 `max_completion_tokens` 限制包含推理过程和最终回答的输出预算。

语音识别、语音合成和独立搜索也可以分别添加、命名、切换和删除多份服务配置，包括同一供应商的不同账户。页面只展示当前引擎需要的字段；旧版已填写的供应商参数会保留为各自的配置。搜索选择「关闭」即可停用独立搜索。修改或切换后需点击右上角「保存」。

DeepSeek Search 使用单独配置的 DeepSeek API Key，调用官方 `/v1/tools/search` 接口，返回网页标题、地址和摘要。按官方文档，独立搜索按有结果的成功请求计费，具体价格与权限以 [DeepSeek 搜索指南](https://api-docs.deepseek.com/zh-cn/guides/search/) 为准。OpenAI 兼容的大模型可通过工具调用使用此独立搜索；方舟 Responses 的联网功能使用其自身的联网内容插件。

API Key 保存在应用私有的 SharedPreferences 中，当前未进行应用层加密；请保护好设备和应用数据备份。

换手机时，可在「云端模型配置 → 配置迁移」导出 JSON 文件，再在新设备同一页面导入。导出包含页面当前编辑的 ASR、LLM、TTS、独立搜索的全部服务、当前选中项和凭据，以及快速回答开关、天气源和天气配置；导入会先校验文件，并在确认后替换本机对应配置。旧版文件不含快速回答配置，导入时保留本机已保存的快速回答设置。文件包含**明文 API Key**，请通过可信渠道传输，使用后妥善保管或删除；聊天记录、记忆及其他设置不包含在此文件中。

云端配置在下一轮会话使用；唤醒设置保存时会在服务运行中重启监听。服务商的接口兼容性、套餐、音色及调用费用可能变化，实际可用性需以服务商为准。方舟内置搜索与独立搜索是不同配置，使用前应确认需要哪些服务。

### 唤醒与声纹

待机时 `AssistantService` 使用 sherpa-onnx KWS 进行本地关键词检测，录音为 16 kHz、16-bit、单声道。中文唤醒词经拼音表生成 KWS 所需 token；设置页可预览并检查不支持的字符。默认 KWS 阈值为 `0.3`，数值越小越灵敏；升级时旧默认值 `0.4` 会调整为 `0.3`，其他自定义值保留。如误唤醒较多，可在唤醒与待机设置中调高阈值。KWS 初始化失败时会回退为能量触发，持续声音也可能唤醒。

可选的声纹门禁使用本地模型，允许录入多个声纹。内容二次确认可在唤醒后将一小段音频发送至所选 ASR，比对识别结果；ASR 不可用或超时时会放行。高置信声纹通过时，服务会跳过内容确认。声纹与内容确认均有误识别可能，不应视为严格的身份认证手段。

开启声纹时，应用会在补录尾音的同时提前校验命中前的音频；高置信通过可提前结束补录，其余情况继续使用完整音频校验。需要内容确认时，会并行识别命中前的音频，若结果明确不匹配则使用补录后的完整音频复核；声纹被拒绝或高置信通过时，内容确认请求仍可能已经发往 ASR 服务并产生费用。唤醒日志会记录两项校验、应答准备及进入聆听的耗时，便于排查延迟。

「唤醒与待机」中的唤醒策略包括「开机自启监听唤醒」和「软件打开时监听唤醒」：前者尝试在开机后启动后台监听，后者只在应用页面可见时监听。两个开关均关闭时释放待机麦克风，仍可点击「开始对话」。聊天页的「打开时唤醒」与第二个开关同步；开机自启和后台驻守受 Android 与厂商系统限制。

唤醒后播放应答语，再进入聆听、识别、处理和播报循环；约 6 秒没有新语音时返回待机。唤醒语音应答按音色和内容缓存，减少重复合成。

### 天气、定位与工具

- 「云端模型配置 → 快速回答」可选择天气源。默认 **Open-Meteo**，无需 API Key，但需要网络；也可选择和风天气并填写 Key、专属 API Host。天气查询选择和风且请求失败时会尝试 Open-Meteo。
- 天气通过大模型工具调用获取，由模型组织回答；不是关键词命中后的本地天气直答。时钟页显示实况温度、湿度、空气质量及可滑动的最多 7 天预报，缓存约 30 分钟；空气质量独立获取，失败时显示 `--`。和风空气质量不可用时使用 Open-Meteo 的 US AQI，和风 7 天接口不可用时回退 3 天。
- 空气质量和日出日落也有 Open-Meteo 路径；生活指数、天气预警、分钟级降雨、逐小时天气和月相等工具需要和风配置。工具是否被调用还取决于模型和服务对 function calling 的支持。
- 可使用手动城市、GPS 或 IP 定位；位置结果会缓存。定位受权限、设备环境和 IP 数据准确度影响，结果异常时可手动指定城市。IP 备用服务 `ip-api.com` 使用 HTTP，网络安全配置仅对该域名允许明文。
- 汇率、贵金属、地震和加密货币查询使用外部数据服务；网络或服务失败时，工具可触发搜索兜底，实际结果取决于已启用的搜索能力。
- 时间、日期和部分节假日问题可本地回答。`HolidayData.kt` 收录国务院公布的 2025–2027 年放假和调休安排，需要每年按公告更新；其他年份不推算假期。日历的节日名称包括常见公历和农历节日，节日名称与放假日期分别计算。

### 时钟页面

- 时钟页支持横竖屏，翻页时钟下方同排显示公历、星期和农历。竖屏内容从固定顶部位置开始，横屏时钟与天气卡同宽；显示区域不足时可上下滚动。
- 日历左右滑动切换月份，周末、当天、节日和已收录的多日休假有相应标记；月份行数和设备字体大小会影响日历高度。
- 天气预报通常一屏显示五天，较窄屏幕会减少同屏列数；左右滑动可查看后续预报。实况信息较长时也可左右滑动。界面统一显示 `AQI`，Open-Meteo 数据仍采用美国 AQI 标准。
- 沉浸模式会根据设备报告的挖孔或刘海安全区域调整留白。屏幕尺寸、系统字体和厂商实现不同，实际布局可能有所差异。

## 数据与隐私

- 应用配置（包括 API 凭据和定位缓存）保存在应用私有的 `SharedPreferences`；对话与长期记忆保存在本地 SQLite 数据库 `openaudio.db`。当前实现并未对这些凭据提供额外的应用层加密。
- 发送对话时，当前输入、部分历史对话、长期记忆以及可用的位置上下文可能发送到配置的大模型服务；自动记忆提取启用后会额外调用模型。语音识别、语音合成、天气及搜索会向各自服务发送所需数据。
- 记忆导出包含长期记忆及最近最多 500 条消息，写入公共下载目录 `Download/OpenAudioAssistant/`；导出文件可被设备上的其他可访问方读取，请自行保管。
- 应用声明允许 Android 备份；备份行为受系统和设备配置影响。使用云服务前请自行确认相关服务的数据处理方式和费用。

## 工程结构

```text
OpenAudioAsistant/
├── app/
│   ├── build.gradle.kts            # Android、依赖和签名配置
│   ├── libs/sherpa-onnx-2.0.2.aar # 本地推理依赖
│   └── src/main/
│       ├── AndroidManifest.xml     # 权限、Activity、服务和广播接收器
│       ├── assets/
│       │   ├── kws/                # KWS 模型、token 和示例关键词
│       │   ├── speaker/sv.onnx     # 声纹模型
│       │   └── pinyin_table.txt    # 唤醒词拼音表
│       ├── java/com/openaudio/assistant/
│       │   ├── MainActivity.kt、*SettingsActivity.kt、ClockActivity.kt 等
│       │   ├── core/               # 音频、唤醒、声纹、记忆、天气及工具
│       │   ├── providers/          # ASR、LLM、TTS、搜索、定位、HTTP
│       │   └── service/            # 前台服务和开机广播
│       └── res/                    # 布局、图标、主题与网络安全配置
├── build_install.ps1               # Windows 编译与安装脚本
├── build.gradle.kts、settings.gradle.kts、gradle.properties
└── local.properties                # 本机 SDK 与签名配置（不入库）
```

主要调用链为 `AssistantService` → `Recorder`/唤醒引擎 → `AsrProvider` → `QuickAnswer` 或 `Llm`/`ToolRegistry` → `TtsProvider`。模型提供方及搜索封装在 `providers/`，工具实现通过 `LlmTool` 注册；新增工具时需要实现两种 LLM 协议的工具定义和执行逻辑，并加入 `ToolRegistry`。

## 排查问题

| 现象 | 检查方向 |
| --- | --- |
| 无法构建 | 检查 Gradle 和 JDK 路径、SDK 37 与 Build Tools 36.0.0 是否安装，以及依赖仓库网络是否可用。 |
| 提示 SDK location not found | 检查 `local.properties` 的 `sdk.dir` 是否为当前电脑的 Android SDK 路径。 |
| 安装报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 手机已有同包名但签名不同的应用。使用同一密钥库按上文配置统一签名后重新构建；或先备份所需数据，再卸载旧版并安装。卸载会删除应用本地数据。 |
| 唤醒无反应 | 检查麦克风权限、待机监听、通知和系统后台限制；确认唤醒词可转换为拼音，以及是否启用了声纹或内容确认。 |
| 任意声音都能唤醒 | 检查是否选择了声音触发，或日志显示 KWS 初始化失败后回退了能量触发；检查 `assets/kws` 模型及词表是否完整。 |
| 能唤醒但无法对话 | 检查 ASR/LLM 的 Key、模型、端点、网络和服务权限；检查 TTS 设置或系统 TTS 引擎。 |
| 天气城市不正确或显示空白 | 检查定位权限、手动城市、天气数据源和网络；和风模式检查 Key/Host，必要时等待缓存刷新。 |
| 覆盖安装后服务未恢复 | 手动打开一次应用；开机广播和后台服务可能受到厂商系统限制。 |

可用 `adb logcat -b all` 查看 `AssistantService`、`KWS`、`VolcanoAsr` 等日志，崩溃时可查看 `adb logcat -b crash`。日志可能包含识别文本及其他敏感信息，分享前请检查并脱敏。

应用自身日志也保存在应用私有的 `no_backup/logs/` 中，最多保留 30 MiB：当前文件 `app.log` 和两个旧文件 `app.1.log`、`app.2.log` 各最多 10 MiB，写满后自动轮转并删除最旧文件。会话异常及未捕获异常会记录堆栈；普通日志异步写入，进程突然终止时尚未写入的记录可能丢失。该日志不包含系统或第三方原生日志，不改变系统 logcat 缓冲区。

调试版连接设备后，可按从旧到新的顺序查看（有些文件在尚未轮转时不存在）：

```powershell
adb shell run-as com.openaudio.assistant cat no_backup/logs/app.2.log
adb shell run-as com.openaudio.assistant cat no_backup/logs/app.1.log
adb shell run-as com.openaudio.assistant cat no_backup/logs/app.log
```

本地日志可能包含对话文本、城市或异常详情；位于应用私有目录、不参与 Android 备份，卸载应用时会删除。分享前请检查并脱敏。`run-as` 依赖设备和应用支持调试访问，正式版通常不可用。

## 维护记录

早期工程记录中的有效经验已整理到上面的构建、唤醒和排查章节：KWS 资产损坏可能导致初始化失败；覆盖安装或系统后台策略可能中断驻守；火山 SAUC 使用带序列号的二进制帧，排查时应结合当前实现及服务商协议。此前特定设备、账户、额度和路径的实测结果不代表其他环境的当前状态。
