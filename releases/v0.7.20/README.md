# DraBornTranslate v0.7.20

Canlı Ses Çevirisi'nde repliğin anlamını korumaya odaklanan güncelleme. Telefon, Portal hoparlöründen gelen sesi cihazda işleyerek Türkçe altyazıya dönüştürür.

## Canlı çeviri

- Mikrofon tanımasından gelen İngilizce cümlelerin noktalaması cihazda tamamlanır. Aynı nefeste söylenen emirler ve cümleler ayrı işlenebilir.
- Kesilmiş kelimeyle başlayan tanımalar yeniden denetime yönlendirilir. Kısa aralıkla gelen devam parçası, yarım kalan ifadeyle birleştirilir.
- GTA 6 arşivi yalnızca repliğin sözcükleri aynı olduğunda veya tereddüt sözcükleri çıkarıldığında aynı kalıyorsa hazır çeviri verir. Sıra, kişi, yön ve olumsuzluk farkları eşleşmeyi engeller.
- Töz-Çevir-1 birden fazla Türkçe aday üretir. Seçim sırasında sayı, kişi adı, açık yön tarifi, olumsuz emir ve tereddüt gibi anlamı değiştiren ögeler denetlenir. Akış yoğunlaşınca en düşük kaliteli tek adaylı çözümlemeye geçilmez.
- Amerikan sokak dili ve eksiltili cevaplarda yakın diyalog bağlamı kullanılır. Örneğin “I'm good” bir içecek teklifi üzerine “Sağ ol, gerek yok” anlamına gelebilir.

## Aynı İngilizce tanıma girdisiyle masaüstü karşılaştırması

| Örnek | v0.7.20 çıktısı |
| --- | --- |
| Don't go left when you see the broken gate go right | Kırık kapıyı gördüğünde sola gitme. Sağa git. |
| He took the rap so that his brother wouldn't go to jail | Kardeşinin hapse girmemesi için suçu üstlendi. |
| You sure there's nobody in the truck | Kamyonda kimse olmadığına emin misin? |
| He's only pretending to be drunk keep an eye on his hands | Sadece sarhoşmuş gibi davranıyor. Ellerine dikkat et. |

Masaüstü çalışması 70 yazılı örnek içerir. Bazı örnekler geliştirme sırasında hataları tekrarlamak için, 20 ek örnek ise ayrı bir karşılaştırma için kullanıldı. OPUS-MT Tiny ve büyük İngilizce–Türkçe Marian ONNX modeli de denendi. Her iki alternatifte bazı aynı deyim ve rol hataları görüldü. Töz-Çevir-1 yeni noktalama ve anlam denetimiyle kullanılıyor. Gerçek oyun sesi ve telefon üstü çeviri gecikmesi ölçümü açık.

İngilizce noktalama için Edge-Punct-Casing CNN-BiLSTM INT8 modeli kullanılır. Model ve sözlüğü APK ile gelir. [Model ve lisans](https://huggingface.co/frankyoujian/Edge-Punct-Casing)

## Kurulum ve derleme

Android 10 ve üzeri ARM64. Sürüm kodu **38**. APK v5 serisinin orijinal anahtarıyla imzalanır.

Sürüm paketi [v0.7.19 ARM64 APK’sını](https://github.com/DrabornEagle/DraBornTranslate/releases/tag/v0.7.19) temel alır. Derleme Info-ZIP, JDK 17, Android SDK Platform 35, Build Tools 35, Gradle 8.14.3 Kotlin kütüphaneleri, dex2jar 2.4, Dexlib2 2.5.2, Guava ve JSR305 kullanır.

```sh
python3 releases/v0.7.19/build_apk.py DraBornTranslate-v0.7.19-Android-arm64.apk \
  DraBornTranslate-v0.7.20-Android-arm64.apk --target 0.7.20 \
  --android-tools "$ANDROID_SDK_ROOT/build-tools/35.0.0" \
  --android-jar "$ANDROID_SDK_ROOT/platforms/android-35/android.jar" \
  --kotlin-libs /path/to/gradle-8.14.3/lib \
  --dex2jar /path/to/dex-tools-v2.4/d2j-dex2jar.sh \
  --dexlib '/path/to/dexlib-and-dependencies/*' \
  --keystore-zip /private/path/DraBornTranslate-v5-Keystore.zip
```
