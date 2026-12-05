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
val updateIndexUrl = (project.findProperty("tvhub.updateIndexUrl") as String?)?.trim().orEmpty()
/* 多语言简介快照：与更新索引分开配置，留空就整体关闭（详情页退回 note/desc） */
val summaryIndexUrl = (project.findProperty("tvhub.summaryIndexUrl") as String?)?.trim().orEmpty()
/* 远程目录（catalog.json.gz）。留空 = 关闭，App 只用 APK 内置目录。 */
val catalogIndexUrl = (project.findProperty("tvhub.catalogIndexUrl") as String?)?.trim().orEmpty()
/* 目录签名公钥（X.509/SPKI 的 Base64，不带 PEM 头）。**必须和 catalogIndexUrl 同时配**：
   只有地址没有公钥时功能整体关闭 —— 目录走公共反代，没有验签就等于把安装链路交给镜像。 */
val catalogPubKey = (project.findProperty("tvhub.catalogPubKey") as String?)?.trim().orEmpty()
/* 分片下载的并发路数：0 = 按体积自动分档。只在实测时用 -Ptvhub.lanes=N 强行指定，
   发版必须留 0（各机型能扛的路数不一样，写死会让弱机型反而变慢）。 */
val laneOverride = (project.findProperty("tvhub.lanes") as String?)?.trim()?.toIntOrNull() ?: 0

android {
    namespace = "app.tvhub"
    compileSdk = 37

    defaultConfig {
        /* 包名 `app.openapk`，2026-12-03 定案（曾于 12-02 短暂试过一次又回退，见 DECISIONS §26/§27）。
           这次不再回退，代价已确认并接受：
           - 已装 `app.tvhub` 的设备必须卸载重装一次，偏好 / 缓存 / 已装列表重置；
           - 1.0.8 / 1.0.9 自带跨包名兜底，点「检查更新」下载完会直接拉起系统安装器，
             提示「包名已变，装好后请卸载旧版」；≤1.0.7 没有这段代码，会看到失败原文。
           可以接受的原因：`tvhub` 是中途改名留下的名字，与品牌长期不一致；装机量还小，
           越晚换孤儿越多。**这一版发出去之后，applicationId 永不再动。**
           namespace / Kotlin 源码包仍是 `app.tvhub`，两者不必一致；但启动组件必须写全类名：
           `am start -n app.openapk/app.tvhub.MainActivity`。 */
        applicationId = "app.openapk"
        minSdk = 28
        targetSdk = 36
        /* 版本号：versionName 按 semver 走，versionCode 每次发版 +1。
           **versionCode 必须 ≥ 21**：12-02 那两版 `app.openapk` 用过 19 / 20，有设备装过，
           从 1 起算会被系统判成降级而装不上。versionCode 只增不减。 */
        versionCode = 23
        versionName = "1.1.2"
        buildConfigField("String", "UPDATE_INDEX_URL", "\"$updateIndexUrl\"")
        buildConfigField("String", "SUMMARY_INDEX_URL", "\"$summaryIndexUrl\"")
        buildConfigField("String", "CATALOG_INDEX_URL", "\"$catalogIndexUrl\"")
        buildConfigField("String", "CATALOG_PUBKEY", "\"$catalogPubKey\"")
        buildConfigField("int", "LANE_OVERRIDE", "$laneOverride")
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
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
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
}
