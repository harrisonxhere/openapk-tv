import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystore = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

/* 更新索引地址：gradle.properties 里配，留空表示不启用（App 不会发起任何请求）。
   放构建期而不是写死在代码里，是为了换 GitHub / Cloudflare 托管时只改一行配置。 */
val updateIndexUrl = (project.findProperty("openapk.updateIndexUrl") as String?)?.trim().orEmpty()
/* 镜像候选配置地址（mirrors.json）。留空＝功能关闭，Mirror.kt 只用内置硬编码候选表。
   托管在本项目自己域名下（openapk-web 的 /mirrors.json），不走 GitHub —— 这份名单本来
   就是给连不上 GitHub 时用的后备，配置本身不能依赖它要绕过的那条路。 */
val mirrorsUrl = (project.findProperty("openapk.mirrorsUrl") as String?)?.trim().orEmpty()
/* 多语言简介快照：与更新索引分开配置，留空就整体关闭（详情页退回 note/desc） */
val summaryIndexUrl = (project.findProperty("openapk.summaryIndexUrl") as String?)?.trim().orEmpty()
/* 远程目录（catalog.json.gz）。留空 = 关闭，App 只用 APK 内置目录。 */
val catalogIndexUrl = (project.findProperty("openapk.catalogIndexUrl") as String?)?.trim().orEmpty()
/* 目录签名公钥（X.509/SPKI 的 Base64，不带 PEM 头）。**必须和 catalogIndexUrl 同时配**：
   只有地址没有公钥时功能整体关闭 —— 目录走公共反代，没有验签就等于把安装链路交给镜像。 */
val catalogPubKey = (project.findProperty("openapk.catalogPubKey") as String?)?.trim().orEmpty()
/* 分片下载的并发路数：0 = 按体积自动分档。只在实测时用 -Popenapk.lanes=N 强行指定，
   发版必须留 0（各机型能扛的路数不一样，写死会让弱机型反而变慢）。 */
val laneOverride = (project.findProperty("openapk.lanes") as String?)?.trim()?.toIntOrNull() ?: 0

android {
    namespace = "app.openapk"
    compileSdk = 37

    defaultConfig {
        /* 包名 `app.openapk`，2026-12-03 定案（曾于 12-02 短暂试过一次又回退，见 DECISIONS §26/§27）。
           这次不再回退，代价已确认并接受：
           - 已装旧包名（1.0.9 及更早）的设备必须卸载重装一次，偏好 / 缓存 / 已装列表重置；
           - 1.0.8 / 1.0.9 自带跨包名兜底，点「检查更新」下载完会直接拉起系统安装器，
             提示「包名已变，装好后请卸载旧版」；≤1.0.7 没有这段代码，会看到失败原文。
           可以接受的原因：旧名是中途改名留下的，与品牌长期不一致；装机量还小，
           越晚换孤儿越多。**这一版发出去之后，applicationId 永不再动。**
           namespace / Kotlin 源码包已统一为 `app.openapk`；启动组件：
           `am start -n app.openapk/.MainActivity`。 */
        applicationId = "app.openapk"
        minSdk = 24
        targetSdk = 36
        /* 版本号：versionName 按 semver 走，versionCode 每次发版 +1。
           **versionCode 必须 ≥ 21**：12-02 那两版 `app.openapk` 用过 19 / 20，有设备装过，
           从 1 起算会被系统判成降级而装不上。versionCode 只增不减。 */
        versionCode = 41
        versionName = "1.1.20"
        buildConfigField("String", "UPDATE_INDEX_URL", "\"$updateIndexUrl\"")
        buildConfigField("String", "MIRRORS_URL", "\"$mirrorsUrl\"")
        buildConfigField("String", "SUMMARY_INDEX_URL", "\"$summaryIndexUrl\"")
        buildConfigField("String", "CATALOG_INDEX_URL", "\"$catalogIndexUrl\"")
        buildConfigField("String", "CATALOG_PUBKEY", "\"$catalogPubKey\"")
        buildConfigField("int", "LANE_OVERRIDE", "$laneOverride")
        /* 目录里 OpenAPK TV 自己的包名（release 包名）。debug 构建加了 `.debug` 后缀，
           占位不改，客户端仍按它识别「目录末条是自己」并隐藏，见 Data.kt isSelf。 */
        buildConfigField("String", "SELF_CATALOG_PKG", "\"app.openapk\"")
    }

    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore.getProperty("storeFile"))
                storePassword = keystore.getProperty("storePassword")
                keyAlias = keystore.getProperty("keyAlias")
                keyPassword = keystore.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            /* 包名带 .debug，可与正式版同装一台设备、互不覆盖；数据/缓存本来就是分包的。
               版本名带 -debug 方便关于页区分，比较版本时只取数字前缀，不影响自更新判断。 */
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true; aidl = true }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    // Crossfade 在主推位轮播里用；版本走 BOM，别依赖 tv-material 的传递依赖
    implementation("androidx.compose.animation:animation")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    /* Baseline Profile 安装器：把 src/main/baseline-prof.txt 里列出的热点方法在安装时 / 首次启动后预编译（AOT），
       电视盒子 CPU 弱，Compose 首次启动和第一次滚动的 JIT 卡顿能明显减少。
       没有它，baseline-prof.txt 只在 Play 商店安装时生效；侧载 APK（本项目的主要分发方式）必须靠它 */
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    /* 特权安装通道（issue #3）：Shizuku / Dhizuku 的 UserService + AIDL 桥接。
       Dhizuku-API 的 minSdk 是 26，Manifest 里用 tools:overrideLibrary 放行 API24 安装，
       代码里按 SDK_INT 守卫，API24 上只走 Root / Shizuku / 系统安装器。 */
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("io.github.iamr0s:Dhizuku-API:2.5.4")
}
