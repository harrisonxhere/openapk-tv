# 双缺应用的横幅 / 图标候选解析（2026-12-16）

对 `art-gaps-2026-12-16.md` 中 **135 条横幅和图标都缺** 的应用，逐条运行 `android-tv-banner-resolver` 技能。
为避免耗尽 GitHub API 匿名额度，批量脚本 `tools/scan_missing_art.py` 用 shallow partial clone 提供文件树，解析仍直接调用技能的 `resolve()`（Step 1–4）。**未做 Step 5 发布 APK 交叉核验**。

## 结果统计

| 结果 | 数量 | 说明 |
|---|---:|---|
| 找到横幅（Manifest 声明 `android:banner`） | 19 | 其中有 3 张实际接近正方形，见下表 |
| 找到图标（回退到 `android:icon`） | 14 | 其中有 2 张非 1:1 的矩形图标 |
| 未找到（`text_fallback`） | 96 | 无声明 / 资源不存在 / 仅 vector |
| 仓库已删或不可访问（`error`） | 6 | 多为 404 |
| **合计** | **135** | |

## 找到横幅（19）

| id | 名称 | 仓库 | 文件 | 尺寸 / 比例 | Manifest 引用 | 候选 URL |
|---|---|---|---|---|---|---|
| `ad-archer-rustysound` | RustySound | AD-Archer/RustySound | `android/rustysound-audio/src/main/res/drawable-xhdpi/rustysound_tv_icon.png` | 192×192（1.0） ⚠️ | `@drawable/rustysound_tv_banner` | https://raw.githubusercontent.com/AD-Archer/RustySound/HEAD/android/rustysound-audio/src/main/res/drawable-xhdpi/rustysound_tv_icon.png |
| `balamuraleekrishnacm-nexora-tv-launcher` | Nexora TV | BalamuraleekrishnaCM/Nexora-TV-Launcher | `app/src/main/res/drawable-nodpi/nexora_mountain_sunset.png` | 1672×941（1.78） | `@drawable/nexora_mountain_sunset` | https://raw.githubusercontent.com/BalamuraleekrishnaCM/Nexora-TV-Launcher/HEAD/app/src/main/res/drawable-nodpi/nexora_mountain_sunset.png |
| `deniskoleda-cast-arc-volume` | Cast arc volume | DenisKoleda/cast-arc-volume | `src/main/res/drawable-xxhdpi/tv_banner.png` | 480×270（1.78） | `@drawable/tv_banner` | https://raw.githubusercontent.com/DenisKoleda/cast-arc-volume/HEAD/src/main/res/drawable-xxhdpi/tv_banner.png |
| `fahriadison-nanaplay` | NanaPlay | FahriAdison/NanaPlay | `android/app/src/main/res/drawable/opennow_banner.png` | 320×180（1.78） | `@drawable/opennow_banner` | https://raw.githubusercontent.com/FahriAdison/NanaPlay/HEAD/android/app/src/main/res/drawable/opennow_banner.png |
| `husnainahmedrana-pov-rajput-android-tv` | Nabrio | husnainahmedrana/pov-rajput-android-tv | `app/src/main/res/drawable-nodpi/nabrio_banner_art.png` | 640×360（1.78） | `@drawable/pov_banner` | https://raw.githubusercontent.com/husnainahmedrana/pov-rajput-android-tv/HEAD/app/src/main/res/drawable-nodpi/nabrio_banner_art.png |
| `iyashwantsaini-cinejoy-tv` | Cinejoy tv | iyashwantsaini/cinejoy-tv | `app/src/main/res/drawable-nodpi/website_banner.png` | 320×180（1.78） | `@drawable/website_banner` | https://raw.githubusercontent.com/iyashwantsaini/cinejoy-tv/HEAD/app/src/main/res/drawable-nodpi/website_banner.png |
| `jeremykenedy-nibbles-hd` | Nibbles HD | jeremykenedy/nibbles-hd | `res/drawable-nodpi/screensaver_preview.jpg` | 384×216（1.78） | `@drawable/screensaver_preview` | https://raw.githubusercontent.com/jeremykenedy/nibbles-hd/HEAD/res/drawable-nodpi/screensaver_preview.jpg |
| `lampa-app-lampa` | LAMPA | lampa-app/LAMPA | `app/src/main/res/drawable-xxxhdpi/lampa_banner.png` | 640×360（1.78） | `@drawable/lampa_banner` | https://raw.githubusercontent.com/lampa-app/LAMPA/HEAD/app/src/main/res/drawable-xxxhdpi/lampa_banner.png |
| `leonwaar-tvsama` | TvSama | Leonwaar/TvSama | `app/src/main/res/drawable-nodpi/tvsama_witch.png` | 1254×1254（1.0） ⚠️ | `@drawable/tvsama_banner` | https://raw.githubusercontent.com/Leonwaar/TvSama/HEAD/app/src/main/res/drawable-nodpi/tvsama_witch.png |
| `olecphdk-albumframe-tv` | AlbumFrame TV | olecphdk/albumframe-tv | `app/src/main/res/drawable-nodpi/albumframe_banner.png` | 320×180（1.78） | `@drawable/albumframe_banner` | https://raw.githubusercontent.com/olecphdk/albumframe-tv/HEAD/app/src/main/res/drawable-nodpi/albumframe_banner.png |
| `primearijit-vertx` | VertX | primearijit/VertX | `app/src/main/res/mipmap-xxxhdpi/tv_banner.png` | 1536×1024（1.5） | `@mipmap/tv_banner` | https://raw.githubusercontent.com/primearijit/VertX/HEAD/app/src/main/res/mipmap-xxxhdpi/tv_banner.png |
| `sdars-gameguardian-open` | GameGuardian | sdars/GameGuardian-Open | `app/src/main/res/drawable-xhdpi/tv_sw.png` | 320×180（1.78） | `@drawable/tv_sw` | https://raw.githubusercontent.com/sdars/GameGuardian-Open/HEAD/app/src/main/res/drawable-xhdpi/tv_sw.png |
| `sinpor-moontvplus-native-tv` | MoonTVPlus | sinpor/MoonTVPlus-native-tv | `app/src/main/res/drawable-nodpi/moontvplus_banner.png` | 640×360（1.78） | `@drawable/moontvplus_banner` | https://raw.githubusercontent.com/sinpor/MoonTVPlus-native-tv/HEAD/app/src/main/res/drawable-nodpi/moontvplus_banner.png |
| `srkianfardin25-spider-tv-launcher` | Spider Tv Launcher | SrkianFardin25/Spider-Tv-Launcher | `app/src/main/res/drawable-xhdpi/spider_tv_banner.webp` | 320×180（1.78） | `@drawable/spider_tv_banner` | https://raw.githubusercontent.com/SrkianFardin25/Spider-Tv-Launcher/HEAD/app/src/main/res/drawable-xhdpi/spider_tv_banner.webp |
| `suqianqiu-qianqiu-animation` | 千秋动画 | suqianqiu/qianqiu-animation | `res/drawable-nodpi/origami_icon.png` | 512×512（1.0） ⚠️ | `@drawable/banner` | https://raw.githubusercontent.com/suqianqiu/qianqiu-animation/HEAD/res/drawable-nodpi/origami_icon.png |
| `thatsdc-duckytv-androidtv` | DuckyTV | thatsdc/DuckyTV-AndroidTV | `app/src/main/res/mipmap-xhdpi/duck_banner.png` | 320×180（1.78） | `@mipmap/duck_banner` | https://raw.githubusercontent.com/thatsdc/DuckyTV-AndroidTV/HEAD/app/src/main/res/mipmap-xhdpi/duck_banner.png |
| `threethan-lightningbrowser` | LightningBrowser | threethan/LightningBrowser | `App/src/main/res/drawable-mdpi/ic_app_banner.png` | 640×360（1.78） | `@drawable/ic_app_banner` | https://raw.githubusercontent.com/threethan/LightningBrowser/HEAD/App/src/main/res/drawable-mdpi/ic_app_banner.png |
| `vekendian-pivot` | Pivot | vekendian/pivot | `src/res/drawable-xhdpi-v4/tv_sw.png` | 320×180（1.78） | `@drawable/tv_sw` | https://raw.githubusercontent.com/vekendian/pivot/HEAD/src/res/drawable-xhdpi-v4/tv_sw.png |
| `vibecodingantagonist-opah-frigate-tv-app` | Opah frigate | VibeCodingAntagonist/opah-frigate-tv-app | `app/src/main/res/drawable-nodpi/opah_banner.png` | 640×360（1.78） | `@drawable/opah_banner` | https://raw.githubusercontent.com/VibeCodingAntagonist/opah-frigate-tv-app/HEAD/app/src/main/res/drawable-nodpi/opah_banner.png |

## 找到图标（14）

| id | 名称 | 仓库 | 文件 | 尺寸 / 比例 | Manifest 引用 | 候选 URL |
|---|---|---|---|---|---|---|
| `dani3l3-com-nexuscast-freakbeats` | Com.nexuscast.freakbeats | dani3l3/com.nexuscast.freakbeats | `app/src/main/res/drawable/logo_freakbeats.png` | 512×512（1.0） | `@drawable/logo_freakbeats` | https://raw.githubusercontent.com/dani3l3/com.nexuscast.freakbeats/HEAD/app/src/main/res/drawable/logo_freakbeats.png |
| `dani3l3-org-radiorave` | Org.radiorave | dani3l3/org.radiorave | `app/src/main/res/drawable/logo_radiorave.png` | 1080×1080（1.0） | `@drawable/logo_radiorave` | https://raw.githubusercontent.com/dani3l3/org.radiorave/HEAD/app/src/main/res/drawable/logo_radiorave.png |
| `julianmcancelo-michitv-app` | MichiTV | julianmcancelo/michitv-app | `kino-tv-app/app/src/main/res/drawable/logo_michitv.jpg` | 1024×1024（1.0） | `@drawable/logo_michitv` | https://raw.githubusercontent.com/julianmcancelo/michitv-app/HEAD/kino-tv-app/app/src/main/res/drawable/logo_michitv.jpg |
| `kalashnikovprojects-universalfoodmenu` | UniversalFoodMenu | KalashnikovProjects/UniversalFoodMenu | `Controller/app/src/main/res/mipmap-xxxhdpi/ufm_icon.webp` | 192×192（1.0） | `@mipmap/ufm_icon` | https://raw.githubusercontent.com/KalashnikovProjects/UniversalFoodMenu/HEAD/Controller/app/src/main/res/mipmap-xxxhdpi/ufm_icon.webp |
| `kurocon-projectivy-booru-wallpaper-provider` | Projectivy booru wallpaper provider | Kurocon/projectivy-booru-wallpaper-provider | `booru/src/main/res/drawable/danbooru_logo_500.png` | 500×500（1.0） | `@drawable/danbooru_logo_500` | https://raw.githubusercontent.com/Kurocon/projectivy-booru-wallpaper-provider/HEAD/booru/src/main/res/drawable/danbooru_logo_500.png |
| `luzardothomas-jpuv` | JPUV | luzardothomas/JPUV | `app/src/main/res/mipmap-xxxhdpi/ic_logo.webp` | 192×192（1.0） | `@mipmap/ic_logo` | https://raw.githubusercontent.com/luzardothomas/JPUV/HEAD/app/src/main/res/mipmap-xxxhdpi/ic_logo.webp |
| `marvinhc54654g-airplay` | Morning Air | marvinHC54654g/Airplay | `app/src/main/res/drawable/app_icon.jpg` | 768×1024（0.75） ⚠️ 矩形图标 | `@drawable/app_icon` | https://raw.githubusercontent.com/marvinHC54654g/Airplay/HEAD/app/src/main/res/drawable/app_icon.jpg |
| `nathanboustead85-bit-dreamstream` | DreamStream Ultra | nathanboustead85-bit/Dreamstream | `app/src/main/res/drawable-nodpi/dreamstream_icon.png` | 1254×1254（1.0） | `@drawable/dreamstream_icon` | https://raw.githubusercontent.com/nathanboustead85-bit/Dreamstream/HEAD/app/src/main/res/drawable-nodpi/dreamstream_icon.png |
| `nemerpus-magictupper` | magicTupper | nemerpus/magicTupper | `android-client/app/src/main/res/drawable/magictupper_logo.jpg` | 256×256（1.0） | `@drawable/magictupper_logo` | https://raw.githubusercontent.com/nemerpus/magicTupper/HEAD/android-client/app/src/main/res/drawable/magictupper_logo.jpg |
| `sandraahlgrimm-minecraft-lernwelt` | Minecraft lernwelt | SandraAhlgrimm/minecraft-lernwelt | `android/res/mipmap-hdpi/ic_launcher.png` | 96×96（1.0） | `@mipmap/ic_launcher` | https://raw.githubusercontent.com/SandraAhlgrimm/minecraft-lernwelt/HEAD/android/res/mipmap-hdpi/ic_launcher.png |
| `seangritthy-vdomov-android-app` | vdomov | seangritthy/vdomov-android-app | `res/drawable/app_icon.jpg` | 1024×1024（1.0） | `@drawable/app_icon` | https://raw.githubusercontent.com/seangritthy/vdomov-android-app/HEAD/res/drawable/app_icon.jpg |
| `vinod-rajput-vg-my-india-tv` | My India TV | vinod-rajput-vg/My-India-TV | `app/src/main/res/drawable-nodpi/my_india_tv_logo.png` | 1280×720（1.78） ⚠️ 矩形图标 | `@drawable/my_india_tv_logo` | https://raw.githubusercontent.com/vinod-rajput-vg/My-India-TV/HEAD/app/src/main/res/drawable-nodpi/my_india_tv_logo.png |
| `vitali2y-smartertv` | Smartertv | vitali2y/smartertv | `server/assets/smartertv_128.png` | 128×128（1.0） | `@drawable/ic_launcher` | https://raw.githubusercontent.com/vitali2y/smartertv/HEAD/server/assets/smartertv_128.png |
| `yonsm-televe` | Televe | Yonsm/Televe | `app/src/main/res/mipmap-xxxhdpi/ic_launcher_tv.png` | 192×192（1.0） | `@mipmap/ic_launcher_tv` | https://raw.githubusercontent.com/Yonsm/Televe/HEAD/app/src/main/res/mipmap-xxxhdpi/ic_launcher_tv.png |

> `vitali2y-smartertv` 的 Manifest 指向的 `ic_launcher.png` 实际是文本内容 `../../../assets/smartertv_128.png`，表中已换成真实目标路径。

## 仓库已删 / 无法访问（6）

| id | 仓库 | 原因 |
|---|---|---|
| `graf-git-hub-pok-mon-klon` | Graf-Git-Hub/Pok-mon_Klon | remote: Repository not found. fatal: repository 'https://github.com/Graf-Git-Hub/Pok-mon_Klon.git/' not found |
| `halebtv-haleb-tv` | HALEBTV/haleb-tv | remote: Repository not found. fatal: repository 'https://github.com/HALEBTV/haleb-tv.git/' not found |
| `koude-aurora` | koude/Aurora | remote: Repository not found. fatal: repository 'https://github.com/koude/Aurora.git/' not found |
| `poli0981-jsonprism` | poli0981/jsonPrism | remote: Repository not found. fatal: repository 'https://github.com/poli0981/jsonPrism.git/' not found |
| `reinansantos9090-debug-reianix` | reinansantos9090-debug/ReiAnix | remote: Repository not found. fatal: repository 'https://github.com/reinansantos9090-debug/ReiAnix.git/' not found |
| `theyh8camps-ravine` | TheyH8CaMpS/ravine | remote: Repository not found. fatal: repository 'https://github.com/TheyH8CaMpS/ravine.git/' not found |

## 未找到的原因分布（96）

| 数量 | 原因 |
|---:|---|
| 25 | Manifest 未声明 android:banner；Manifest 未声明可用 android:icon |
| 13 | AndroidManifest 文件无法读取 |
| 5 | Manifest 未声明 android:banner；android:icon 引用的资源 @mipmap/ic_launcher 未找到 |
| 3 | android:banner 引用的资源 @drawable/banner 在仓库中未找到有效位图；android:icon 引用的资源 @drawable/ic_launcher 未找到 |
| 3 | 仓库内未找到 AndroidManifest*.xml |
| 3 | android:banner 与 android:icon 指向同一资源（@mipmap/ic_launcher），属于方形图标占位，非横向 banner；android:icon 引用的资源 @mipmap/ic_launcher 未找到 |
| 3 | Manifest 未声明 android:banner；android:icon 引用（@android:drawable/sym_def_app_icon）无法解析 |
| 3 | android:banner 的占位符/字符串引用（@android:drawable/sym_def_app_icon）无法解析为有效资源；android:icon 引用（@android:drawable/sym_def_app_icon）无法解析 |
| 2 | android:banner 引用的资源 @drawable/banner 在仓库中未找到有效位图；android:icon 引用的资源 @mipmap/ic_launcher 未找到 |
| 2 | android:banner 引用的资源 @drawable/banner 在仓库中未找到有效位图；android:icon 引用的资源 @drawable/icon 未找到 |
| 1 | android:banner 引用的资源 @drawable/app_banner 在仓库中未找到有效位图；android:icon 引用的资源 @mipmap/app_icon_new 未找到 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/banner_hap.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_hap_plugin.xml），无位图 |
| 1 | android:banner 仅指向纯 vector XML（launcher/res/drawable/zp_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（launcher/res/drawable/zp_icon.xml），无位图 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/flick_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/flick_foreground.xml），无位图 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/tv2000_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_tv2000.xml），无位图 |
| 1 | android:banner 与 android:icon 指向同一资源（@drawable/app_banner），属于方形图标占位，非横向 banner；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/app_banner.xml），无位图 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/ic_relay_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_relay.xml），无位图 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/ic_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_disc.xml），无位图 |
| 1 | Manifest 未声明 android:banner；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_light_launcher.xml），无位图 |
| 1 | android:banner 的占位符/字符串引用（@android:drawable/ic_menu_camera）无法解析为有效资源；android:icon 引用（@android:drawable/ic_menu_camera）无法解析 |
| 1 | android:banner 引用的资源 @drawable/banner 在仓库中未找到有效位图；android:icon 引用的资源 @mipmap/icon 未找到 |
| 1 | android:banner 引用的资源 @drawable/banner 在仓库中未找到有效位图；android:icon 引用的资源 @mipmap/appicon 未找到 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/auriqo_tv_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/auriqo_logo_mark.xml），无位图 |
| 1 | Manifest 未声明 android:banner；android:icon 引用（@android:drawable/ic_menu_revert）无法解析 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/banner_tubetv.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_tubetv.xml），无位图 |
| 1 | Manifest 未声明 android:banner；android:icon 引用（@android:drawable/ic_dialog_dialer）无法解析 |
| 1 | android:banner 与 android:icon 指向同一资源（@drawable/ic_app_icon），属于方形图标占位，非横向 banner；android:icon 引用的资源 @drawable/ic_app_icon 未找到 |
| 1 | android:banner 仅指向纯 vector XML（composeApp/src/androidMain/res/drawable/mail_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（composeApp/src/androidMain/res/drawable/mail_icon.xml），无位图 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/banner_store.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_store.xml），无位图 |
| 1 | android:banner 与 android:icon 指向同一资源（@drawable/ic_banner），属于方形图标占位，非横向 banner；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_banner.xml），无位图 |
| 1 | android:banner 与 android:icon 指向同一资源（@drawable/icon），属于方形图标占位，非横向 banner；android:icon 引用的资源 @drawable/icon 未找到 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/tellyo_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/tellyo_app_icon.xml），无位图 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/qtv_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/qtv_mark.xml），无位图 |
| 1 | Manifest 未声明 android:banner；android:icon 引用的资源 @drawable/ic_launcher 未找到 |
| 1 | android:banner 的占位符/字符串引用（@android:drawable/ic_btn_speak_now）无法解析为有效资源；android:icon 引用（@android:drawable/ic_btn_speak_now）无法解析 |
| 1 | Manifest 未声明 android:banner；android:icon 引用（@android:drawable/ic_menu_manage）无法解析 |
| 1 | android:banner 与 android:icon 指向同一资源（@drawable/ic_avr），属于方形图标占位，非横向 banner；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_avr.xml），无位图 |
| 1 | android:banner 与 android:icon 指向同一资源（@drawable/ic_launcher_foreground），属于方形图标占位，非横向 banner；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_launcher_foreground.xml），无位图 |
| 1 | android:banner 引用的资源 @drawable/app_banner 在仓库中未找到有效位图；android:icon 引用的资源 @drawable/app_icon 未找到 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/cast_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/cast_icon.xml），无位图 |
| 1 | android:banner 引用的资源 @drawable/xstage_portal_banner 在仓库中未找到有效位图；android:icon 引用的资源 @drawable/ic_portal 未找到 |
| 1 | Manifest 未声明 android:banner；android:icon 引用（@android:drawable/ic_lock_silent_mode_off）无法解析 |
| 1 | android:banner 仅指向纯 vector XML（app/res/drawable/banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/res/drawable/ic_voice.xml），无位图 |
| 1 | android:banner 仅指向纯 vector XML（app/src/main/res/drawable/ic_tv_banner.xml），仓库无对应位图；android:icon 仅指向纯 vector XML（app/src/main/res/drawable/ic_yt_logo.xml），无位图 |

## 明细文件

`data/art-candidates-2026-12-16.tsv` 共 135 行，含全部 135 条的状态、Manifest、资源引用、尺寸、候选 URL 与降级原因。
