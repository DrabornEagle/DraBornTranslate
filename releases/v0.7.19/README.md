# DraBornTranslate v0.7.19

Bu güncelleme **Canlı Ses Çevirisi** ekranında konuşmaların kaçırılması, altyazıların gecikmesi ve bazı İngilizce ifadelerin yanlış anlaşılması üzerine hazırlandı.

## Canlı altyazı

- Mikrofonun ses seviyesi daha hızlı dengelenir. Konuşma başlangıcı ortam gürültüsüyle birlikte değerlendirilir ve yaklaşık 416 ms ön ses korunur.
- Kısa konuşmalar daha erken kapatılır. Zipformer son sözcüğü çözümleyebilsin diye kaydın sonuna yapay sessizlik eklenir. Bu işlem mikrofondan ek ses beklemez.
- Yeterli konuşma kanıtı olan ifadeler doğrudan çevrilir. Belirsiz sesleri inceleyen Whisper ve müzik kontrolü arka planda çalışır.
- Altyazı sırası kalabalıklaştığında kısa satırların ekranda kalma süresi metne göre ayarlanır. Tek bekleyen çeviri zaman aşımına uğradığı için silinmez. Yeni konuşmalar birikirse en eski satırlar atlanabilir.
- Teknik bilgilerde algılanan, düşük güvenli ve atlanan ifadelerle Türkçe çeviri süresi gösterilir. Ana ekrandaki **Son altyazı** değeri, son gösterilen satırın konuşma bitişiyle ekran görünümü arasındaki süredir.

## Türkçe çeviri

GTA 6 arşivindeki güvenilir eşleşmeler öncelikli. Diğer satırlarda Töz-Çevir-1, yakın konuşma bağlamı ve yerel deyim kuralları kullanılır. Güvenlik görevlisi ile gardiyan ayrımı, arka sokaktan geçme, takip edilme ve birine para ödetme gibi ifadeler bağlamla ele alınır. Özel adlar, saatler, rakamlar ve olumsuzluklar korunur. **Akıllı Dengeli** mod hızlı çözümleme kullanır. **Maksimum Kalite** daha geniş bir aday grubunu değerlendirir.

| İngilizce | Masaüstü denemesinde Akıllı Dengeli çıktısı |
| --- | --- |
| They charged me 500 bucks, not 50. | Bana 500 dolar ödettiler, 50 değil. |
| Can we still cut through the back alley? | Hala arka sokaktan geçebilir miyiz? |
| Don't give Raul the keys until the guard leaves. | Güvenlik görevlisi gidene kadar Raul'a anahtarları verme. |

## Doğrulama

Yedi yeni birim testi ve konuşma bağlamı ile üç çeviri modunu içeren 13 İngilizce örnek masaüstünde çalıştırıldı. Bir konuşma kaydı ve bir kısa cümleyle düşük ses ve gürültü denendi. Güncellenen ses işlemesi düşük seviyedeki bazı girdilerde daha fazla kelime yakaladı. Gürültülü koşullarda bazı kısa örnekler hâlâ eksik kaldı. Sessizlik ve tek başına gürültü örnekleri konuşma başlatmadı.

Bir Portal ve gerçek Android telefonla oyun içi algılama, toplam altyazı gecikmesi ve pil tüketimi ölçümü açık.

## Kurulum ve derleme

Android 10 ve üzeri ARM64. Sürüm kodu **37**. Yayımlanan APK v5 serisinin orijinal imzasıyla güncelleme olarak kurulur. Cihazda daha önce indirilen konuşma modelleri kullanılabilir.

Sürüm paketi [v0.7.18 ARM64 APK’sının](https://github.com/DrabornEagle/DraBornTranslate/releases/tag/v0.7.18) üzerine yeni canlı çeviri kodunu yerleştirir. Derleme Info-ZIP, JDK 17, Android SDK Platform 35, Build Tools 35, Gradle 8.14.3 Kotlin kütüphaneleri, dex2jar 2.4, Dexlib2 2.5.2, Guava ve JSR305 kullanır.

```sh
python3 releases/v0.7.19/build_apk.py DraBornTranslate-v0.7.18-Android-arm64.apk \
  DraBornTranslate-v0.7.19-Android-arm64.apk \
  --android-tools "$ANDROID_SDK_ROOT/build-tools/35.0.0" \
  --android-jar "$ANDROID_SDK_ROOT/platforms/android-35/android.jar" \
  --kotlin-libs /path/to/gradle-8.14.3/lib \
  --dex2jar /path/to/dex-tools-v2.4/d2j-dex2jar.sh \
  --dexlib '/path/to/dexlib-and-dependencies/*' \
  --keystore-zip /private/path/DraBornTranslate-v5-Keystore.zip
```
