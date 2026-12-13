# 露娜唱片 · LunaGlass

为 Android TV 打造的私有音乐库播放器。用 FLAC 无损音质听收藏的专辑，在 4K 大屏上看高清封面和逐行同步的歌词。

[下载正式版 APK](https://music.enlibb.cn/download/LunaGlass.apk) · [GitHub 发行版](https://github.com/tomcat2027/LunaGlass/releases) · [Gitee 发行版](https://gitee.com/tomcat2027/lunaglass/releases) · [问题反馈](https://github.com/tomcat2027/LunaGlass/issues)

![露娜唱片播放界面，黑胶唱片与同步歌词](docs/screenshots/tv-now-playing.png)

- **接入私有曲库**　播放本地音乐，或通过 SMB、WebDAV、Subsonic 连接 NAS。手机扫码就能搜歌、点播、调整队列。
- **联动 [HomeTV](https://github.com/tomcat2027/HomeTV)**　音乐响起，桌面自动浮现音乐胶囊。回到桌面也能看封面、用遥控器暂停、继续或切歌。

支持 Android 8.0 及以上。匿名使用统计默认开启，可在「设置 → 手机遥控与关于」关闭。

使用 JDK 17 和 Android SDK 35，运行 `./gradlew :app:assembleDebug` 即可构建。

[Apache-2.0](LICENSE) · [第三方声明](NOTICE)
