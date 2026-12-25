import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Подпись release из keystore.properties (вне git). Нет файла - подпись через IDE.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "com.freeturn.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.freeturn.app"
        // gomobile собирает ядро с -androidapi 24.
        minSdk = 24
        targetSdk = 37
        versionName = "6.2.0" // x-release-please-version
        // Производный от versionName (M*10000+m*100+p) - release-please бампит только строку версии
        versionCode = versionName!!.split(".").let { (ma, mi, pa) ->
            ma.toInt() * 10000 + mi.toInt() * 100 + pa.toInt()
        }
        // defaultConfig.constraint.update: URL релиза для встроенного обновления (можно переопределить env);
        // источник — GitHub-релизы приложения (в них публикуются APK-ассеты).
        val updateUrl = System.getenv("FT_UPDATE_URL")
            ?: "https://api.github.com/repos/zussuzgc-web/freefi-android/releases/latest"
        buildConfigField("String", "UPDATE_URL", "\"$updateUrl\"")
        // Платёжные шлюзы (host:port statusd через запятую) для покупки НОВЫХ
        // подписок и запасной загрузки тарифов; переопределяется env FT_PAY_HOST.
        // Первый - публичный шлюз s1 (выдаёт новые подписки на боевой s2 через
        // remote_host в pay.json и доступен с мобильного интернета без VPN);
        // прямой адрес s2 - запасной: у части провайдеров он закрыт без туннеля.
        val payHost = System.getenv("FT_PAY_HOST")
            ?: "77.90.52.175:56257,94.249.184.241:56001"
        buildConfigField("String", "PAY_HOST", "\"$payHost\"")
        // Прозрачные ретрансляторы statusd для серверов, закрытых у провайдеров
        // без VPN: "target_host:target_port=relay_host:relay_port" через запятую;
        // переопределяется env FT_STATUS_RELAYS. Продление и тарифы сервера при
        // недоступности напрямую идут через ретранслятор (gost на s1 -> s2:56001).
        val statusRelays = System.getenv("FT_STATUS_RELAYS")
            ?: "94.249.184.241:56001=77.90.52.175:56258"
        buildConfigField("String", "STATUS_RELAYS", "\"$statusRelays\"")
        // Адреса чата поддержки (host:port statusd через запятую); переопределяется
        // env FT_CHAT_HOST. Первый - основной, остальные - запасные: при недоступности
        // основного чат автоматически уходит на следующий (см. ChatHost/ChatTransport).
        val chatHost = System.getenv("FT_CHAT_HOST") ?: "77.90.52.175:56257,94.249.184.241:56001"
        buildConfigField("String", "CHAT_HOST", "\"$chatHost\"")
        // Адреса восстановления «Моих ссылок» (host:port statusd через запятую);
        // переопределяется env FT_MY_HOSTS. Bind уходит на statusd активного
        // сервера, список закреплённых ссылок тянется со всех адресов (MyHosts).
        val myHosts = System.getenv("FT_MY_HOSTS") ?: "77.90.52.175:56257,94.249.184.241:56001"
        buildConfigField("String", "MY_HOSTS", "\"$myHosts\"")
    }

    splits {
        abi {
            // -PuniversalApk: одна сборка со всеми ABI (для телефонов, где не угадать
            // нужный файл). По умолчанию - раздельные APK по ABI, как в релизах.
            val universal = providers.gradleProperty("universalApk").isPresent
            isEnable = !universal
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    }

    buildFeatures {
        compose = true
        resValues = true
        buildConfig = true
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            resValue("string", "app_name", "FreeFi")
        }
        release {
            resValue("string", "app_name", "FreeFi")
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // SshRepository использует java.time, поэтому нужен desugaring.
        isCoreLibraryDesugaringEnabled = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

composeCompiler {
    if (project.findProperty("composeReports") == "true") {
        reportsDestination = layout.buildDirectory.dir("compose_reports")
        metricsDestination = layout.buildDirectory.dir("compose_metrics")
    }
}

dependencies {
    // Ядро + gomobile-биндинг; файл кладёт fetchFreeturnAar
    implementation(files(layout.projectDirectory.file("libs/freeturn.aar")))

    implementation(libs.androidx.core.splashscreen)
    implementation(libs.jsch)
    implementation(libs.bouncycastle)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive.nav.suite)

    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.koin.androidx.compose)
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.barcode.scanning)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.kotlinxCoroutinesTest)
}

// Class AssembleControlScript lives in buildSrc/ControlScriptAssets.kt
// (Gradle 9.x rejects inner task classes in script scope).

val assembleControlScript = tasks.register<AssembleControlScript>("assembleControlScript") {
    description = "Склеивает server-control/src/*.sh и statusd-бинарники в assets"
    group = "build"
    srcFiles.from(rootProject.layout.projectDirectory.dir("server-control/src").asFileTree)
    distFiles.from(rootProject.layout.projectDirectory.dir("server-control/dist").asFileTree)
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(
            assembleControlScript,
            AssembleControlScript::outDir
        )
    }
}

// Class FetchFreeturnAar lives in buildSrc/ControlScriptAssets.kt.

val fetchFreeturnAar = tasks.register<FetchFreeturnAar>("fetchFreeturnAar") {
    description = "Качает freeturn.aar из релизов free-turn-proxy в app/libs"
    group = "build"
    repo.set(providers.gradleProperty("freeturnAarRepo").orElse("samosvalishe/free-turn-proxy"))
    version.set(
        providers.gradleProperty("freeturnAar")
            .orElse(providers.environmentVariable("FREETURN_AAR_VERSION"))
            .orElse("latest")
    )
    token.set(providers.environmentVariable("GITHUB_TOKEN"))
    cacheDir.set(layout.dir(provider { File(gradle.gradleUserHomeDir, "caches/freeturn-core") }))
    aarFile.set(layout.projectDirectory.file("libs/freeturn.aar"))
    // Версия резолвится в рантайме - актуальность решает stamp-файл внутри таски
    outputs.upToDateWhen { false }
}

// AAR нужен на компиляции, а не на упаковке - качаем в любой сборке.
// matching, а не named - таски вариантов AGP создаёт позже конфигурации скрипта.
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchFreeturnAar) }
