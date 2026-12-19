# 映页 · N3 Duo

把一个 Chrome 标签页或整个 Android 手机屏幕投到坚果 N3。电脑投网页时可以切换到其他窗口继续工作。手机直连投影仪时，电脑可以关机。

**[下载完整安装包](https://github.com/CChCYB/N3-Duo/releases/download/v1.2.1/N3-Duo-1.2.1.zip)**　·　[全部版本](https://github.com/CChCYB/N3-Duo/releases)　·　[使用说明](使用说明.txt)　·　[构建说明](src/构建说明.md)

![映页 Windows 控制页，选择单个标签页、音频与投屏画质](docs/control.png)

## 按设备下载

| 设备 | 安装文件 | 使用条件 |
| --- | --- | --- |
| 坚果 N3 | [N3Receiver.apk](https://github.com/CChCYB/N3-Duo/releases/download/v1.2.1/N3Receiver.apk) | 允许安装 Android APK 的投影仪 |
| 安卓手机 | [N3Phone.apk](https://github.com/CChCYB/N3-Duo/releases/download/v1.2.1/N3Phone.apk) | Android 6 及以上，内部声音采集需要 Android 10 及以上 |
| Windows 电脑 | [N3Cast.exe](https://github.com/CChCYB/N3-Duo/releases/download/v1.2.1/N3Cast.exe) | .NET Framework 4.8 和 Google Chrome |

两份 APK 适用于 ARM 32 位和 64 位设备。请按设备选择对应文件。完整安装包包含三个程序、说明、许可声明和校验值。也可以[单独下载 SHA256.txt](https://github.com/CChCYB/N3-Duo/releases/download/v1.2.1/SHA256.txt)。

## 第一次投屏

1. 让两端连接同一个家庭局域网。通过 U 盘或共享文件夹在投影仪上安装接收端，打开「映页 · N3」。
2. 在发送端核对投影地址，输入投影画面上的 8 位配对码。自动识别失败时手动输入地址。
3. **电脑投网页**　打开 N3Cast，点击「选择标签页并投屏」。选择所需标签页并按需勾选音频。保持该标签页打开即可。
4. **手机投整屏**　打开手机应用，选择「投整屏」，按需打开「共享设备内部声音」，再授权屏幕共享。手机切换到其他应用后，通知和聊天也可能显示在投影上。

用发送端的停止按钮或投影遥控器的返回键结束投屏。每次重新共享手机屏幕都需要系统授权。

## 怎么选模式

| 需求 | 建议 |
| --- | --- |
| 手机滑动和操作跟手 | 先试低延迟 720p 60 帧。支持高刷的手机可以试 120 帧，并观察连续滑动时的采集、编码和解码读数。 |
| 网页文字清楚 | 使用电脑直连。先试 4K 30 帧，再根据网络和解码情况调整。 |
| 看电影或测试运动补偿 | 打开投影仪自带的「坚果投屏」，在发送端选「投视频」。优先发送本地 MP4 原片。 |
| 只有手机出声 | 在手机上点「投影试音」，再用相册里自己拍摄的有声视频对照。若只有个别应用无声，请检查应用内录限制。 |

画质档位表示上限。4K 是 3840 × 2160。屏幕刷新率、内容帧率、录屏帧率和投影解码帧率可能不同。高刷新率和运动补偿由设备、固件与播放模式共同决定。

<details>
<summary>系统播放器与 4K 网页直播</summary>

Windows 使用系统已登记的 N3 设备。若发现多个不同的播放地址，程序会停止自动选择。开始播放前请核对设备名称与地址。手机端可自行查找并选择兼容的坚果设备。

网页通过 HLS 交给系统播放器，会有数秒缓冲。内置 24 秒 4K 对照片用于检查运动补偿。下图使用本机模拟播放器，画面中的地址仅用于测试。

![使用本机测试片源验证 4K 网页直播](docs/system-video.png)

</details>

## 网络和隐私

- 只在可信局域网使用。配对端口为 TCP 49916。手机低延迟直连复用 TLS 连接，电脑直连及手机兼容档使用 WebRTC。
- 系统投视频和扫码安装使用临时局域网 HTTP 链接。请勿转发链接，也无需关闭防火墙或开启 USB 调试。
- 内部声音来自 Android 的播放采集接口。播放应用可以限制采集。受保护的视频也可能显示黑屏。
- Windows 程序未做商业代码签名。两个 Android 安装包使用项目签名。自行构建生成的密钥与发布版不同。

## 开发

[Windows 发送端](src/pc) · [网页控制台](src/web) · [Android 手机端](src/phone) · [投影接收端](src/android) · [共享协议](src/shared) · [测试](src/tests)

按[构建说明](src/构建说明.md)准备工具后，在仓库根目录用 PowerShell 7 运行以下命令。

```powershell
.\src\build.ps1
.\src\tests\mobile-check.ps1
```

映页是独立开发的工具，与坚果品牌无隶属关系。第三方组件及其许可见 [NOTICE.txt](src/NOTICE.txt)。
