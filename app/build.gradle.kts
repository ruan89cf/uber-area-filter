import java.util.Properties

plugins {
    // AGP 9: Kotlin embutido (o plugin org.jetbrains.kotlin.android nao e mais usado)
    id("com.android.application")
}

// Aplica Google Services (FCM) automaticamente quando app/google-services.json existir,
// mantendo compilacao e testes funcionando mesmo sem o arquivo de configuracao local.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

android {
    namespace = "com.ligeirinho.filtrocorridas"
    // compileSdk 37 (Android 17): exigido pelo androidx.core 1.19. O targetSdk continua 36 (regra atual da Play)
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ligeirinho.filtrocorridas"
        minSdk = 30
        targetSdk = 36
        versionCode = 77
        versionName = "3.55"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"


        // ID do cliente Web do Google (login). google.properties na raiz, linha: webClientId=xxxx.apps.googleusercontent.com
        val googleProps = Properties()
        rootProject.file("google.properties").takeIf { it.exists() }?.inputStream()?.use { googleProps.load(it) }
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${googleProps.getProperty("webClientId", "")}\"")
    }

    signingConfigs {
        create("release") {
            // Senhas fora do codigo: ficam em keystore.properties (na raiz do projeto, ignorado pelo git)
            val ksProps = Properties()
            val ksPropsFile = rootProject.file("keystore.properties")
            if (ksPropsFile.exists()) {
                ksPropsFile.inputStream().use { stream -> ksProps.load(stream) }
            }
            val ksFile = file(ksProps.getProperty("storeFile", "release-key.jks"))
            val storePass = ksProps.getProperty("storePassword") ?: System.getenv("FILTRO_STORE_PASSWORD")
            val isReleaseBuild = gradle.startParameter.taskNames.any {
                it.contains("Release", ignoreCase = true) && !it.contains("test", ignoreCase = true)
            }
            if (ksFile.exists() && storePass != null) {
                storeFile = ksFile
                storePassword = storePass
                keyAlias = ksProps.getProperty("keyAlias") ?: System.getenv("FILTRO_KEY_ALIAS")
                keyPassword = ksProps.getProperty("keyPassword") ?: System.getenv("FILTRO_KEY_PASSWORD")
            } else if (isReleaseBuild) {
                throw GradleException(
                    "Assinatura de release ausente: configure keystore.properties e release-key.jks na raiz do projeto."
                )
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            // Tira do APK imagens/textos/estilos que o codigo nao usa mais (modo seguro: o que e citado
            // por nome no codigo fica)
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Duas versoes do mesmo app (21/11/2026):
    //  - sideload: a de hoje (instalada por arquivo, atualiza pelo nosso servidor, envia registros para diagnostico)
    //  - play: para a Google Play (atualiza pela loja, sem instalar/desinstalar apps; o registro nunca sai do
    //    celular, guarda menos arquivos antigos e o ponto exato do GPS/mapa vira ~100 m)
    flavorDimensions += "dist"
    productFlavors {
        create("sideload") {
            dimension = "dist"
            buildConfigField("boolean", "IS_PLAY", "false")
        }
        create("play") {
            dimension = "dist"
            targetSdk = 36
            buildConfigField("boolean", "IS_PLAY", "true")
        }
    }

    packaging {
        jniLibs {
            // Garante bibliotecas .so nao comprimidas alinhadas em 16 KB (exigencia Android 15+/Play Store)
            useLegacyPackaging = false
            // JNA inclui ABIs obsoletas (armeabi/mips/mips64) incompativeis com Android 11+ / Google Play
            excludes += listOf(
                "lib/armeabi/**",
                "lib/mips/**",
                "lib/mips64/**"
            )
        }
        resources {
            excludes += listOf(
                "org/bouncycastle/pqc/**",
                "org/bouncycastle/x509/CertPathReviewerMessages_de.properties",
                "DebugProbesKt.bin"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        aidl = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    // AGP 9 so roda os testes de unidade do tipo de build testado (debug)
    testBuildType = "debug"

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

// Nulos mais rigorosos: as bibliotecas novas (core, appcompat, lifecycle) marcam nulidade com JSpecify
kotlin {
    compilerOptions {
        freeCompilerArgs.addAll("-Xjspecify-annotations=strict")
    }
}

// APK do sideload release (baixado pelo nosso servidor; celulares sao ARM): sem as bibliotecas de
// emulador (x86/x86_64), cai para cerca de metade do tamanho. A versao da Play vai em AAB e a loja ja
// entrega so a parte de cada celular. As versoes debug continuam com tudo (rodam em emulador).
androidComponents {
    onVariants(selector().withFlavor("dist" to "sideload").withBuildType("release")) { variant ->
        variant.packaging.jniLibs.excludes.addAll(listOf("lib/x86/**", "lib/x86_64/**"))
    }
}

dependencies {
    // Versoes conferidas em 22/11/2026 (ultima estavel de cada uma no Google Maven / Maven Central)
    // core-ktx e activity-ktx ficaram vazios: as extensoes Kotlin agora vem dentro de core e activity
    implementation("androidx.core:core:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.activity:activity:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // OCR unbundled via Google Play Services (mesma API, reduz ~18-40 MB do APK/AAB)
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")
    // Motor de voz offline PT-BR (Vosk 0.3.75 + JNA 5.17.0: alinhados em 16 KB para Android 15+ / Play Store)
    implementation("com.alphacephei:vosk-android:0.3.75") {
        exclude(group = "net.java.dev.jna", module = "jna")
    }
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.9.0")
    // Conta: login Google (Credential Manager) e assinatura pelo Google Play (somente flavor play)
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")
    "playImplementation"("com.android.billingclient:billing-ktx:9.1.0")
    "playImplementation"("com.android.installreferrer:installreferrer:2.2")
    "playImplementation"("com.google.android.play:app-update-ktx:2.1.0")
    // Notificacoes push oficiais (FCM) e conversoes (Firebase Analytics / Google Ads)
    implementation(platform("com.google.firebase:firebase-bom:33.10.0"))
    implementation("com.google.firebase:firebase-messaging")
    implementation("com.google.firebase:firebase-analytics")
    testImplementation("junit:junit:4.13.2")
    // org.json de verdade nos testes (no android.jar dos testes ele e so um esqueleto que nao le nada)
    testImplementation("org.json:json:20260814")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
}

// Nomes antigos continuam funcionando (monitor/scripts): testReleaseUnitTest = testes da versao sideload
// (no AGP 9 os testes de unidade rodam no build debug)
tasks.register("testReleaseUnitTest") { dependsOn("testSideloadDebugUnitTest") }
