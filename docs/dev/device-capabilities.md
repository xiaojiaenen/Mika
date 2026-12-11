# ColorOS 17 设备能力接入清单

realme RMX6699 / ColorOS 17 / Android 17 (SDK 37),KernelSU root + Vector (LSPosed v2.2) 实测排查。
这份是**软件/系统层**的能力清单;硬件层(NPU/传感器/相机等)见 tools/probe-device.sh,设备恢复后跑。

排查方式:571 个系统服务(113 厂商)、700+ ContentProvider、230 个厂商 App,只读实测。

## 一、Mika 自己的权限状态(已打通)

| 通道 | 组件 | 状态 |
|---|---|---|
| 读屏 | `com.wangzan101.mika/.a11y.MikaAccessibilityService` | ✅ 已绑定 |
| 通知 | `com.wangzan101.mika/.proactive.NoticeListenerService` | ✅ uid 已批准 |
| 使用统计 | GET_USAGE_STATS | ✅ allow |

开法已固化为 root_grant_self 工具(先清再写触发重绑、`pm enable` 组件后再授权)。

## 二、可直读的厂商 ContentProvider(无权限拦截)

```
com.oplus.sceneservice.provider.memory_share         # AI 简报接口,数据面窄
com.oplus.sceneservice.health.provider.healthDataProvider
com.oplus.aimemory.provider.DataShareProvider        # 小布记忆(需 hook 桥,见下)
com.oplus.aiunit.authority.open                      # 端侧 AI 单元
com.coloros.colordirectservice.provider.TextIntentActionProviderImpl  # 识屏文字
com.oplus.gleanerservice.scenemonitor
com.oplus.metis.context.provider                     # 上下文感知
com.oplus.deepthinker.provider.NotificationRegistrationProvider
```

需权限的:`com.oplus.healthservice.stepprovider`(ACTIVITY_RECOGNITION)、`com.oplus.dmp.search`(签名/参数)。

## 三、明文数据库(root 直接读,无需解密)

```
/data/data/com.coloros.note/databases/nearme_note.db        # 便签/待办,17 表
/data/data/com.coloros.calendar/databases/calendar.db       # 日历 Events
/data/data/com.coloros.calendar/databases/ai_transform_event.db  # AI 自然语言建日程
/data/data/com.coloros.soundrecorder/databases/recorder.db  # 录音
```

## 四、加密数据库(必须 hook)

```
/data/user_de/0/com.oplus.aimemory/databases/ai_memory  # 13.4MB + 1.4MB WAL
```

加密引擎 libpvmSql.so,DEK 用 Keystore 包裹存在 TEE,**离线不可解**。
唯一路径:在 aimemory 进程内借宿主已初始化的 Room 连接查询 —— 已在 mika-hook 实现(见 replace-breeno.md)。

注:root 直读实测失败(主库头非 SQLite format 3),memory_share provider 是轻量替代、
query_memory_switch 返回 `{result=true}` 但 query_memory_for_ai_brief 无数据。

## 五、端侧 AI 能力(可复用,省自研)

| App | 版本 | 接口 | 价值 |
|---|---|---|---|
| com.oplus.aiunit | 17.0.36 | `oplus.intent.action.AIUNIT_SERVICE` | OCR/翻译/摘要/图像理解,离线 |
| com.oplus.dmp | 17.18.30 | `com.oplus.dmp.action.AI_ASK_*` | 全局搜索+AI 问答 |
| com.oplus.aiwriter | 17.0.61 | PROCESS_TEXT | 任意文本框润色 |
| com.oplus.aicall | 17.7.15 | `com.oplus.ai_call.*` | 通话纪要/自动回复 |
| com.oplus.deepthinker | 17.0.40 | provider/hook | 用户画像(已是系统唯一通知监听者) |
| com.oplus.metis | — | context provider | 停车/通勤/打车场景 |

AI 模型/插件目录:`/data/oplus/aiunit/`(root 可读),Binder 网关 gaiad (IOplusGaia)。

## 六、系统入口(官方给第三方的口子,比 hook 稳)

```
com.oplus.assistantscreen.ACTION_EXTERNAL_SUBSCRIPTION       # 入驻负一屏
com.oplus.seedling.action.SEEDLING_CARD / SEEDLING_SERVICE   # 灵动岛/流体云卡片
oplus.intent.action.EDGEPANEL                                # 智能侧边栏
oplus.intent.action.GLOBAL_TRANSLATION                       # 全局翻译
oplus.intent.action.INFO_COLLECTION                          # 识屏取词
oplus.intent.action.SCREENSHOT_SETTINGS / COMMAND_RECORDER_SERVICE  # 截图/录屏
```

## 七、厂商 Binder 服务(需 root + Binder 反射)

```
aiwidget     IAIWidgetManagerService      AI 卡片渲染
gaiad        IOplusGaia                   端侧 AI 网关
obrain       IOplusObrain                 行为/上下文大脑
color_screenshot  IOplusScreenshotManager  系统截图(长截图/区域)
oplus_media_control  IOplusMediaControlManager  跨 App 媒体控制
oplus_sensor_service IOplusSensorService   厂商传感器
usage        IOplusUsageService           使用统计(比 AOSP 全)
oplus_tile   IOplusTileManagerService     快捷开关磁贴
```

## 八、通知历史

dumpsys notification | grep mArchive → 系统保留 12 条历史通知。
NotificationListener 的 getActiveNotifications 之外还能走 archive。

## 九、风险面(会检测 root/hook)

```
anti_root_dialog  IAntiRootDialog         检测到 root 弹窗
riskdetect        IRiskDetect (HAL)       风控
com.coloros.securityguard
age_group_recognition provider
```

深度接入时注意别碰金融类 App 的风控链路。

## 十、待补:硬件层

设备离线,以下未实测。设备恢复后跑 tools/probe-device.sh:

- CPU 拓扑/调频、GPU(OpenGL/Vulkan)、NPU/DSP(QNN/Hexagon/APU)
- 传感器全清单(46 硬件/48 运行)、相机能力、音频(多路录音/低延迟)
- 虚拟显示数量、网络(WiFi6/7/BLE/NFC/5G/双卡)
- 生物识别/TEE/StrongBox、厂商 HAL、性能模式、存储加密、调试接口
