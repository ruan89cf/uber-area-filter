// AGP 9: o Kotlin vem embutido no plugin do Android (nao se aplica mais o org.jetbrains.kotlin.android).
// O classpath abaixo so escolhe uma versao do Kotlin mais nova do que a que vem junto com o AGP.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    id("com.android.application") version "9.5.2" apply false
    id("com.google.gms.google-services") version "4.4.4" apply false
}
