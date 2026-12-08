# Android 虚拟桌面（实验性）

本实现对应 [Issue #40](https://github.com/fython/wheelplay/issues/40) 的首版软件链路。**已完成一台 vivo 的 Shizuku shell 显示、触控及硬件视频链路验证，尚未覆盖全部 P0 项目，不能视为 Issue 全部验收通过。** Android 10+ 是代码门槛，不是已验证支持范围。直接 ADB 后端、VDM、桌面 Launcher、会话内动态旋转、浏览器音频/麦克风和键盘输入均未实现。

## 使用

1. 在宿主手机安装并启动 [Shizuku](https://shizuku.rikka.app/download/)，需要服务 API 13 或更高。Android 11+ 可用无线调试启动，旧系统需要电脑；非 root 模式重启后通常要重新启动 Shizuku。
2. 在 WheelPlay 打开“输入源 → Android 虚拟桌面”。卡片只导航，不切换当前输入源。
3. 点“授权 WheelPlay”。拒绝过授权时，在 Shizuku 管理界面重新授权。只在用户点击时请求权限，不自动重试或启动投影。
4. 点击画面参数按钮设置宽度、高度和 DPI（可恢复默认值）；固定尺寸模式下保存后会立即调整当前投影，无需重新启动；开启“自适应浏览器尺寸”时，宽高作为没有浏览器尺寸时的备用值，DPI 由浏览器缩放换算（1× = 160 DPI），手动 DPI 仅在关闭自适应后生效。在“投屏应用”中选择本机应用，再点“启动虚拟桌面”；按钮下方的“系统导航栏”开关在下次启动时生效。只列出 PackageManager 可查询、已启用且导出的 Launcher Activity。
5. 从已经配对的浏览器查看画面，使用单指/多指触控与左下角“返回”按钮。Android 13+ 请求在虚拟屏显示手机输入法，可通过浏览器触控软键盘；具体输入法的兼容性仍需实测。尚不支持浏览器实体键盘输入转发。
6. 点二级页或首页的停止按钮释放虚拟桌面。出现“无法确认已完整释放”时，资源所有权保留，不能继续切源；重启 WheelPlay 恢复。

缺少 Shizuku、服务未启动、未授权、API/身份不满足要求、所选应用被卸载或禁用时，切源前的只读检查失败，不停止当前 CarPlay/Android Auto 会话。具体设备的显示创建、应用启动和输入权限只能在显式启动后验证；这些失败会显示原因并清理新会话，不保证恢复已停止的旧输入源。

## 能力和限制

- 单虚拟屏，默认 **1280 × 720、160 dpi、布局版本 1**；可设置宽高各 320–3840 像素、总像素数不超过 8,294,400、DPI 为 72–640。DPI 跟随浏览器缩放（1× = 160 DPI，按倍数换算并限制为 72–640）；宽高随已配对浏览器的实际像素尺寸调整，并同步更新输出 Surface、虚拟显示、触控映射和布局校验。超限 viewport 等比缩小并取偶数。关闭自适应时应用最新保存的宽高和 DPI；固定尺寸模式下修改宽高或 DPI 会通过同一 resize 流程即时应用，保留会话与虚拟显示。独立画面，不镜像手机主屏，不使用 `AUTO_MIRROR`/`SECURE`/`ALWAYS_UNLOCKED`。
- 主进程拥有公共离屏 Surface，经 Binder 传句柄；助手只拥有 producer 和输入状态。优先选择支持当前尺寸的硬件 AVC 编码器，将其输入 Surface 交给虚拟显示，编码数据复用现有 H.264/WebRTC 通道。浏览器确认视频显示后暂停本地解码与 JPEG/WebP 压缩；协商或传输失败时恢复图像回退。无可用硬件编码器时使用原有离屏图像输出。
- 分开记录显示创建、编码/Surface 首帧与浏览器输出就绪。创建成功不会直接开放输入。首帧超时会失败；“浏览器画面已就绪”只说明收到图像发布或 WebRTC 首帧确认，不能自动判断应用内容是否正确。
- 收到编码/Surface 首帧后，仍须等公共图像管线发布首张图像或 WebRTC 确认首帧显示才接受触控和 Back；等待期间仍允许取消输入和停止。图像回退模式中的发布不代表浏览器已经解码或显示，也不作为受保护内容通过验收的依据。
- 部分受保护内容可能输出黑帧，目前不能可靠识别这类画面的应用语义。禁止副屏/DRM 应用不在支持范围，不能以收到黑帧宣称该应用通过验收。
- 声音使用手机原有行为；能力声明关闭音频播放、浏览器音频、麦克风、鼠标、键盘和浏览器 Home 按钮；系统导航栏的 Home 行为由设备系统提供。不会创建第二套 Android 或隔离应用数据；单任务应用可能复用/移动主屏任务。
- 浏览器请求的宽高变化使用原地 resize，保留 displayId；应用自行引起的旋转、DPI 或意外尺寸变化仍取消触点并停止会话。尺寸变化可能使目标应用重建 Activity，界面状态是否保留由目标应用决定。锁屏行为、手机同时操作和输入法显示均需实测，不强制解锁设备。
- 应用启动采用指定 displayId 的 `startActivityAsUser`，以宿主用户启动；返回值错误或两秒内未在目标屏发现所选应用的任务或受支持的系统分身选择界面会中止。后续任务仍可能被系统/应用重定向，不保证任意应用留在副屏。销毁屏幕时请求 `DESTROY_CONTENT_ON_REMOVAL`，不对整个应用执行 force-stop。

## 进程、权限和清理

`DesktopBackend` / `DesktopConnection` 是 Android 平台层接口，将可用性、连接、身份能力与停止同 Shizuku 解耦；共享 `ProjectionSourceProvider` 不暴露 Binder/ADB 类型。

- 固定依赖 `dev.rikka.shizuku:api` 和 `provider` **13.1.5**。只接受实际 UID 2000（shell）或 0（root），状态页展示实际身份；二者不等价。
- `IDesktopService` 协议版本 11，包含协商、带尺寸/DPI 的显示启动、会话内宽高及 DPI 调整、应用切换、触控、返回、取消、空闲状态查询、健康检查、停止和销毁。主进程与助手共用参数范围校验，助手在创建显示前再次校验。不接收命令行、任意 Intent 或任意系统调用。
- 每次连接使用独立 Shizuku tag，携带应用版本，避免旧绑定回调解除新会话。设置 `daemon(false)`，正常停止同时等待助手 Binder 死亡，按 UserService 协议实现销毁事务 `16777115` 和进程退出。
- 每个入口验证宿主 UID；每个会话绑定随机 token、客户端 Binder 和布局版本。输入必须显式设置属于本助手且大于 0 的 displayId，设置失败即拒绝，绝不回退到默认显示屏。
- 主进程输入工作队列上限 64，满队列即停止会话，不静默丢弃抬手；公共浏览器控制租约负责失焦、断网、过期、切源时释放触点。返回键的按下/抬起在助手同一调用内完成。
- 正常停止：拒绝新输入 → 清空未执行输入并等待正在执行调用 → 助手取消触点、销毁显示/任务、释放收到的 Surface 副本 → 助手退出 → 主进程关闭 Surface/GL → runtime 释放资源。无法确认任何步骤时保留资源所有权。
- 主进程 Binder 死亡立即触发助手清理/退出；健康检查续期独立看门狗（10 秒，未启动助手 30 秒）。Shizuku/助手死亡或授权失效由会话监测触发清理，不依赖 Activity 销毁。
- 助手 Binder 死亡是退出确认依据。Shizuku 已停止导致解绑失败时，仍检查助手是否已退出；已确认退出才允许释放宿主 Surface。若助手仍存活，解绑异常会保留在清理错误的原因链中，继续阻止切源。
- UserService 不是常规应用进程。显示使用 shell 包上下文创建 `DisplayManager`；启动 Activity 走无应用线程 caller 的系统接口；隐藏 API 仅在 shell/root 助手进程中反射调用。接口变化/厂商拒绝均显式失败。

## Binder 协议

虚拟桌面实现与 AIDL 协议统一位于 `moe.feng.wheelplay.projection.desktop`；同名测试使用相同包层级。Shizuku UserService 通过新包下的 `ShizukuDesktopUserService` 类绑定。

握手请求传协议版本、宿主请求的功能位和必需功能位，响应 `DesktopHandshakeResult` 包含状态与 `DesktopServiceInfo`：助手 UID、协议版本、助手支持位、协商启用位、最大触点数、宽高/DPI/总像素范围。主进程验证返回值后，将协商结果转换为公共 `ProjectionCapabilities`；会话及助手均拒绝未启用的输入操作。功能位使用固定数值，不使用 enum ordinal；未知可选功能位忽略，启用位可以是支持与请求交集的子集；缺少客户端必需能力或基础 Surface 视频/屏幕配置能力时明确失败。同一 APK 内仍要求协议版本完全匹配；同一版本内通过功能位协商可选能力。

| 功能位 | 语义 |
| --- | --- |
| 0 / 1 / 2 | Surface / 编码视频 / framebuffer 视频输入 |
| 3 | 触控，数量另由 `maxTouchContacts` 表达 |
| 4 / 5 | 鼠标指针及滚轮 / 键盘 |
| 6 / 7 | 独立 Back / 夜间模式 |
| 8 / 9 | 源管理的本机音频播放 / 麦克风采集 |
| 10 / 11 | 浏览器音频 / 浏览器麦克风路由，分别依赖位 8 / 9 |
| 12 / 13 | 启动时配置尺寸及 DPI / 会话内动态调整显示 |
| 14 | Home，独立于 Back 和通用键盘 |
| 15 | 请求系统装饰（导航栏等），由系统实现 |
| 16 | 在现有虚拟桌面启动或切换应用 |

当前双方声明 **0、3、6、12、13、16**，Android 13+ 助手额外声明可选位 **15**，宿主仅在开启系统导航栏时将它加入会话请求；最多 10 个触点。其余位仅定义语义，未实现对应传输和控制方法，也不会因为本机应用自行播放声音而声明音频管线可用。能力声明表示已实现的协议功能，不保证厂商系统或具体应用兼容。

`oneway void touch(token, DesktopTouchFrame)` 不返回逐帧状态。Binder 入口仅校验调用者、会话/布局标识并快速入队，不等待显示锁或系统输入注入；握手、启动、返回、健康检查和停止仍使用同步结果。帧是完整触点快照：缺席 ID 释放、`down=false` 携带最终抬起坐标，空帧释放全部触点；坐标相对画面内容归一化。手写 Parcelable 编码为布局版本、输入代次、触点数，再逐个写入 ID/x/y/down 基本类型，避免每个触点的 Parcelable 标记或类名。解码在分配数组前限制数量并检查剩余长度。

v6 为输入代次增加 4 字节；触控请求相较最初的四个平行数组仍减少 4 字节，并且完全不创建响应 Parcel；生成的 Proxy/Stub 测试验证 `FLAG_ONEWAY` 和空响应。请求体积由 0/1/2/10 触点的 Parcel 序列化回归验证，不等同于真机 Binder 吞吐或延迟基准。

助手拥有独立的单线程触控队列，最多保留 64 个待处理项。过载时丢弃积压帧，先取消当前手势，再处理最新快照；不会单独丢掉抬手后保留旧触点。无效帧/旧会话帧丢弃，瞬时输入失败先取消当前手势并继续下一帧；取消失败、连续三次注入失败、权限或显示故障会锁存会话错误，拒绝后续触控，并由健康检查报告。故障时不续期看门狗，宿主按原流程清理。发送端原有 64 项队列限制仍保留；Binder 自身缓冲区限制及传输异常仍由系统处理。

Back 保留同步状态响应，并作为输入代次屏障：客户端每次 Back 将代次递增，助手在同一显示锁下清空旧队列、取消当前手势后再注入返回键。触控快照携带代次，已出队但等待显示锁的旧帧、旧取消屏障以及迟到的单向 Binder 请求均被丢弃；只有 Back 完成后的新代次可以继续输入。代次必须逐次递增，取消失败时不执行 Back。

触控处理和显示释放共用锁。同步 `stop` 即使先于尚未执行的单向调用到达，也会关闭队列、清空待处理项并取消手势；已取出但还未获得显示锁的帧也无法在释放后注入。单向提交成功只表示事务已提交，不保证触控已执行。

### Structured 与自定义 Parcelable

`DesktopServiceInfo`、`DesktopHandshakeResult` 和 `DesktopStartResult` 使用 structured parcelable：字段、缺省值和可空性声明在 `.aidl` 中，由编译器生成 Java 类、`CREATOR` 和序列化实现。Kotlin 通过 `apply` 构建响应，`DesktopNegotiation` 和扩展函数负责能力协商、参数范围及响应校验。生成类型是可变字段对象，构建完成后在会话内按只读快照使用。

生成器使用对象长度头，能够跳过未知尾字段并为缺失字段提供缺省值；这不代替业务校验。缺少 `status` 视为协议错误，缺少版本/UID/必要显示范围的握手结果也会被拒绝。structured parcelable 在 v5 引入；v6 引入触控输入代次及 Back 屏障；**v7** 引入 structured 启动配置、实际显示信息和会话状态响应，新增必需能力协商、独立取消和只读状态查询，**v8** 新增 resize 和可递增的布局修订号，**v9** 支持动态 DPI，**v10** 支持会话内应用切换，**v11** 增加空闲状态，当前严格拒绝 v10 等旧版本；未启用 Stable AIDL 的接口冻结和兼容性检查。

`DesktopTouchFrame` 和 `DesktopStatus` 继续使用自定义 Parcelable。它们的 `.aidl` 只声明类型，字段和读写实现分别位于同名 Kotlin 类：前者保留紧凑触控格式及解码前长度校验，后者保留仅失败时传输诊断及成功单例。生成类不应提交到源码或再由同名 Kotlin 类实现。测试覆盖 structured 类型及嵌套自定义状态的往返、未知尾字段、无效长度头和缺失状态拒绝。

`DesktopStatus.code == 0` 表示成功；启动结果还包含实际显示信息与本次会话启用能力。控制调用的业务失败返回固定错误码和最多 1024 字符的独立诊断；隐藏 API 的反射异常先逐层解包，按真实异常分类并保留实际诊断，本地异常链保留原始原因，致命 Error 不转换为普通状态；单向触控的瞬时失败只写助手日志，会话故障通过健康检查返回错误码和诊断，不依赖隐藏异常 API。宿主在 `lastError` 中保留原始错误码（包括未知新码）、诊断和本地异常原因，并写入 `AndroidDesktop` Logcat 日志；UI 只按错误类别显示本地化提示，不解析或直接展示诊断。Binder 断连、权限异常和损坏 Parcel 仍使用 Android 的标准传输异常；Shizuku 保留的 `destroy` 事务保持原签名。

| 错误码 | 名称 |
| --- | --- |
| 1 | PROTOCOL_MISMATCH |
| 2 | PERMISSION_DENIED |
| 3 | INVALID_ARGUMENT |
| 4 | INVALID_STATE |
| 5 | UNSUPPORTED_CAPABILITY |
| 6 | APP_UNAVAILABLE |
| 7 | DISPLAY_FAILED |
| 8 | LAUNCH_FAILED |
| 9 | STALE_SESSION |
| 10 | LAYOUT_CHANGED |
| 11 | INPUT_FAILED |
| 12 | CLEANUP_FAILED |
| 13 | INTERNAL |
| 14 | DISCONNECTED |
| 15 | BIND_TIMEOUT |
| 16 | NO_FRAME |
| 17 | INPUT_QUEUE_FULL |

每个助手只握手一次、启动一次；已协商动态显示能力时可以在当前会话调整宽高和 DPI。`healthy` 返回 `DesktopStateResult`，成功确认布局并续期看门狗，失败不续期；`getState` 使用相同状态快照但从不续期看门狗；`stop` 释放后幂等，成功只确认 producer 释放。宿主仍需调用 `destroy` 并等待 Binder 死亡，才能确认助手退出并释放 consumer Surface。

## 验证与设备记录

自动化覆盖：依赖缺失保留现有会话、延迟激活与首帧输入门控、配置保存/非法值回退、连接期间配置快照、自定义横竖屏触控边界、多指索引和边界坐标、取消手势、拒绝非法坐标/重复 ID、独立 Back 能力、旧会话拒绝、部分启动失败清理，以及未确认清理时保留 Surface/资源。UI 回归检查独立二级页和原输入源导航；现有浏览器回归覆盖公共租约、图像与桌面输入。

v6 输入源及首页导航回归共 100 项通过，新增覆盖 Back 前清空积压触控、迟到/已出队的旧触控与取消屏障、重复代次拒绝、取消失败阻止返回，以及真实反射调用的权限分类、嵌套异常、诊断往返和致命错误传播。

2026-10-26 云环境软件验证（Temurin 25.0.1）：`shared` 479 项、`common` 435 项单元测试全部通过，`npm test`、`npm run check`、Android lint 和 arm64 Debug APK 构建通过。可复现的 Gradle 目标：

```sh
./gradlew :shared:testDebugUnitTest :common:testDebugUnitTest :mobile:lintDebug :mobile:assembleDebug -Pandroid.injected.build.abi=arm64-v8a
```

**真机结果：未测试。** 完成以下记录后才能判断支持范围，不能用单元测试代替 P0：

| 项目 | 记录内容 / 验收动作 |
| --- | --- |
| 设备 | 厂商、型号、系统/API、是否 root、厂商额外权限/后台设置 |
| Shizuku | 应用/服务版本、启动方式、实际 UID；至少一台非 root shell 模式设备 |
| 图像 | 默认 1280×720/160 dpi、自定义横屏/竖屏尺寸与 DPI、固定尺寸模式保存后即时调整；浏览器版本、首帧时间、JPEG/WebP、延迟、CPU/内存和连续运行时长 |
| 输入 | 单指、两指交替抬起、10 指、边缘坐标、返回；手机主屏不得收到注入 |
| 主屏与任务 | 主屏同时使用、同应用已运行/单任务、弹窗、权限页、IME、应用退出后的任务去向 |
| 布局 | 应用请求旋转、DPI/尺寸变化、屏幕休眠、锁屏/解锁；当前实现应安全停止或明确报告限制 |
| 失效 | 浏览器失焦/断网、控制租约失效、慢浏览器、切 CarPlay/AA/VNC；无卡住触点 |
| 清理 | 停止、杀助手、停 Shizuku、撤销授权、杀宿主；用 `dumpsys display`/进程列表检查无残留显示/助手 |
| 恢复 | 重启手机、更新 APK（含相同 versionCode 的调试重装）、重新授权、快速失败后再次启动 |
| 受限应用 | 禁副屏、受保护黑屏、任务重定向按不支持记录；不能标为成功 |

P0 真机验证及 P2/P3 后续工作仍由 Issue #40 跟踪。

### 生命周期补强的设备复测步骤

以下步骤需要真实宿主和已配对浏览器，自动化测试不能代替这些结果。每项记录系统、Shizuku 版本与实际 UID，以及测试前后的 `dumpsys display` 和助手进程列表。

1. 不连接浏览器，启动所选应用。Surface 首帧后仍不应接受触控/Back；连接浏览器、开始图像输出后再确认输入可用。取消与停止不应依赖图像就绪。
2. 投影期间停止 Shizuku，再停止或切换输入源。若助手已退出，宿主应完成清理；若仍存活，必须显示清理未确认并阻止切源。确认没有残留显示屏、触点或 Surface。
3. 投影期间从 Shizuku 撤销 WheelPlay 授权。应报告权限失效并清理，不能只显示普通连接中断；恢复授权后用新会话重连。
4. 触控期间触发厂商输入权限限制或助手输入故障。记录原始错误码与诊断，确认健康检查保留输入故障原因，并取消触点、退出助手。不要将通用“会话无效”当作根因记录。

Shizuku API 使用 MIT 许可，版权及许可文本见 [SHIZUKU-API-LICENSE.txt](SHIZUKU-API-LICENSE.txt)。

## 固定参考版本

- [Shizuku API 13.1.5](https://github.com/RikkaApps/Shizuku-API)，UserService/Binder/销毁契约与 Maven source artifact 13.1.5。
- [scrcpy v3.3.3 虚拟显示](https://github.com/Genymobile/scrcpy/blob/v3.3.3/server/src/main/java/com/genymobile/scrcpy/video/NewDisplayCapture.java)，用于核对显示标志/API 版本边界。
- [scrcpy v3.3.3 ActivityManager 包装](https://github.com/Genymobile/scrcpy/blob/v3.3.3/server/src/main/java/com/genymobile/scrcpy/wrappers/ActivityManager.java)，用于核对 shell 启动 Activity 的隐藏 API 签名。


## v7 配置、状态与取消

`start(token, owner, surface, DesktopStartConfig)` 接收组件、宽高、DPI、会话请求能力和必需能力。握手描述服务支持及本次连接允许的能力，会话可以进一步选择只读等子集。返回的 `DesktopStartResult` 含实际 `DesktopDisplayInfo`（displayId、宽高、DPI、旋转、布局修订号）及最终启用能力；宿主验证实际布局和请求一致后才接受；浏览器尺寸在提交前按显示限制归一化，助手不得再次静默调整。当前不支持动态旋转。

`DesktopSessionState` 描述 IDLE/RUNNING/STOPPED/FAILED、有效能力、输入代次、实际显示信息及故障状态。停止后保留最后的显示参数、输入代次及终止故障。`healthy` 用于续期健康检查；`getState` 只读诊断不会延长助手寿命。两者均返回明确操作状态，缺失状态/快照、非法阶段或不一致的活动布局均拒绝。

`cancelInput(token, layout, inputEpoch)` 是独立同步控制操作，使用与 Back 相同的代次屏障，只发 ACTION_CANCEL，不发 UP 或 Back；即使只读会话也可用于清理。触控仍为单向无响应调用，数据包布局与 v6 一致。取消失败返回稳定错误码并保留诊断。Desktop 的阶段和错误同时映射到公共 ProjectionSessionState，启动绑定接受公共协作取消信号。

v7 自动化覆盖配置/实际显示信息的 Parcelable 往返、连接与会话能力降级、只读就绪、独立取消与输入代次、只读查询不续期，以及公共框架的迟到获取、就绪超时、清理失败/超时和终止错误保留。浏览器回归区分正常抬手与取消，并覆盖旧协议兼容及暂停期间的会话/租约校验；插件测试覆盖可选取消和旧插件回退。这些检查不替代上面的真机验收。

2026-11-11 生命周期补强新增 7 项回归：浏览器图像发布前的输入门控及独立取消、授权撤销的权限分类、助手退出后解绑失败、助手提前死亡、助手存活时拒绝确认清理、停止失败后继续销毁，以及健康状态快照中的原始故障诊断。桌面输入源专项 58 项、全量 `shared` 502 项 / `common` 524 项单元测试、浏览器 183 项测试、浏览器语法检查、Android lint 和 arm64 Debug 构建全部通过；设备验证仍未完成。

本轮使用上面的 Gradle 目标并添加 `--no-configuration-cache --max-workers=4`。指定 `android.injected.build.abi=arm64-v8a` 时，本轮 AGP 输出为 `mobile/build/intermediates/apk/debug/mobile-debug.apk`，已核对版本 `0.3.0-web-debug`、arm64 原生库及本次修复的 DEX 内容；不要误用 `outputs/apk/debug/` 中遗留的旧安装包。

## v8 浏览器动态分辨率

- 复用 Web UI 的实际像素 viewport 和“自适应浏览器尺寸”开关。已有 viewport 用于首次启动，迟到 viewport 在会话内应用；临时断开不恢复默认值。手动配置不会被 viewport 覆盖。宿主对后续变化防抖 300 ms、去重，并只保留一个最新待处理目标。
- `resize(token, layout, inputEpoch, surface, width, height)` 返回 `DesktopStateResult`，要求协商 `RESIZE_DISPLAY`。DPI 沿用当前值，成功必须保留 displayId，并将 layoutRevision 和输入代次各递增一次。尺寸和显示确认限时 2 秒；目标应用不重新启动。
- 新离屏 Surface 在独立工作线程准备，不推进 Web 视频代次、不发布图像，也不阻塞健康检查。大像素缓冲区先于 GL 线程分配，避免分配失败留下未返回的线程。准备失败且资源清理确认后保留旧画面，对同一目标不自动重试；改变目标尺寸可重试。
- 切换前关闭输入并丢弃旧布局的待执行输入。助手在同一显示锁内建立输入代次屏障、取消触点，调整显示并确认实际布局后替换 Surface，更新触控映射。成功后宿主激活新输出、推进 videoEpoch，再释放旧输出。新 Surface 首帧及图像发布前不开放输入；新 Surface 首帧超时为 15 秒。
- 浏览器布局代次变化时清空本地触点和待发送移动，持续按住的手指必须重新按下才能输入。动态桌面拒绝不携带媒体代次的旧版浏览器输入；旧版浏览器仍可查看。其他输入源的兼容行为不变。
- 显示调整开始后的异常、确认超时和布局不符会停止会话，不自动销毁后重建。Binder 结果不明确时保留新旧 Surface，待助手退出确认后释放；停止也等待迟到的准备任务，不允许提前放弃 Surface 所有权。
- 状态页显示实际生效的宽高和 DPI。支持宽高调整及硬件 H.264/WebRTC；动态 DPI、应用自主旋转不在本轮范围。

自动化回归覆盖 viewport 选择/上限/去重、DPI 和保存值保持、原地切换顺序、首帧门控、准备失败/不重试、持续健康检查、连续变更合并、旧触控/Back 丢弃、停止竞态、清理未确认、v8 Binder 往返及异常响应、旧浏览器输入拒绝和浏览器跨布局手势隔离。模拟器/真机结果应单独记录，不能以这些测试代替设备兼容性验收。

### 2026-12-04 动态分辨率验证

- Android 16 / API 36 arm64 模拟器，Shizuku `13.6.0.r1086.2650830c`，服务与助手均为 shell UID 2000。测试应用为模拟器上已有的 `com.example.displaylauncher`，不是物理手机兼容性结论。
- 已知 viewport 启动为 1920×1080；随后依次调整为 1280×720、1080×1920、1600×900、1920×1080、1280×720，最后将连续三个请求合并到 2560×1440。七张 JPEG 的实际解码尺寸均匹配系统显示尺寸；全程 displayId 为 7、DPI 为 160，videoEpoch 从 1 递增至 7。观察到的调整到图像/输入就绪约 1.15–2.07 秒（含 300 ms 防抖与状态轮询，不代表真机性能承诺）。
- 重复尺寸未推进 videoEpoch；连续请求只推进一次；每次调整后旧 videoEpoch 的触控被拒绝；当前布局双指按下/释放后仍保持就绪。断开浏览器后保持 2560×1440。停止后 `dumpsys display` 无本源虚拟显示，进程列表无本源助手。
- 实测修复了既有 Android 16 启动问题：`InputManager.getInstance()` 不再存在，改为从 shell Context 获取系统 InputManager，再使用既有的显示定向注入方法。
- 单元测试、244 项 JavaScript 测试、真实 Chromium 媒体回归（含 JPEG/WebP、按住手指跨布局、旧帧隔离）、Android lint 和 arm64 Debug APK 构建通过。模拟器实测图像格式为 JPEG；WebP 的浏览器链路由 Chromium 回归覆盖。
- 按用户要求未在已连接物理手机上安装或运行本次构建；非 root 真机、厂商差异、长时间运行及 4K 内存压力仍待单独验收。

### Surface 硬件视频输出

- 遵循共享显示设置中的串流方式：选择「JPEG 兼容模式」后，新建桌面输出直接使用 Surface 图片链路，不查询或分配硬件编码器，也不启用 WebRTC；动态尺寸调整准备的输出同样遵循该偏好。图片格式和质量继续使用共享设置。
- `DesktopVideoOutput` 将 `VirtualDisplay` 直接接到 `MediaCodec.createInputSurface()`，不经 CPU 像素回读。编码器只选硬件 AVC，按实际尺寸/帧率能力筛选；优先使用显示设置的 30/60 FPS，60 不支持时尝试 30。无可用硬件编码器时回退原图像链路，并写入诊断日志。
- 目标码率按像素数与帧率计算，限制在 2–24 Mbps 并服从编码器能力。禁用 B 帧，关键帧间隔 1 秒，配置 100 ms 静态帧重送；浏览器加入、恢复和关键帧请求通过独立 drain 线程调用编码器。`window.wheelplayStats.source.processor` 显示实际编码器名称。
- SPS/PPS 转换和 Annex-B 校验复用 `ProjectionAvcStream`。编码结果接入既有 `BrowserProjectionVideo` / `WebVideoSource`：WebRTC 确认首帧后暂停本地解码和图像压缩，回退时从新关键帧恢复解码。准备中的输出不推进 Web 视频代次，也不发布帧。
- 动态尺寸仍保留 displayId 和 DPI，准备新编码器/Surface 后提交显示调整，激活新视频代次并重新协商 WebRTC，再释放旧输出。停止先让助手释放显示，再停止 drain、释放编码器与 Surface；编码线程异常会由会话健康检查触发停止和清理。
- Android API 依据：[MediaCodec](https://developer.android.com/reference/android/media/MediaCodec)、[MediaFormat](https://developer.android.com/reference/android/media/MediaFormat)。

### 2026-12-04 vivo 硬件视频验证

- vivo V2547A，Shizuku shell，既有测试应用 `ti.folia.ming`；真实 Chromium 通过局域网连接，实际编码器 `c2.qti.avc.encoder`，H.264/WebRTC。
- 原图像路径在 2494×1728 下的约 15 秒采样中，`Bitmap.nativeCompress` 占图像线程约 99% CPU，捕获的压缩区间平均约 840 ms。新路径在相同尺寸下，编码/发送约 60 FPS，浏览器解码采样约 59–61 FPS；浏览器呈现多数约 55–59 FPS，个别样本降至约 43 FPS，不能将解码帧率视为屏幕显示帧率。
- 验证序列为 2494×1728 → 1080×1920 → 1920×1080 → 2494×1728。系统显示和浏览器解码尺寸一致，displayId 始终为 6、DPI 为 320；切换后旧代次触控被拒绝。测得恢复至可输入/WebRTC 就绪约 3–5 秒，含测试命令和状态采样开销。
- WebRTC 工作时，原 `wheelplay-video` 图像线程采样 CPU 为 0%，编码 drain 线程约 3.4% 单核占用；不包括系统硬件编码服务的开销，也不是长时间功耗结论。
- 主动模拟 WebRTC 失败后恢复 WebP 图像输出，图像尺寸正确且可输入。高分辨率图像回退仍受软件压缩性能限制。
- 停止后未发现本源虚拟显示、助手进程、`desktop-video-encoder` 或 `wheelplay-video` 线程残留。全量 `common` 711 项单元测试、桌面专项复测、Android lint 和 arm64 Debug 构建通过。
- 此结果仅覆盖该设备、测试应用、Chromium 和当前网络；其他厂商、车机浏览器、长时间温控及内存压力仍需验证。

## 虚拟屏输入法（实验性）

- Android 13+ 的可信虚拟显示在 WindowManager 接管后，由 Shizuku 助手设置 `DISPLAY_IME_POLICY_LOCAL`，请求在该虚拟屏显示系统输入法，与“系统导航栏”开关无关。旧系统沿用原有策略。
- 仅配置本次会话拥有的非主屏 displayId。设置后读取策略确认，拒绝或调用失败会使启动失败；成功日志为 `ShizukuDesktop: Display <id> IME policy LOCAL applied`。策略随本次虚拟显示使用，原地调整尺寸无需重新配置。
- 策略确认不代表输入法界面验证通过；需实测输入框聚焦、中文候选、键盘收起、主副屏切换及横竖屏尺寸调整。浏览器通过现有触控操作副屏软键盘，不提供浏览器实体键盘或浏览器本地输入法的文本转发。

## 系统导航栏（实验性）

- 输入源设置中可开启“系统导航栏”，默认关闭，持久化保存，下次启动虚拟桌面生效。运行中切换不会重建或修改当前虚拟屏；尺寸调整继续保留该屏的系统装饰配置。
- 当前仅在 Android 13+ 的 trusted display 路径提供此功能。通过功能位 15 `SYSTEM_DECORATIONS` 协商，在启动请求中按开关选择，并在开启时列为必需能力；助手不支持时明确失败，关闭后仍可使用原有路径。协议结构与 v8 版本保持不变。
- 助手仅为本次虚拟屏增加 `SHOULD_SHOW_SYSTEM_DECORATIONS`，系统决定是否创建导航栏、状态栏、副屏桌面及壁纸，并向应用提供对应 Insets。不会设置手机主屏的系统导航模式，不合成固定底部留白，不裁切画面。应用是否避让取决于自身 Insets 处理。
- 开关表示请求系统装饰，不保证设备有副屏底部导航栏；部分系统只创建状态栏。浏览器原有返回按钮继续保留。

### 2026-12-05 vivo 验证

- vivo V2547A、Shizuku shell、320 DPI。开启后横屏 1280×720 和竖屏 1080×1920 均创建了副屏状态栏、壁纸与系统副屏桌面；窗口记录包含 82 px 高的 `statusBars` Insets。
- 两种方向下 `mVivoHasNavBar=false`，没有导航栏窗口或 `navigationBars` Insets。因此本机未验证通过底部避让及系统栏返回/Home，不能将标记被接受当作导航栏可用。
- 关闭后重新启动，副屏不再创建状态栏。开关持久化、启动参数、旧能力拒绝和会话中修改不立即生效有自动化回归覆盖。

### 2026-12-05 模拟器与自动化验证

- Android 16 / API 36 模拟器，1280×720、160 DPI，创建 `NavigationBar8`，窗口状态中有可见的底部 `navigationBars` Insets `[0,696][1280,720]`（24 px），图像回传与输入就绪正常。
- 此次未确认系统栏 Home/返回手势可用：通过 ADB 向副屏注入底部上滑后，前台应用未变化。系统窗口/Insets 验证通过不代表全部导航交互通过，浏览器返回按钮仍是已有控制入口。
- 桌面专项与 `SourceNavigationTest` 共 100 项测试通过，`mobile:lintDebug`、`mobile:assembleDebug` 及 `git diff --check` 通过。最新 Debug APK 已安装到 vivo；验证结束清理测试虚拟屏与助手，vivo 的导航栏选项保持关闭。

### vivo 应用分身启动兼容

OriginOS 在启动启用了应用分身的应用时，即使指定了宿主用户和 Activity，也可能先在目标屏启动 `com.vivo.doubleinstance/.DoubleAppResolverActivity`（`CHOOSER_DOUBLE_APP`）。旧启动检查仅接受所选包名，导致两秒后把等待用户选择的正常流程误报为启动失败，并销毁虚拟屏。哔哩哔哩 9.22.0 在 vivo V2547A 上复现此情况。

启动检查现在也接受目标虚拟屏上的这一系统选择界面，让图像和输入链路先就绪，由用户选择原应用或分身。匹配同时校验顶层/根 Activity、Intent action、系统应用标记及系统 UID；主屏任务、系统桌面、未知应用及同名第三方应用仍不算启动成功。无需修改应用分身设置或自动选择账号。

本轮桌面专项 81 项测试、lint 和 Debug 构建通过。已安装到 vivo，确认选择界面可持续停留在虚拟屏，输出为浏览器请求的 2494×1728。

### 副屏方向与视频全屏

- 已移除默认方向选项，旧 `orientation` 偏好不再读取。动态尺寸直接遵循浏览器 viewport，关闭后恢复保存的宽高和 DPI。
- Android 12+ 在确认应用任务已进入副屏后、开放输入前，对本次创建且校验过的副屏调用 `IWindowManager.setIgnoreOrientationRequest(displayId, true)`。显示画布仍由浏览器尺寸决定；窗口管理器在画布内处理应用方向及必要的竖屏 letterbox，视频请求横屏时重新计算应用边界，避免保留旧竖屏窗口。Android 10–11 沿用原方向策略。
- 通过 ServiceManager 直接连接窗口服务 Binder，避开 shell app_process 中未初始化的 ApplicationSharedMemory。等待目标屏任务出现后再配置：DisplayManager 创建返回时，WindowManager 可能尚未创建 DisplayContent，过早调用会被静默忽略。
- 不改手机主屏或全局方向设置。策略随该副屏的生命周期使用，尺寸调整继续沿用；调用失败按显示错误清理会话，不声称修复成功。
- 保留 rotation 0 及实际宽高/DPI 校验。窗口内部重新布局不会旋转或裁切视频；浏览器触控仍按完整输出画布归一化映射到同一副屏。浏览器尺寸变化继续使用现有 Surface/显示/触控布局事务、视频代次和首帧输入门控。
- API 依据：[AOSP IWindowManager](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android12-release/core/java/android/view/IWindowManager.aidl)、[DisplayContent](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/wm/DisplayContent.java)。

验证结果：104 项桌面及设置导航测试全部通过，Android lint、Debug 构建及 diff 检查通过。模拟器完成横竖屏和连续 viewport resize，displayId、DPI 保持不变，视频帧尺寸与输入布局一致，旧代次触控被拒绝。最新构建已安装到 vivo；新建副屏自动应用策略，浏览器点击哔哩哔哩全屏后窗口由居中的 1197×1728 扩展为完整 2494×1728，`areBoundsLetterboxed=false`、`ROTATION_0`。重复退出、进入全屏正常，浏览器返回及全屏左上角应用返回均命中；主屏方向策略保持原值。其他厂商和 Android 10–11 的全屏兼容性尚未实机验证。

### v9 浏览器缩放映射 DPI

- 浏览器 viewport 消息携带 `scale`，与宽高使用同一次采样的像素倍率：`devicePixelRatio × zoom`，其中 `zoom` 在“忽略浏览器缩放”开启时使用 `visualViewport.scale`，否则为 1；沿用现有像素尺寸换算。倍率 1×、1.25×、1.5×、2× 分别对应 160、200、240、320 DPI，四舍五入并限制在 72–640 范围。仅倍率变化也会重新上报。
- 自适应开启但还没有浏览器时使用备用宽高和 160 DPI；旧浏览器消息未携带倍率时按 1× 处理。无效倍率拒绝，不覆盖上一份有效 viewport。手动设置的 DPI 仅在关闭自适应时使用，切换开关恢复本次会话保存的宽高与 DPI，不覆盖偏好。
- `resize(..., width, height, dpi)` 在同一布局事务内调整尺寸和密度，保留 displayId；即使宽高不变，也递增布局/输入代次、切换视频输出并等待首帧后开放输入。协议升级为 v9，旧助手在握手时拒绝，避免以旧参数结构调用 resize。
- 上方 v8 验证记录中的“DPI 固定”为当时行为；v9 以本节为准。

验证：126 项 Android 测试（含桌面、设置导航及插件 viewport 回归）、245 项浏览器测试、lint 和 Debug 构建通过。Android 16 模拟器的 displayId 始终为 11：1920×1080 下 1×→1.25×→1.5×→2×→1× 对应 160→200→240→320→160 DPI；1080×1920 / 2× 为 320 DPI。通过设置界面关闭跟随后恢复保存的 720×1280 / 300 DPI，再开启恢复 1080×1920 / 320 DPI。各次切换均收到匹配尺寸的新代次图像并恢复输入，旧代次触控被拒绝。新版已安装到 vivo，本轮 DPI 动态切换的设备验证在模拟器完成。

### Chrome 设备模拟中的 DPR 更新修复

- 在真实 Chrome 复现两条丢失路径：390×844 等手机 viewport 的宽高比低于旧下限 0.5，被浏览器直接忽略；保持 CSS 宽高不变只切换 DPR 时，Chrome 未发出当前监听的 resize 事件。
- 浏览器与服务端的 viewport 比例范围同步为 0.25–4，支持细长竖屏；继续校验像素边界及偶数取整。现有 400 ms 连接心跳检测 DPR 标量变化，变化后复用 180 ms 防抖上报；不增加轮询定时器，稳定状态不读取布局、不重复上报，断连随心跳停止。
- `scripts/test-media-presentation.mjs --viewport-only` 使用真实 Chrome 设备模拟验证 390×844、DPR 1→2→3→1.5→1，确认无窗口 resize 事件仍逐次上报，并检查稳定状态去重。127 项 Android 测试、247 项浏览器测试、lint 和 Debug 构建通过。
- Chrome 实际连接 Android 16 模拟器：DPR 2→3→1 对应 780×1688 / 320 DPI、1170×2532 / 480 DPI、390×844 / 160 DPI，displayId 保持为 12。修复构建已安装到 vivo；浏览器需要刷新页面以载入新的脚本。

### 网页虚拟桌面控制条

- 使用五个按钮组成浮动控制条：返回、设置、拖动手柄、返回、设置。停靠左侧时显示前一组操作按钮，停靠右侧时显示后一组，让手柄始终位于朝向画面的内侧。展开尺寸 148×56 CSS px，收起尺寸 48×56 CSS px。返回按键仍受服务端能力和输入可用状态限制；没有可用返回能力时设置入口仍保留。
- 鼠标或触摸拖动手柄后就近停靠左右边缘；点击手柄展开/收起操作按钮，聚焦手柄后可用方向键调整、Home 恢复默认位置、Escape 收起。本地保存停靠侧和相对高度，刷新后恢复；横竖屏、安全区和忽略浏览器缩放模式下保持在可见区域。
- 停靠后闲置 3 秒自动收起；拖动、按住按钮、设置/尺寸弹窗和键盘焦点期间不收起。换边和收起/展开使用可中断的宽度及淡入淡出动画，贴边方向保持固定，动画中重新拖动会冻结当时的按钮宽度以保持跟手；遵循减少动态效果偏好。隐藏的重复按钮同时退出焦点和辅助功能树。
- 控制条操作不穿透到投影应用。网页设置复用现有模态弹窗，打开时释放远端输入，关闭后恢复交互和入口焦点；全屏和画面暂不可操作时仍可打开设置。
- 真实 Chrome 回归覆盖返回键按下/抬起、设置入口与输入隔离、焦点恢复、鼠标/触摸拖动、左右按钮排序、换边动画插值、闲置收起/点击唤醒、动画中再次拖动、键盘焦点保持、减少动态效果、横竖屏及返回不可用状态；手工检查刷新恢复位置与窄屏弹窗。
- 2026-12-05 vivo V2547A 实机验证：安装新 Debug APK，浏览器连接手机局域网服务；返回按钮能关闭应用侧栏；设置在普通/全屏模式可打开，关闭后恢复焦点和输入；拖动贴边无误触，刷新后恢复位置。390×844 / DPR 2 对应副屏 780×1688 / 320 DPI，恢复 960×540 / DPR 1 后仍为同一 displayId 6。测试浏览器已关闭，手机服务与虚拟桌面保持运行。
- 五按钮与闲置收起版本已于 2026-12-05 21:58 更新至 vivo；HTTP 提供的 app.js SHA-256 与工作区一致。新交互通过真实 Chrome 回归（包括动画插值与动画中重新拖动）、247 项 JS 测试、Android lint 和 Debug 构建。此轮设备已有其他浏览器连接，新版网页需由该浏览器刷新加载。

### v10 运行中切换投屏应用

- 手机端选择投屏应用后，通过 `launchApp(token, layout, inputEpoch, component)` 在现有虚拟桌面立即打开；沿用 displayId、Surface、视频输出与浏览器连接。切回同一副屏上已打开的入口时优先将原任务带到前台，保留其页面栈。
- `LAUNCH_APP` 单独协商；协议版本为 v10。仅复用属于本会话副屏的任务，不将手机主屏任务作为复用目标。应用成功进入副屏前台（或进入已验证的系统分身选择器）后才保存选择。
- 切换与 resize/返回/输入在同一 IPC 队列串行执行。切换前取消手势并递增输入代次，丢弃旧输入；仍按住的手指须先释放。应用不可用/启动失败仍消耗代次，保留会话并允许重试；通信或布局异常按原有失败流程清理。
- 界面显示切换进度，操作期间禁用重复选择；停止会话会立即结束等待中的切换，迟到的结果不能覆盖之后保存的选择。
- 2026-12-05 vivo V2547A 实机验证：YouTube → 设置 → YouTube → 设置均在 displayId 8 完成，浏览器原生 Video 的 `srcObject` 引用保持一致、播放时间持续递增且触控恢复；设置任务 31648 切回后恢复到原先的电池页面（`PowerSavingManagerActivity`），未重建任务。736 项 common 单元测试、Debug APK 构建与 lint 全部通过。
- 完整新版（含选择器即时生效文案）已于 22:28 更新到 vivo，选择恢复为 YouTube。

### 换浏览器后的 DPI / YouTube 布局排查

- 2026-12-05：Chrome 自动回归补充同时修改 viewport 宽高与 DPR 的序列，包含 844×390 / DPR 3、1920×1080 / DPR 2、2560×1440 / DPR 2、1700×900 / DPR 1.5；上报宽高和 scale 均匹配，无遗漏。
- vivo 当前用户 Chrome 对应 2224×1728 / 320 DPI；系统显示信息与百度网盘、YouTube 的 Activity Configuration 均为 320 DPI。尚无证据表明普通 resize 漏传密度。
- YouTube 从 2224×1728 / 320 DPI 动态切到保存的 1280×720 / 160 DPI 后，观察到标签按钮与部分文本的缩放比例不一致；需继续定位应用处理配置变更与视频输出之间的差异，不能直接归因于 DPI 未更新。此轮未引入强制重启应用等规避行为。

### v11 空闲桌面与 WebUI 应用入口

- WebUI 浮动工具栏在返回旁增加“应用”入口，直接浏览、搜索并切换可启动的应用；支持重新打开上一个应用。面板属于浏览器，虚拟屏没有 Activity 时也可使用。
- 助手按本会话的 displayId 检查可见任务：Android 10–11 使用 `getAllStackInfos`，Android 12+ 使用 `getAllRootTaskInfos`。判断任务的 `visible` 和 `topActivity`，不以任务仍存在或画面为黑色作为依据。连续至少 400 ms 没有可见任务才报告 `desktopIdle`，短暂页面切换不会立即弹出面板。
- 桌面空闲仍保持 `RUNNING`，保留虚拟显示、Surface、视频代次和浏览器连接。WebUI 自动打开应用面板；关闭后显示“选择应用继续”及应用按钮，后续心跳不会反复弹出。正常启动应用后恢复投屏输入。
- 应用面板打开或桌面空闲时拦截触摸、键盘和返回；后端空闲状态也禁止投屏输入，并取消已有手势。应用启动失败保留面板及会话供重试。隐藏任务接口不可用时保留手动应用入口，不把检测失败误报为空闲或会话故障。
- 应用列表与启动请求沿用已认证 WebSocket，仅作用于当前桌面会话；校验会话 generation 和请求编号，过期响应不能覆盖新会话。新增 Binder 状态字段，协议升级为 v11。

验证：248 项浏览器单元测试、110 项 Android 专项测试、真实 Chrome 媒体/输入回归、Android lint 和 Debug 构建通过。覆盖空闲防抖、未知可见性、空闲时保持 Surface、重新打开恢复输入、过期会话拒绝、搜索、失败重试及面板输入隔离。

模拟器验证：Android 16 / Shizuku shell、真实 Chrome 连接新版 APK，完成返回退出→自动应用列表→关闭面板显示空闲提示→重新打开上一个应用。恢复前后 displayId 为 15，另经实际 WebSocket 请求确认 sessionId 和 videoEpoch 不变、输入恢复；960×640 与 390×844 浏览器布局均可用，窄屏无横向溢出。开启系统导航栏时返回到系统副屏桌面，不误判为空闲。本次未验证其他厂商设备的任务可见性接口。

2026-12-05 vivo V2547A / Android 17 验证：安装包含 v11 状态协议与 WebUI 应用面板的新 Debug APK。原配置为 YouTube、1280×720 / 160 DPI、跟随浏览器尺寸开启、系统导航栏关闭。

- YouTube 首页返回后进入空闲，自动展示应用面板；关闭后保留“选择应用继续”和应用入口；重新打开后画面及输入恢复。实际 WebSocket 验证 displayId 保持 14，sessionId、videoEpoch 均不变，应用列表返回 199 个入口。
- 真实 Chrome 完成手动打开、自动弹出、关闭、重新打开上一个应用以及 960×640 / 390×844 布局检查；窄屏没有横向溢出，未记录 JavaScript 异常。
- 开启系统导航栏后另建测试会话，返回显示 `com.bbk.launcher2/.gms.SecondaryDisplayLauncher`，不会误报空闲；重新打开 YouTube 后 displayId 仍为 15，sessionId、videoEpoch 均保持不变。
- 验证完成后停止测试会话，选择保留 YouTube，系统导航栏恢复关闭，保存的尺寸/DPI 和自适应选项保持原值。新版 APK 留在设备上，本轮未发现需要补修的问题。
