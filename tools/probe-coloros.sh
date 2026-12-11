#!/system/bin/sh
# 探测 ColorOS / realme UI 上「电源键唤起小布」这条链路的真实 hook 点。
#
# 为什么需要探测:Movo/Eta 文档里的 PhoneWindowManagerExtImpl$OplusSpeechHandler 和 what==0x3F3
# 是某个具体 ColorOS 版本验证过的。换 ROM 版本,类名、方法名、消息号都可能变。照抄会静默失效。
#
# 用法(需要 root):
#   adb push tools/probe-coloros.sh /data/local/tmp/ && adb shell su -c 'sh /data/local/tmp/probe-coloros.sh'
#
# 输出四段:ROM 标识 / 电源键处理器 / 小布助手包 / 当前默认助理设置。把结果贴回来据此定 hook 点。

echo "===== 1. ROM 与系统标识 ====="
getprop ro.build.version.oplusrom
getprop ro.build.version.oplusrom.display
getprop ro.build.version.release
getprop ro.product.model
getprop ro.product.brand
echo "sdk: $(getprop ro.build.version.sdk)"

echo
echo "===== 2. 电源键处理器(system_server 里的 OplusSpeechHandler)====="
# 电源键分发给小布的那条消息,在 system_server 的 framework 里。
# ColorOS 通常把类塞在 /system/framework/ 或 /system_ext/framework/ 的 jar/oat 里。
found=0
for base in /system/framework /system_ext/framework /system/framework/oat/arm64 /system_ext/framework/oat/arm64; do
  [ -d "$base" ] || continue
  # 直接在二进制里搜类名关键字,比 dexdump/oatdump 快、对 odex 也有效
  hits=$(grep -rl "OplusSpeechHandler\|OplusSpeech\|SpeechAssistHandler" "$base" 2>/dev/null | head -5)
  if [ -n "$hits" ]; then
    echo "命中位置:"
    echo "$hits"
    found=1
  fi
done
[ "$found" = "0" ] && echo "(framework 里没直接搜到,可能类名变了,下一步扫全部 system 分区)"

if [ "$found" = "0" ]; then
  echo "全盘搜 OplusSpeechHandler(可能较慢)..."
  grep -rl "OplusSpeechHandler" /system /system_ext /product /my_product 2>/dev/null | head -8
fi

echo
echo "===== 2b. 电源键相关系统属性 / 设置 ====="
settings list secure 2>/dev/null | grep -iE "assist|voice|speech|breeno" | head -10
settings list global 2>/dev/null | grep -iE "assist|voice|speech|breeno" | head -10

echo
echo "===== 3. 小布助手包(电源键真的拉起的那个)====="
for pkg in com.heytap.speechassist com.coloros.speechassist com.oplus.speechassist; do
  p=$(pm path "$pkg" 2>/dev/null)
  if [ -n "$p" ]; then
    echo "$pkg -> $p"
    d=$(pm dump "$pkg" 2>/dev/null | grep -m1 versionName)
    echo "  $d"
  fi
done
echo "--- 谁处理 ACTIVATE_SPEECH_ASSIST ---"
pm query-activities -a heytap.intent.action.ACTIVATE_SPEECH_ASSIST 2>/dev/null | grep -E "packageName|name=" | head -8
pm query-activities -a com.oplus.intent.action.ACTIVATE_SPEECH_ASSIST 2>/dev/null | grep -E "packageName|name=" | head -8

echo
echo "===== 4. 当前默认助理设置(设了也不生效的元凶)====="
echo "assistant(secure): $(settings get secure assistant)"
echo "voice_interaction_service(secure): $(settings get secure voice_interaction_service)"
echo "--- 系统里谁是默认数字助理(dumpsys)---"
dumpsys voiceinteraction 2>/dev/null | grep -iE "current|service|component" | head -8

echo
echo "===== 5. 小布记忆(com.oplus.aimemory)====="
pm path com.oplus.aimemory 2>/dev/null || echo "(没有小布记忆包)"
# 记忆库位置
for f in /data/data/com.oplus.aimemory/databases/*.db /data/user_de/0/com.oplus.aimemory/databases/*.db; do
  [ -e "$f" ] && ls -la "$f" 2>/dev/null
done

echo
echo "===== 6. LSPosed 作用域确认 ====="
ls /data/adb/modules/ 2>/dev/null | grep -iE "lsposed|zygisk" | head
ps -A 2>/dev/null | grep -iE "lspd|system_server" | head -3

echo
echo "===== 探测完成,把以上输出完整贴回 ====="
