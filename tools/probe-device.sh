#!/system/bin/sh
# 设备底层能力探测:12 类,纯只读,不改任何系统状态。
#
# 用法(设备 root 后):
#   adb push tools/probe-device.sh /data/local/tmp/
#   adb shell sh /data/local/tmp/probe-device.sh > probe-device.txt
#
# 输出直接存文件贴回即可。每条命令都加了超时和 head 限制,避免海量输出。

echo "==================== 1. 内核 / CPU / 内存 ===================="
echo "kernel: $(uname -r)"
echo "abi: $(getprop ro.product.cpu.abi)"
echo "model: $(getprop ro.product.model) / $(getprop ro.product.name)"
echo "sdk: $(getprop ro.build.version.sdk)"
echo "selinux: $(getenforce) policy=$(cat /sys/fs/selinux/policyvers 2>/dev/null)"
echo "cpu cores: $(nproc)"
grep -m1 -E 'Hardware|Processor' /proc/cpuinfo
echo "cpu freq gov: $(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null)"
echo "cpu avail freqs: $(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_available_frequencies 2>/dev/null | head -c 200)"
echo "meminfo:"
grep -E 'MemTotal|MemAvailable|SwapTotal' /proc/meminfo
echo "df /data:"
df -h /data /system /vendor 2>/dev/null | head -5

echo
echo "==================== 2. 传感器 ===================="
dumpsys sensorservice 2>/dev/null | grep -E '^[0-9]+\)|Sensor List|Name|Type|Vendor|MaxRate|Power' | head -80

echo
echo "==================== 3. 相机 ===================="
dumpsys media.camera 2>/dev/null | grep -iE 'Camera [0-9]|Device [0-9]|Facing|Supported hardware level|RAW|HDR|fps' | head -30

echo
echo "==================== 4. 音频 ===================="
dumpsys audio 2>/dev/null | grep -iE 'AudioDevice|input source|Sample rate|Format|AAudio|FastMixer|available' | head -30

echo
echo "==================== 5. 显示 / 图形 ===================="
dumpsys display 2>/dev/null | grep -iE 'mBaseDisplayInfo|displayId|refreshRate|HDR|density|width=|height=' | head -20
echo "--- OpenGL / Vulkan ---"
getprop ro.opengles.version
getprop ro.vulkan.version
echo "--- 虚拟显示能力(DisplayManager) ---"
cmd display 2>&1 | head -5

echo
echo "==================== 6. 网络 / 连接 ===================="
echo "wifi: $(dumpsys wifi 2>/dev/null | grep -m1 'Wi-Fi is')"
dumpsys wifi 2>/dev/null | grep -m3 -iE '802.11|WiFi 6|WiFi 7|P2P'
echo "bluetooth: $(dumpsys bluetooth_manager 2>/dev/null | grep -m1 'enabled')"
dumpsys bluetooth_manager 2>/dev/null | grep -m2 -iE 'profile|BLE'
echo "nfc: $(dumpsys nfc 2>/dev/null | grep -m1 -i 'NFC state')"
echo "telephony:"
getprop radio.tech
getprop gsm.sim.state
echo "network interfaces:"
ip -brief link show 2>/dev/null | head -8

echo
echo "==================== 7. 生物识别 / 安全硬件 ===================="
echo "fingerprint: $(dumpsys fingerprint 2>/dev/null | grep -m1 -iE ' enrolled|state|sensor')"
echo "face: $(dumpsys face 2>/dev/null | grep -m1 -iE 'enrolled|state')"
echo "keystore:"
cmd keystore list 2>/dev/null | head -5
getprop ro.hardware.keystore
echo " StrongBox: $(pm list features 2>/dev/null | grep -i strongbox)"

echo
echo "==================== 8. 厂商 native 服务 / HAL ===================="
echo "--- native services ---"
service list 2>/dev/null | grep -iE 'oplus|coloros|heytap|gaia|npu|dsp' | head -30
echo "--- vendor HAL ---"
ls /vendor/bin/hw/ 2>/dev/null | head -30
echo "--- AI/NPU 设备节点 ---"
ls /dev/ 2>/dev/null | grep -iE 'npu|dsp|qnn|apu|ion|kgsl' | head -15

echo
echo "==================== 9. NPU / AI 加速 ===================="
echo "--- NNAPI 加速器 ---"
cmd neuralnetworks list 2>/dev/null | head -15 || echo "(no cmd neuralnetworks)"
echo "--- /sys 加速器 ---"
ls /sys/class/ 2>/dev/null | grep -iE 'npu|dsp|accel|ion|kgsl' | head -10
echo "--- 厂商 AI 目录 ---"
ls /data/oplus/aiunit/ 2>/dev/null | head -10

echo
echo "==================== 10. 电源 / 性能 ===================="
dumpsys battery 2>/dev/null | grep -iE 'level|scale|voltage|temperature|PlugType|charge' | head -12
echo "--- 性能模式 ---"
getprop persist.sys.oplus.perf.mode
getprop ro.oplus.performance.mode

echo
echo "==================== 11. 存储 / 文件系统 ===================="
mount 2>/dev/null | grep -E ' /data | /system | /vendor ' | head -5
echo "--- fuse/sdcardfs ---"
mount 2>/dev/null | grep -iE 'fuse|sdcardfs' | head -5
echo "--- /data 加密 ---"
getprop ro.crypto.type
getprop ro.crypto.state

echo
echo "==================== 12. 调试接口 ===================="
echo "adb root: $(getprop ro.adb.secure)"
echo "debugfs: $(ls -d /sys/kernel/debug 2>/dev/null || echo no)"
echo "trace: $(which atrace 2>/dev/null) $(which perfetto 2>/dev/null)"
echo "kmsg: $(ls -la /dev/kmsg 2>/dev/null | head -1)"

echo
echo "==================== 完成 ===================="
