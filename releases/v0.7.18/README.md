# DraBornTranslate v0.7.18

**Canlı Ses Çevirisi**, Portal hoparlörlerinden gelen İngilizce konuşmayı Android telefonun dahili mikrofonuyla dinleyip Türkçe altyazıya dönüştürür. Android 10 ve üzeri ARM64 telefonlar desteklenir. Android sürüm kodu **36**.

## İlk kullanım

1. **Ana ekran → Canlı Ses Çevirisi → Yapay Zekâ Modelleri** yolundan **Zipformer Kompakt INT8** modelini indir. İndirme yaklaşık 42 MiB.
2. Telefonu Portal’a yaklaştır. **Mikrofonu Kalibre Et** sırasında önce ortamı ölçmek için Portal’ın sesini kıs. Ekrandaki yönlendirme değişince konuşma olan bir sahneyi oynat ve sesi aç.
3. **Canlı Çeviriyi Başlat** düğmesine bas. Mikrofon ve bildirim izinlerini Android ekranında onayla.
4. **Tam Ekran** modunda altyazıyı sürükleyerek taşı. Ekrana dokununca kontroller görünür. **Altyazı Ayarları** altında yazıyı, arka planı, konumu, süreyi, İngilizce metni ve karakter adını kişiselleştirebilirsin.
5. **Konuşma Geçmişi** bölümünden metinleri ara, kopyala veya TXT ve SRT olarak dışarı aktar. Geçmiş kaydı aynı ekrandan kapanır.

Canlı dinleme PlayStation oturumundan bağımsızdır. Ses verisi Android cihazda işlenir. Model indirmek için internet gerekir. Uygulama canlı ses veya ham mikrofon kaydı saklamaz. **Durdur** düğmesi bildirimde de görünür.

## Canlı çeviri motoru

- **Ses yakalama** Android AudioRecord 16 veya 48 kHz PCM yakalar. Kalibrasyon desteklenen girişleri karşılaştırır. Ses kuyruğu sınırlıdır ve giriş geçici olarak başka bir uygulamaya verildiğinde yeniden açılmayı dener.
- **Konuşma tanıma** Hafif, dengeli veya güçlü temizleme profilleriyle Silero VAD, GTCRN ve Zipformer kullanılır. Uygun cihazlarda Whisper Base.en düşük güvenli konuşmaları denetler. Dengeli ve Maksimum Kalite modlarında zaman ve sıcaklık uygunsa CED Tiny, baskın müzikli vokalleri ayıklamaya yardımcı olur.
- **GTA 6 bağlamı** Cihazda SQLite tam eşleşme tablosu oluşturulur. 39.372 farklı repliğin sözcük parmak izi kullanılır. Görev ve konuşmacı bilgileri arşivdeki replikler duyulduğunda ve eşleşme yeterli olduğunda gösterilir.
- **Türkçe çeviri** Hazır GTA 6 repliği önceliklidir. Diğer konuşmalarda kurallı bağlam ve argo yorumuyla mevcut Töz-Çevir-1 Q8 motoru kullanılır.
- **Performans** Yüksek sıcaklıkta ses temizleme ve ikinci geçişin yükü azaltılır. Gecikmiş ifadeler canlı kuyruğu büyütmeden atlanır. Teknik bilgiler ekranı başlangıç, ifade bitişi ve arşiv sorgusundan altyazıya kadar geçen süreleri ayrı gösterir.

## Doğrulama kapsamı

Android bildirimleri, sürüm kodu, 16 KB APK hizalaması, önceki sürümle aynı imza sertifikası, modeller ve temel APK içeriği denetlendi. v0.7.17 ile karşılaştırıldığında mevcut uygulama girdilerinde yalnızca manifest ve yeni düğmenin çağrıldığı ana ekran DEX’i değişti. Zipformer, Silero, GTCRN ve CED, masaüstündeki referans örneklerinde çalıştırıldı.

Gerçek Portal kaydı ve Android telefon bulunmadığı için oyun aksanları, radyo ve çatışma sahneleri, mikrofon izinlerinin cihazdaki akışı, pil, RAM, termal performans, gecikme hedefleri ve 30/60/120 dakikalık çalışma ölçülmedi. Tek mikrofonla üst üste binen sesleri ayırma ve şarkı sözlerini eleme sonuçları sahneye göre değişebilir.

Bulanık eşleştirme sözcük, sıra ve görev bağlamını kullanır. Bağımsız bir anlamsal embedding modeli kurulmadı. Töz-Çevir-1 mevcut Android hattı ve çevrimdışı kullanımı nedeniyle seçildi. ML Kit, MarianMT, OPUS-MT ve CTranslate2 için bu sürümde Android üzerinde karşılaştırmalı kalite ölçümü bulunmuyor.

## Derleme

İmzalı sürüm, v0.7.17’nin yayımlanmış APK’sını temel alır. Python 3.11+, JDK 17+, Android SDK Platform 35, Build Tools 35.0.0, Gradle 8.14.3 Kotlin kitaplıkları, dex2jar 2.4 ve Dexlib2 2.5.2 gerekir. Dexlib2 sınıf yoluna Guava ve JSR305 JAR’larını ekle. Temel APK ve çalışma zamanı indirmelerinin SHA-256 değerleri denetlenir.

**--gta-text-zip** İngilizce all_rows.tsv arşivini alarak sözcük dizinini üretir. Sürümün kaynak ZIP’inde önceden üretilen dizin de bulunur. Dizinin bulunmadığı derlemelerde tam eşleşme ve görev arşivi çalışır.

**--keystore-zip** yerel imzalama içindir. Uygulamanın orijinal imza anahtarı kullanıldığında kurulum v5 serisindeki v0.7.17’nin üzerine yapılabilir.

~~~sh
python3 releases/v0.7.18/build_apk.py DraBornTranslate-v0.7.18-Android-arm64.apk \
  --cache /path/to/runtime-cache \
  --android-tools "$ANDROID_SDK_ROOT/build-tools/35.0.0" \
  --android-jar "$ANDROID_SDK_ROOT/platforms/android-35/android.jar" \
  --kotlin-libs /path/to/gradle-8.14.3/lib \
  --dex2jar /path/to/dex-tools-v2.4/d2j-dex2jar.sh \
  --dexlib '/path/to/dexlib2-and-dependencies/*' \
  --gta-text-zip /path/to/gta6-text-en.zip \
  --keystore-zip /private/path/DraBornTranslate-v5-Keystore.zip
~~~

~~~sh
python3 releases/v0.7.18/verify_apk.py /path/to/runtime-cache/base.apk \
  DraBornTranslate-v0.7.18-Android-arm64.apk "$ANDROID_SDK_ROOT/build-tools/35.0.0" --speech-index
~~~

- [Sherpa-ONNX ve Zipformer](https://github.com/k2-fsa/sherpa-onnx)
- [Silero VAD](https://github.com/snakers4/silero-vad)
- [GTCRN](https://github.com/Xiaobin-Rong/gtcrn)
- [CED Tiny](https://huggingface.co/mispeech/ced-tiny)
- [Töz-Çevir-1](https://huggingface.co/TozAI/Toz-Cevir-1)
- [GameTranslator v1.9.4](https://gitlab.com/sefflex/GameTranslator/-/releases/v1.9.4)
- [GTA 6 metin dökümü](https://github.com/psviethoa/gta6-text-en)
- [GTA VI Explorer](https://six.mics.dev/dialogue)
- [GTABase](https://www.gtabase.com/gta-6/missions/)
