# DraBornTranslate v0.7.21

Canlı Ses Çevirisi varsayılan olarak Moonshine v2 INT8 kullanır. Akıllı Dengeli ve Maksimum Kalite, cihazın kaynakları elverdiğinde Base modelini seçer. Ultra Hızlı, daha küçük Tiny modelini kullanır. İki tanıma modeli de APK içinde hazır gelir.

Telefon mikrofonu, konuşma algılama, İngilizce tanıma, Türkçe çeviri ve altyazı gösterimi ayrı işleyicilerde çalışır. Konuşma başlangıcının öncesindeki ses saklanır. Kısa duraklamalarda altyazı hazırlanır ve art arda konuşmalarda iş kuyrukları sınırlı kalır. Yeni tanımadan gelen satırlar, önceki Zipformer doğrulama eşiklerine bağlı kalmadan çeviriye gidebilir.

Güvenilir arşiv eşleşmelerinin ardından Töz-Çevir-1, bağlamla çözülmüş İngilizce diyaloğu Türkçeye çevirir. Polis takibi, sıcak hava, silah taşıma ve deyimler için yakın repliklerdeki ipuçları kullanılır. İsteğe bağlı Hy-MT2 1.8B Q4_K_M, ilk çeviri kullanılamadığında ikinci bir cihaz içi çeviri üretebilir. Model yaklaşık 1,06 GiB boyutundadır. Yapay Zekâ Modelleri ekranından bir kez indirilebilir. Konuşma ve çeviri, model dosyaları cihazdayken çevrimdışı çalışır.

## Tanıma ölçümü

19 LibriSpeech kaydı kullanıldı. Aynı konuşmalar temiz, 10 dB ve 3 dB sinyal-gürültü oranında ses tanımaya verildi. Gürültülü örneklerde pembe gürültü ve düşük frekanslı bir motor benzetimi kullanıldı. Yüzde, referans metne göre kelime hata oranını gösterir.

| İngilizce modeli | Temiz | 10 dB | 3 dB |
| --- | ---: | ---: | ---: |
| Zipformer Kompakt INT8 | %23,5 | %23,2 | %26,5 |
| Moonshine v2 Tiny INT8 | %14,3 | %14,0 | %12,1 |
| Moonshine v2 Base INT8 | %7,0 | %9,6 | %7,7 |

Türkçe model karşılaştırmasında Töz-Çevir-1, Hy-MT2 1.8B ve Qwen3.5 2B; Amerikan konuşma dili, olumsuzluk, yön, özel adlar ve kısa yanıtlar üzerinde çalıştırıldı. Bağlamla düzeltilmiş Töz hattı, incelenen diyaloglarda hız ve anlam tutarlılığı nedeniyle birincil çeviri olarak seçildi. Fiziksel Android ve PlayStation Portal ölçümleri, gerçek GTA 6 kayıtları ve uzun süreli pil/sıcaklık ölçümleri saha doğrulaması bekliyor.

## Kullanım

1. Mevcut imzalı uygulamanın üzerine v0.7.21 APK’sını yükle.
2. **Canlı Ses Çevirisi → Akıllı Dengeli → Canlı Çeviriyi Başlat** yolunu kullan.
3. **Teknik bilgileri göster** bölümünden etkin İngilizce ve Türkçe modellerini ve altyazı gecikmesini görebilirsin.

## Kaynaktan derleme

Android sürümü 39, uygulama kimliği `com.draborneagle.draborntranslate.v5`. Gradle, sabitlenmiş ASR dosyalarını ve llama.cpp kaynaklarını indirip SHA-256 denetimi yapar. Yerel derleme, Android SDK 36, NDK 28.2.13676358, CMake, Ninja ve projenin Flutter Android paketini kullanır.

```sh
./scripts/build-console-ui.sh
./scripts/prepare-ps5.sh
./scripts/prepare-openssl.sh
./gradlew :app:assembleRelease
```

Önceki imzalı APK ve yerel orijinal anahtarla güncelleme üretmek için [imzalı APK betiğini](../v0.7.19/build_apk.py) `--target 0.7.21` ile çalıştır. `--live-mt-native` seçeneğine [yerel model derleme betiğinin](build-live-mt.sh) ürettiği ARM64 kitaplığını ver.
