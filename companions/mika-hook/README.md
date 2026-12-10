# Mika Hook

Mika 的 LSPosed 模块。**它不抓包**——引流、解密、记录、改包都在 Mika 里(`root_capture_*`)。
它只做两件从外面做不到的事:

| 能力 | 为什么必须进进程 |
|---|---|
| 让 App 接受 Mika 的证书 | 证书固定的 App 不走系统信任库,把证书塞进去也没用 |
| 记应用层加解密明文 | Mika 从外面只看得见 TLS,看不见 App 自己那层 `Cipher`/`Mac` |

## 为什么需要它

Mika 抓 HTTPS 的常规做法是:iptables 把目标 App 的流量引到本地 MITM 代理,现签一张证书,
再把根证书 `bind mount` 进那个 App 的信任库。这对大多数 App 有效。

但**做了证书固定(SSL Pinning)的 App 不吃这一套**:它把服务器证书的指纹硬编码在代码里,
不走系统信任库,所以塞什么证书都没用。微信、支付宝、银行、淘宝都是这样。

这类 App 只有一条路:**在它进程里把校验接管掉**。这就是这个模块。

## 装法

1. 手机已 root,装了 LSPosed(KernelSU / Magisk / APatch 之上)
2. 装这个模块的 APK
3. LSPosed 管理器里**启用模块**
4. **勾选要抓的那个 App**(不勾的进程模块完全不碰)
5. 重启那个 App

装好后在 Mika 里说「抓 com.xxx 的接口」,Mika 会把配置推到目标 App,模块读到就接管。

## 配置怎么来

Mika 用 root 把一份 JSON 写进目标 App 的私有目录:

```
/data/user/0/<包名>/files/mika-hook.json
```

```json
{
  "trust": true,
  "logCrypto": true,
  "caPem": "-----BEGIN CERTIFICATE-----\n…",
  "session": "cap1"
}
```

模块每次用前重读这个文件。**文件不在或读不了,模块什么都不做**——所以 Mika 不在、
Mika 没在抓包、或者文件被删了,目标 App 都跟没装模块一样。

为什么不走框架的 `RemotePreferences`:那个通道是「模块读、框架供」,普通 App 写不进去。
Mika 有 root,直接写文件最简单。

## 两项能力分别做什么

### 信任 Mika 的证书

三层都接管,因为不确定 App 用的是哪一道关:

1. `SSLContext.init` 收到的 `TrustManager` 换成全放行的(系统默认校验走这条)
2. `TrustManagerImpl.checkTrustedRecursive` 直接返回空列表(自己 new 了 TrustManager 的 App)
3. `okhttp3.CertificatePinner.check` 空实现(**证书固定**,换 TrustManager 拦不住它)

只在 Mika 配了证书时接管。Mika 停抓包 → 配置变成不信任 → 校验恢复原样。

### 记应用层明文

hook 这些方法的入参和返回值:

| 类 | 方法 |
|---|---|
| `javax.crypto.Cipher` | `doFinal` `update` `init` |
| `javax.crypto.Mac` | `doFinal` `update` |
| `java.security.MessageDigest` | `digest` `update` |
| `java.security.Signature` | `sign` `verify` `update` |
| `android.util.Base64` | `encode` `decode` |

记录格式一行一条,前缀 `MikaHook`:

```
Cipher.doFinal IN[hex:0003a1b2] OUT[hex:8f2c…]
```

`byte[]` 一律转 hex——直接 `toString` 得到的是 `[B@7f8a9c`,看不出内容也没法比较。

## 边界

**做不到**:

- native(`.so`)里的加密:Mika 和这个模块都碰不到,要用 frida
- 服务端校验:本地改成什么样,上游不认照样拒
- TEE / 硬件密钥:拿不到就没法伪造
- 没在 LSPosed 里勾选的 App:模块完全不碰

**能但不能全自动**:

- 目标 App 改了配置要**重启一次**才生效(模块在进程启动时读配置)

## 和 DSHxpandh 的关系

那个项目([hehe15855/DSHGoXpandh](https://github.com/hehe15855/DSHGoXpandh))做的是同一类事,
而且更全(六种模式、配方、网页注入、隐身)。这个模块只挑了 Mika 真正需要的两件事,不做通用的 hook 框架。

需要更细的 hook(改方法返回值、注入 JS、调内部方法)时,装它,不冲突。

## 构建

```sh
./gradlew :modules:mika-hook:assembleDebug
# 产物:modules/mika-hook/build/outputs/apk/debug/mika-hook-debug.apk
```

需要 JDK 17 和 Android SDK(和主工程一样)。
