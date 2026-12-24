# 替代小布:把 Mika 做成 ColorOS 的系统级 AI

调研对象:[Eta](https://github.com/Mangi-11/Eta)(GPL-3.0)、[Movo / Fartown](https://github.com/Fartown/Movo)(Eta 的开源衍生,PolyForm 非商业)、
[breeno-rikkahub](https://github.com/timetetng/breeno-rikkahub)(MIT)、[zafiro](https://github.com/niki914/zafiro)(MIT)。

> **2026-12-24 复核(两处需留意)**
> 1. **来源核对**:`Fartown/Movo` 目前公开检索未找到相符的开源仓库,本文涉及 system_server 电源键消息与小布记忆桥的技术细节,以 [Eta 的公开技术实现](https://github.com/Mangi-11/Eta) 为准;许可声明中的原归因暂保留,核实后再定。
> 2. **前提待重测**:下文「设默认助理无效」是立项时按 ColorOS 旧版本得出的结论。Eta 现已演进为原生 `VoiceInteractionService` 数字助理(设为默认助理后长按电源键可直接带屏直唤,并已移除厂商助手接管),[ColorOS 唤语](https://github.com/Andrea-lyz/ColorOS-Assistant-Restore) 也在 ColorOS 17 国内版(`V17.0.0.103`,`regionmark=CN`)验证了把电源键入口交还给默认助理。Mika 自身的原生助理四件套和 `AssistantRole` 已齐全,**真机恢复后应先实测「设为默认助理 → 长按电源键」**,再决定 `system_server` hook 是保留为主入口还是降级为兜底。

## 一句话结论

**ColorOS 上换默认数字助理没用**:电源键不走 Android 标准的 ASSIST 链路,而是 ColorOS 自己在 system_server
里硬编码一条消息直接拉小布。要替代它,唯一的路是 **LSPosed hook system_server 拦下这条消息**。

## 为什么设默认助理无效

Android 标准的助手入口有三个:VoiceInteractionService 绑定、ACTION_ASSIST、ACTION_VOICE_COMMAND。
Mika 已经把这几个都注册好了(`app/src/main/java/com/wangzan101/mika/assist/`),在 AOSP 或接近原生的 ROM 上,设成默认助理就能长按唤起。

但 ColorOS / realme UI 的电源键长按**不看这个设置**。它在 system_server 的
PhoneWindowManagerExtImpl$OplusSpeechHandler.handleMessage() 里收到一条固定消息(某个 what 值),
直接构造 Intent 拉起小布。用户改 secure settings 里的 `assistant`,这条路径根本不读它。

Movo/Eta 的解法就是 hook 这个方法,按「目标」分发:

```
目标 = 小布    → 调原方法(保持厂商原样)
目标 = Gemini  → 拦截,分给 Gemini
目标 = 自己    → 拦截,分给自己的浮窗
```

## Mika 现状盘点

| 能力 | 状态 | 位置 |
| --- | --- | --- |
| 原生数字助理四件套(VoiceInteractionService / SessionService / AssistActivity / RecognitionService) | ✅ 齐全 | `app/assist/`, `app/assistant/` |
| 唤醒时的屏幕上下文采集 | ✅ 有(SHOW_WITH_ASSIST \| SHOW_WITH_SCREENSHOT) | `app/assistant/AssistScreen.kt` |
| LSPosed 模块骨架(libxposed 102,配置通道,CI) | ✅ 有 | `companions/mika-hook/` |
| 个人数据(短信/通话/通讯录/日历/健康/媒体) | ✅ 有 | `core/cap/phonedata/` |
| Root 工具(11 个,含抓包/文件/后台命令) | ✅ 有 | `core/cap/root/` |
| **电源键接管(system_server hook)** | ✅ 已实现,默认保持小布,可在「唤醒与对话」切换目标 | `companions/mika-hook/src/main/java/com/wangzan101/mika/hook/SystemServerHooks.kt`, `app/assistant/WakeRouting.kt` |
| **唤醒与对话设置页 / 兜底面板** | ✅ 已实现(电源键三档、默认助理角色、语音唤醒) | `app/assistant/ui/WakeAndConversationScreen.kt`, `app/assist/WakeOverlayActivity.kt` |
| **本地语音唤醒「你好米卡」** | ✅ 已实现,待发声验收 | `app/voice/kws/`, `docs/dev/assistant.md` |
| **小布记忆(com.oplus.aimemory)** | ✅ 已实现(进程内只读桥) | `companions/mika-hook/src/main/java/com/wangzan101/mika/hook/MemoryHostDatabase.kt`, `core/cap/root/BreenoMemoryTool.kt` |
| **ColorOS 私有数据(便签/录音摘要)** | ❌ 缺 | 待建 |
| **一圈即搜** | ❌ 缺 | 待建 |
| 通知历史本地库 | ❌ 缺 | 待建 |

**关键:Mika 的入口层已经具备了,缺的是"让电源键真的走到 Mika"这一步。** 这正好是我们上一轮建好的
`companions/mika-hook` 要扩展的地方。

## 目标架构

```
                    ┌─────────────────────────────────────┐
   长按电源键 ──────▶│ system_server                        │
                    │  PhoneWindowManagerExtImpl$          │
                    │   OplusSpeechHandler.handleMessage() │
                    │         │                            │
                    │    [mika-hook 拦截]                   │
                    │         │                            │
                    │  目标=小布 → 原方法                    │
                    │  目标=Mika → 分发到 Mika 浮窗          │
                    └─────────────┬───────────────────────┘
                                  │  (和标准 ASSIST 一样落到)
                                  ▼
                    ┌─────────────────────────────────────┐
                    │ Mika App (com.wangzan101.mika)       │
                    │  MikaVoiceSessionService             │
                    │    → AssistantSession(屏幕上下文)      │
                    │    → AgentLoop(现有 Runtime)          │
                    │    → 工具:日历/闹钟/短信/root/抓包…   │
                    └─────────────────────────────────────┘
```

模块进程分工(照 Movo 的做法):

| 进程 | 装什么 hook |
| --- | --- |
| system_server | 电源键接管、助理角色校正、一圈即搜、无障碍保护 |
| `com.oplus.aimemory`(小布记忆) | DataShareProvider.call 只读查询桥(已实现) |
| 目标 App(抓包时) | 证书信任接管、明文记录(上一轮已做) |

## 实施路线(按依赖排序)

### A. 电源键接管(Mika 的胜负手)

**A1. 探测真实 hook 点** ← 必须先做,见 `tools/probe-coloros.sh`

Movo 文档写的 PhoneWindowManagerExtImpl$OplusSpeechHandler + what == 0x3F3 是某个 ColorOS 版本。
ColorOS 17 / Android 17 上类名和方法名都可能变。探测脚本会打出 framework 里真实的位置。

**A2. 在 mika-hook 里加 system_server hook**

- onSystemServerStarting(param) 是 libxposed 提供的 system_server 入口
- 反射找到 OplusSpeechHandler 类,按方法签名(收 `Message` / what 判断)定位,不按混淆名
- 目标态三档:小布 / Mika / 系统默认,写在配置里
- **失败开放**:类找不到、方法签名对不上 → 只记日志,不动系统原逻辑
- 拦截到目标=Mika 时:构造 ACTION_ASSIST 或直接 `showSession()`,让 Mika 的浮窗起来

**A3. 助理角色校正**

Mika 设为默认助理(android.app.role.ASSISTANT + secure settings)这一层仍然要做:
hook 拦住电源键后,VoiceInteractionSession 的绑定要靠这个角色。用 AssistantManager 在开机/解锁时校正。

### B. 小布记忆(个人上下文的核心差异点)

ColorOS 17 的小布记忆在 `com.oplus.aimemory` 的 `ai_memory` 数据库,**新版是加密 Room 库**。

两条路(照 Movo):
1. **进程内只读桥(首选)**:hook `com.oplus.aimemory` 的 DataShareProvider.call(String,String,Bundle),
   Mika 经 root 以固定 method 调用,模块在持有数据库权限的进程里执行固定只读查询。不提取密钥、不关宿主连接。
2. **Root 快照(兜底)**:主库 + WAL/SHM 复制出来,只读打开,查完删。加密库快照读不了时会明确提示需要桥。

查询只允许预定义的三类:系统记忆、个人订单、已保存地点。字段白名单,不向模型暴露任意 SQL。

### B(已完成). 小布记忆读取 —— 真机验证通过

ColorOS 17 上记忆库 `ai_memory` 是加密的:root 拷出来主库头不是 `SQLite format 3`,
WAL 是标准格式但单独读不出内容。所以 root 直读这条路走不通,必须走进程内桥。

实现(`companions/mika-hook` 的 MemoryHooks/MemoryHostDatabase/MemoryQuery):
- hook `com.oplus.aimemory.provider.DataShareProvider.call(String,String,Bundle)`,只认约定 method,
  只接受 uid 0(root) 调用,其它一律放行给小布自己。
- **不提取密钥、不初始化 Room、不关闭宿主持有的连接**:反射拿到 com.oplus.aimemory.db.MemoryDatabase
  (保留类名、继承 RoomDatabase)的静态实例 + SupportSQLiteOpenHelper,借它已打开的加密连接做只读 rawQuery。
- 三种固定操作:search(记忆/收藏文章)、orders(订单/账单/快递)、places(收藏地点)。字段白名单 + 参数绑定,
  不暴露任意 SQL;结果 base64 塞回 Bundle,请求/响应都有大小上限。
- Mika 侧 breeno_memory_read 工具用 root 跑标准 `content call --uri ... --method ... --arg <base64>`,
  解出结果标为不可信(记忆里的文章正文可能藏指令)。

真机实测:读到微信收藏的文章「香港大学开源 Game-Anything」(article_info 场景,含全文摘要),
证明加密库通过宿主连接查询成功。需要 LSPosed 作用域勾 `com.oplus.aimemory` 且完整重启一次。

参考:Mangi-11/Eta 的 `hook/aimemory/`(GPL-3.0),本仓库独立实现,思路相同。

### B2. 本地唤醒词(已实现,待发声验证)

为什么不接管"小布小布":唤醒词检测在小布 native 层 + 厂商私有协议,ROM 升级即坏,且只能用它那一个词。
更好的方案是用 Mika 已依赖的 sherpa-onnx 做本地 KWS——自定义唤醒词、全本地、不联网、跟 ROM 无关。

实现:
- `app/src/main/java/com/wangzan101/mika/voice/kws/SherpaKws.kt`:常驻 KeywordSpotter
  (WenetSpeech 3.3M zipformer2 transducer,ppinyin token),边录边喂 PCM,命中回调 + 4 秒冷却。
- `KwsAssets.kt`:模型(4.6MB)内置在 assets/kws/,首次启动解到 filesDir。不走在线下载,
  不依赖 release 附件或网络。
- `KwsService.kt`:麦克风型前台服务,常驻听麦;命中后调 MikaVoiceInteractionService.showSession()
  (和长按电源键同一个面板),没绑成助理时退到 ACTION_VOICE_COMMAND。
- `WakeWord.kt`:唤醒词到关键词表一行的转换(默认"你好米卡"),有单测。
- 开关:设置 › 语音输入 › 离线语音包页顶部的"语音唤醒",默认关(常驻听麦耗电)。

现状:`MikaKws: listening for wake word` 已在真机跑通,模型加载成功。还差"喊出来能否触发"的发声验证
(需要用户配合说话,或后续用测试音频)。模型关键词表当前只有"你好米卡""米卡米卡"两个。

### C. ColorOS 私有数据

便签、待办、录音、录音摘要走固定 Provider(root)。Mika 的 `phonedata` 能力可以扩一个 `oplus` 分支。

### D. 一圈即搜(锦上添花)

hook ContextualSearchManagerService 强制启用 + 把 Google App 伪装成 Samsung S24 Ultra + ro.opa.eligible_device=true。
纯 Google 生态玩法,和"替代小布"主目标无关,放最后。

### E. 通知历史本地库

`NotificationListenerService` 已有。加一个本地库存标题/正文/来源/时间(7 天、1000 条),给模型检索。

## 配置通道

现在 mika-hook 的配置是 Mika 用 root 写进目标 App 私有目录的 `mika-hook.json`(给抓包用)。
system_server 读不到那个路径(SELinux)。**加一条 LSPosed RemotePreferences 通道**:

- Mika App 侧:`XposedServiceHelper.registerListener` 拿到 XposedService,
  `getRemotePreferences("mika_hook").edit().putXxx(...)` 写配置
- system_server 侧:onSystemServerStarting 里 `getRemotePreferences("mika_hook")` 读

这需要主 App 引入 libxposed-service 依赖。目前只有 mika-hook 模块有。

## 三种唤起方案对比(与用户确认过的决策)

用户问过三个方案,这里归档结论和依据。

| 方案 | 形态 | 同类项目 | 结论 |
|---|---|---|---|
| 1 | 小布原界面 + 小布语音 + Mika 当脑,回答塞回小布气泡 | breeno-rikkahub、zafiro | 做过调研,不采用 |
| 2 | Mika 半屏 UI + 小布语音 | 无成熟项目 | 不采用 |
| 3 | Mika 全自研(UI + 语音 + 能力) | Eta/Movo 的最终形态 | **采用,已实现** |

**为什么不选方案1**(虽然技术上可行,真机 hook 点已验证全在):
- 小布气泡是"问答"模型,只有 content/isFinal/streamTTS 这些字段;Mika 是 Agent,回答可能是多轮工具调用、审批卡片、虚拟屏操作、图片——塞不进气泡,等于把 Mika 降级成聊天机器人
- 脆弱性全压在小布上:小布升级(实测 13.3.8)方法名一变就静默失效
- breeno-rikkahub 能工作是因为 RikkaHub 也只是问答;换成 Mika 这种 Agent,能力被砍掉

**为什么不选方案2**:hook 小布 ASR 比 hook 数据层更难(在 native 层 + 厂商协议),而 Mika 已有完整语音系统(LiveAsr/Doubao/Bailian/FunAsr),用小布语音是负收益、故障点翻倍。

**为什么方案3 正确**:
- Eta 自己就是从早期 Xposed 接管小布演进到原生数字助理(见其 WHY_ETA.md),3000★ 项目用时间验证的路线
- 电源键 hook(已验证)+ 自建 UI(AssistantSession 已有)+ 本地 KWS(已实现)三个环节都不依赖"设默认助理生效"
- 保住 Mika 的全部工具能力(11 个 root 工具、抓包、虚拟屏、MCP)

**关于"设默认助理不生效"**:那说的是光在系统设置里选 Mika,长按电源键仍拉小布——因为 ColorOS 电源键不走标准 ASSIST,而是 system_server 里一条固定消息直接拉小布。方案3 的入口是靠 hook 拦那条消息(已真机验证),不靠设置,所以不构成障碍。

关于"复用小布唤醒词":喊小布小布走 native DSP 检测 + 厂商私有协议,只能用它那一个词、ROM 升级即坏。方案3 改用 sherpa-onnx 本地 KWS——自定义词、全本地、跟 ROM 无关(见 replace-breeno.md 的 B2 节)。

## 边界与风险(必须说清)

1. **生态反噬是真的**:豆包手机助手因微信风控下线了操作微信的能力(2025-12),淘宝人机验证、银行要求关屏幕共享。
   跨应用 GUI 操作被识别后会被风控。Mika 的 GUI 操作要留退路、要能随时停。
2. **ColorOS 会升级对抗**:小布版本一变,hook 方法名就变(breeno-rikkahub 明说了这一点)。这是持续维护成本。
3. **权限极大 = 风险极大**:等于把手机控制权交给模型。
4. **服务端校验谁都破不了**:本地怎么改,上游不认照样拒。
5. **小布的大模型接口拿不到**:它是 OPPO 云端私有协议,没有公开 API。能借的是小布的**数据/能力**(记忆、DMP、Provider),
   不是模型。模型用 Mika 自己的 BYOK——这点和 Eta/Movo 一致,它们也没用小布的模型。

## 现在能做的 / 需要设备的

| 事 | 能不能现在做 |
| --- | --- |
| 探测真实 hook 点 | ❌ 设备离线,`tools/probe-coloros.sh` 已就绪 |
| 写 system_server hook 骨架(失败开放、可重定向) | ✅ 可以先写,但类名等探测结果 |
| 助理角色校正 | ✅ 可以先写 |
| 小布记忆桥 | ⚠️ 需要设备确认包名/Provider 签名 |
| 一圈即搜 | ⚠️ 需要设备 |

**建议顺序**:先跑探测脚本 → 拿到真实的 OplusSpeechHandler 位置 → 写 A2 的 hook → 设备上验证长按电源键能起 Mika。
这一步通了,后面才有意义。
