import java.util.Properties

plugins {
    // AGP 9: Kotlin embutido (o plugin org.jetbrains.kotlin.android nao e mais usado)
    id("com.android.application")
}

android {
    namespace = "com.ligeirinho.filtrocorridas"
    // compileSdk 37 (Android 17): exigido pelo androidx.core 1.19. O targetSdk continua 36 (regra atual da Play)
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ligeirinho.filtrocorridas"
        minSdk = 30
        targetSdk = 36
        versionCode = 61
        versionName = "3.39"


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
            if (ksFile.exists() && storePass != null) {
                storeFile = ksFile
                storePassword = storePass
                keyAlias = ksProps.getProperty("keyAlias") ?: System.getenv("FILTRO_KEY_ALIAS")
                keyPassword = ksProps.getProperty("keyPassword") ?: System.getenv("FILTRO_KEY_PASSWORD")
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
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.9.0")
    // Conta: login Google (Credential Manager) e assinatura pelo Google Play
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")
    implementation("com.android.billingclient:billing-ktx:9.1.0")
    testImplementation("junit:junit:4.13.2")
    // org.json de verdade nos testes (no android.jar dos testes ele e so um esqueleto que nao le nada)
    testImplementation("org.json:json:20260814")
}

// Nomes antigos continuam funcionando (monitor/scripts): testReleaseUnitTest = testes da versao sideload
// (no AGP 9 os testes de unidade rodam no build debug)
tasks.register("testReleaseUnitTest") { dependsOn("testSideloadDebugUnitTest") }
