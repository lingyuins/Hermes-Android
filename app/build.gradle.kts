plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val embeddedTermux = providers.gradleProperty("embeddedTermux").orNull == "true"
val isolatedTest = embeddedTermux && providers.gradleProperty("isolatedTest").orNull == "true"
val previewUi = embeddedTermux && providers.gradleProperty("previewUi").orNull == "true"
val termuxAssets = providers.gradleProperty("termuxAssets").orNull
android {
    if (embeddedTermux && termuxAssets != null) {
        for (name in listOf("hermes.deb", "bash.deb")) {
            require(file("$termuxAssets/termux/$name").isFile) { "Missing offline package: $name" }
        }
        sourceSets.getByName("main").assets.srcDir(termuxAssets)
        androidResources { noCompress += "deb" }
    }
    namespace = "com.xiaoxing.app"
    compileSdk { version = release(37) { minorApiLevel = 0 } }
    defaultConfig {
        applicationId = "com.xiaoxing.app"
        minSdk = 26
        // targetSdk 28：允许 PRoot 从应用私有目录 exec guest 文件；仅适合直接 APK 分发，不上 Google Play。
        targetSdk = 28
        versionCode = if (embeddedTermux) 6 else 4
        versionName = if (embeddedTermux) "0.1.0-termux.4" else "0.1.3"
        if (embeddedTermux) applicationIdSuffix = if (previewUi) ".previewui" else if (isolatedTest) ".nativecheck" else ".nativebeta"
        manifestPlaceholders["appLabel"] = if (previewUi) "小星·界面预览" else if (isolatedTest) "小星·修复测试版" else if (embeddedTermux) "小星·原生版" else "小星"
        buildConfigField("boolean", "EMBEDDED_TERMUX", embeddedTermux.toString())
        buildConfigField("boolean", "OFFLINE_TERMUX", (embeddedTermux && termuxAssets != null).toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(bom)
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("io.github.suqi8.coui.kmp:coui-ui-android:2.1.0")
    implementation("io.github.suqi8.coui.kmp:coui-preference-android:2.1.0")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    androidTestImplementation(bom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
