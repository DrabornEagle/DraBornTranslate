# DraBornTranslate v0.7.24

v0.7.24, yayımlanan v0.7.21 Android uygulamasını temel alır. **Görev Ara/Oku**, 204 görevli katalog, Türkçe ve İngilizce arama, görev türü ve bölüm filtreleri, görev simgeleri, sahne akışı ve Hızlı Oku ile açılır. Görev konuşmaları APK içindeki arşivden okunur. Canlı ses, PS App yakalamaları ve mevcut dil paketleri v0.7.21’den gelir.

**Canlı Kamera Çevirisi** ana ekrandaki Görev Ara/Oku düğmesinden sonra yer alır. Yatay modda altyazılar ekranın altındaki tam genişlikte alana gelir. Uzun metin kaydırılabilir ve **Tam metin** ile açılabilir. Kamera metni yeniden ararken son Türkçe altyazı okunabilir kalır.

**Odakla** ve görüntüye dokunarak odaklama, kameranın netlik aradığı ilk kareleri atlar. Yumuşak kenarlı karelerde daha güçlü OCR güveni aranır. Arka arkaya okunamayan bulanık karelerin ardından kamera, okuma alanını daha geniş bir noktadan yeniden netlemeyi dener. Konuşmacı adlarında yalnızca görev kataloğuyla tek biçimde eşleşen benzer harfler düzeltilir.

## İmzalanabilir APK derlemesi

Android sürüm kodu 42 ve paket kimliği `com.draborneagle.draborntranslate.v5`. Build Tools 35.0.0, JDK 17, Python 3.11+ ve Gradle’ın Android derleme bağımlılıkları gerekir. Betik v0.7.21 APK’sının SHA-256 değerini ve imzasını denetler. Gradle, kamera modülünü derler ve v0.7.21 kaynak kimliklerini korur. Paketleme betiği kamera girişini mevcut ana ekrana ekler ve dil paketlerinin, görev arşivlerinin ve ARM64 kitaplıklarının içeriğini denetler.

```bash
./scripts/build-console-ui.sh
./scripts/prepare-ps5.sh
./scripts/prepare-openssl.sh
sdk="$ANDROID_SDK_ROOT/build-tools/35.0.0"
work="$(mktemp -d)"
python3 releases/v0.7.24/build_apk.py --android-tools "$sdk" --work "$work" prepare
./gradlew -PbaselineResourceIds="$work/resource-ids.txt" :app:assembleRelease
python3 releases/v0.7.24/build_apk.py --android-tools "$sdk" --work "$work" assemble \
  app/build/outputs/apk/release/app-release-unsigned.apk release-artifacts/app-release-unsigned.apk
```

Yayımlanan APK, uygulamanın mevcut imza anahtarıyla eski kurulumun üzerine yüklenir. [Android derleme ve emülatör kontrolleri](../../.github/workflows/android.yml)
