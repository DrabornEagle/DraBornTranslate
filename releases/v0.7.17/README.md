# DraBornTranslate v0.7.17

Klip çevirisinde altyazıyı sürükleyerek yerleştirebilir, yazı boyutunu ve rengini ayarlayabilirsin. Arka plan için renk seçebilir ve **Arka plan saydamlığı** değerini %100 yaparak bandı tamamen saydamlaştırabilirsin.

Oynatıcıda **Altyazı + Lens**, **Yalnızca altyazı**, **Yalnızca Lens** ve **Çeviri kapalı** seçenekleri var. Yalnızca Lens, videoda konumu okunan yazıları kendi yerinde gösterir. Buna oyun görüntüsündeki altyazı da dahildir. Yalnızca sesten çıkarılan konuşmaları okumak için altyazıyı açık tut.

**Yakalamalar** sayfasında **Seç** düğmesine dokun veya bir öğeye uzun bas. Fotoğraf ve klipleri işaretleyip **Sil** düğmesine dokun. Android 11 ve üzeri için sistem seçilen dosyaları çöp kutusuna taşır. Android 10’da kalıcı silme için onay alınır.

## Android derlemesi

Sürüm kodu 35. ARM64, Android 10 ve üzeri. Derleme [yayımlanmış v0.7.16 APK’sını](https://github.com/DrabornEagle/DraBornTranslate/releases/tag/v0.7.16) temel alır. Python 3.11 ve üzeri, JDK 17, Android SDK 35, Build Tools 35.0.0, Gradle 8.14.3'ün Kotlin 2.0.21 kütüphaneleri ve dex2jar 2.4 gerekir.

```sh
python3 build_apk.py DraBornTranslate-v0.7.16-Android-arm64.apk DraBornTranslate-v0.7.17-unsigned.apk \
  --android-tools /opt/android-sdk/build-tools/35.0.0 \
  --android-jar /opt/android-sdk/platforms/android-35/android.jar \
  --kotlin-libs /opt/gradle-8.14.3/lib \
  --dex2jar /opt/dex-tools-v2.4/d2j-dex2jar.sh
```

`--keystore-zip` seçeneği, mevcut DraBornTranslate kurulumlarını güncelleyebilen v5 imzalama arşivini yerelden alır. `verify_apk.py`, APK imzasını ve hizalamasını, mevcut model ve sözlük dosyalarını ve derlenen klip akışı kodunu denetler.
