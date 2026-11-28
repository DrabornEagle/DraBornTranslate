# DraBornTranslate v0.7.16

Android 10+ · ARM64 · Android sürüm kodu 34

**Yakalamalar → Klipler** bölümünde bir klip aç. **Altyazı ayarları** alt bant için 12–36 arası boyut, beş renk ve önizleme sunar. Ayarlar sonraki kliplerde de kullanılır.

Videoya dokununca yatay tam ekran açılır. Oynatma konumu, duraklatma durumu ve dil seçimi korunur. Tam ekranda videoya tekrar dokunarak kontrolleri gösterebilir, **Altyazı ayarları** menüsünü açabilir ve geri ok ile klip ekranına dönebilirsin.

**Alanları seç** bölümünde **Görev / Bildirim** ve **Telefon / Menü** kutularını çizip yeniden çevir. Türkçe ekran yazıları, Görsel Çeviri’de kullanılan Lens çizimiyle videonun üzerinde kendi konumlarına yerleşir. Klip sesi ve oyun altyazısı alt bantta görünür. Eski klipler konum verisi için kayıtlı alanlarıyla yeniden işlenir.

## Derleme

Bu sürüm [yayımlanmış v0.7.13 APK’sından](https://github.com/DrabornEagle/DraBornTranslate/releases/tag/v0.7.13) başlayarak v0.7.14–v0.7.16 klip kaynaklarını derler. Önceki APK, Whisper modeli ve GTA 6 Türkçe paketi SHA-256 ile denetlenir. v0.7.16 sürüm kodu 34’tür ve yayımlanan APK aynı v5 anahtarıyla imzalanır.

Gereken araçlar Linux, Python 3.11+, JDK 17+, Android SDK Platform 35, Build Tools 35.0.0, NDK 28.2, CMake 3.22+, dex2jar 2.4, dexlib2 2.5.2 ve Kotlin 2.0.21 derleyici kitaplıklarıdır. Gradle 8.14.3 dağıtımının `lib` dizini Kotlin derleyiciyi içerir.

```bash
cmake -S native -B build-whisper -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release -DWHISPER_SOURCE=/path/to/whisper.cpp-1.8.3
cmake --build build-whisper

python3 build_apk.py DraBornTranslate-v0.7.13-Kisisel-Android-arm64.apk DraBornTranslate-v0.7.16-unsigned.apk \
  --android-tools "$ANDROID_SDK_ROOT/build-tools/35.0.0" \
  --android-jar "$ANDROID_SDK_ROOT/platforms/android-35/android.jar" \
  --kotlin-libs /path/to/gradle-8.14.3/lib \
  --dex2jar /path/to/dex2jar/d2j-dex2jar.sh \
  --dexlib '/path/to/dexlib2-guava-jsr305/*' \
  --native build-whisper/libdraborn_whisper.so \
  --model /path/to/ggml-base.en-q5_1.bin \
  --pack /path/to/gta-6.gz
```

Yetkili imzalama için `--keystore-zip` yerel v5 anahtar arşivini kabul eder. `verify_apk.py`, APK’dan çıkarılan sınıflarla Lens kutularının kaydını, zamanla konum değişimini, altyazı önceliğini ve oynatma durumunu kontrol eder.

- [Whisper.cpp v1.8.3](https://github.com/ggml-org/whisper.cpp/tree/v1.8.3)
- [Whisper base.en q5_1](https://huggingface.co/ggerganov/whisper.cpp/blob/main/ggml-base.en-q5_1.bin)
- [GameTranslator v1.9.4](https://gitlab.com/sefflex/GameTranslator/-/releases/v1.9.4)
