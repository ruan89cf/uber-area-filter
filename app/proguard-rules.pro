# Ofuscacao (R8): o codigo do app vira nomes sem sentido para dificultar quem tenta abrir o APK.
# Aqui ficam SO as excecoes: classes chamadas pelo NOME por outro processo ou pelo sistema.

# Daemon de toque (motor interno): o app_process chama main() pelo nome da classe
-keep class com.ligeirinho.filtrocorridas.adb.StandaloneTapDaemon { public static void main(java.lang.String[]); }

# Servico do Shizuku (criado pelo nome) e a interface AIDL dele
-keep class com.ligeirinho.filtrocorridas.shizuku.ShizukuTapUserService { <init>(...); *; }
-keep class com.ligeirinho.filtrocorridas.shizuku.IShizukuTapService { *; }
-keep class com.ligeirinho.filtrocorridas.shizuku.IShizukuTapService$* { *; }

# Bibliotecas que usam reflexao
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class io.github.muntashirakon.** { *; }
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**

# Motor de voz offline (Vosk + JNA usam reflexao/JNI para carregar libvosk.so e libjnidispatch.so)
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-dontwarn org.vosk.**

# ML Kit (OCR): os "registrars" sao criados pelo NOME (meta-data do MlKitComponentDiscoveryService).
# A regra da propria biblioteca so guarda o nome da classe; o R8 do AGP 9 (modo completo) tirava o
# construtor, o getComponents() e a interface -> componentes nao registravam, SharedPrefManager vinha
# nulo e todo OCR quebrava em InputImage.fromBitmap (23/11/2026: "app nao le as corridas").
-keep interface com.google.firebase.components.ComponentRegistrar { *; }
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
    public java.util.List getComponents();
}

-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*
# Tira os nomes de arquivo/linha dos erros (mais dificil de ler o codigo)
-renamesourcefileattribute SourceFile

# Paginas web (painel de Ganhos, mapa) chamam o app pelo nome dos metodos
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Logcat entra nos relatorios de erro do Android (bug report): na versao release as linhas de depuracao
# (que repetem o registro do app, com enderecos das ofertas) somem. O registro do proprio app continua.
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}
