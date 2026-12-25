# 从安卓蓝牙事件导出 BlueTime 历史片段

此脚本只读查询已授权手机的蓝牙服务、时间和时区。它只能找回手机仍保留的经典蓝牙连接片段。记录会滚动覆盖，文件里的时长不能视作设备自购买以来的累计使用时间，也不能证明佩戴、播放或通话时长。

## 从 USB 读取

在 Windows 上安装 [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools)，将 `adb.exe` 所在目录加入 PATH。只连接一台已授权 USB 调试的手机。在 PowerShell 7 中进入项目根目录，将示例中的设备名换成系统配对列表中的完整名称。

```powershell
& '.\tools\Export-BlueTimeHistory.ps1' -DeviceName 'Technics EAH-AZ80' -OutputPath '.\BlueTime-AZ80-history.json'
```

也可以通过 `-AdbPath` 指定 `adb.exe` 的完整路径。省略 `-OutputPath` 时会在工作目录生成带当前时间的 JSON，已有文件一律保留，重名时请换新文件名。设备名称区分大小写。

看到 `Exported 0 complete session(s)` 表示这次未找到完整片段。耳机仍连接时，本次尚没有结束时间，脚本会跳过这一段。要验证流程，可在正常使用并断开耳机后及时重新导出。若有片段，先核对时间，再把 JSON 复制到手机，使用 BlueTime 的历史导入功能选择文件。避免将同一段时长既作为手动初始值又作为历史文件导入。

## 识别范围和隐私

- 仅处理 `dumpsys bluetooth_manager` 的 `Connection Events` 区段。用配对列表中的完整名称定位耳机，再比对地址及事件名称。事件中的名称允许截短。掩码地址至少需要两个共同可见字节，且在现有配对列表中只能指向一个设备。名称冲突、重复名称、列表不全及地址有歧义时停止。已经删除的设备无法参与消歧，仍需人工核对结果。
- 仅计入连接成功到正常断开或明确连接丢失的完整时间段。跳过 BLE、配对、连接尝试失败、缺少起点或终点的事件。完全重复的事件只算一次。连续多条不同的连接成功记录只从最后一次开始。日志本身丢失的事件无法查证。
- 系统事件没有年份。脚本按手机本地时间推断今年或上一年，仅接受采集前 30 天内的目标记录。30 天是解析保护范围，系统实际保留时间可能短得多。跨时区旅行、手动改时或设备时钟异常可能让推断不准确。时区不匹配、夏令时重叠或不存在的时刻均停止处理。若系统无法识别手机时区，可用 `-TimeZoneId 'China Standard Time'` 指定对应的 Windows 时区，前提是手机使用中国标准时间。
- 原始诊断不会写入文件，也不会上传。导出的 UTF-8 JSON 只含格式版本、蓝牙设备名和每个片段的起止时间戳，单位为 Unix 毫秒。文件不含蓝牙地址，但仍可反映个人作息，请妥善保管。结束后可关闭手机上的 USB 调试。

## 离线运行与测试

如已有 UTF-8 格式的蓝牙诊断文本，可指定 `-InputPath` 和采集当时的手机本地时间 `-CapturedAt`。后者须包含 UTC 偏移。若没有指定 `-TimeZoneId`，离线处理会假定全部时间使用固定偏移，仅适合没有夏令时转换的记录。

以下命令只使用虚构测试数据，输出文件请勿导入实际个人档案。

```powershell
& '.\tools\Export-BlueTimeHistory.ps1' -InputPath '.\tools\tests\fixture.txt' -CapturedAt '2026-01-02T17:00:00+08:00' -TimeZoneId 'Asia/Shanghai' -OutputPath '.\BlueTime-example-only.json'
& '.\tools\tests\Test-History.ps1'
```

预计生成 2 段模拟连接，分别为 40 分钟和 5 分 9.888 秒。可对照 `tests/expected.json`。自动测试不会调用 ADB。
