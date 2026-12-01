# DraBornTranslate v0.7.22

**Canlı Kamera Çevirisi** Android telefonun arka kamerasıyla Portal veya TV’deki İngilizce GTA 6 yazılarını okur. Android 10 ve üzeri ARM64 telefonlar için hazırlanmıştır. Uygulama kimliği `com.draborneagle.draborntranslate.v5`, sürüm kodu 40.

## Kamera kullanımı

1. GTA 6’da İngilizce altyazıları aç. **Ana ekran → Canlı Kamera Çevirisi → Kamerayı aç** yolunu izle ve Android kamera iznini ver.
2. Telefonu ekranın karşısında tut. Netlemek için önizlemeye dokun. Daha yakından okumak için iki parmağını aç. **Alan seç** ile okunacak yazının etrafına çerçeve çiz.
3. **Altyazı** modunda Türkçe replik önizlemenin yanındaki veya altındaki kartta gösterilir. Türkçe karta dokunarak tam metni açabilirsin. **Ekran metni** modu Türkçeyi görev ve menü yazılarının üzerine yerleştirir.
4. İlk kullanımda **Paketi ekle → GTA 6 altyazı paketini indir** ile çevrimdışı paket eşleşmelerini aç. Elinde `gta-6.gz` varsa aynı ekranda **Altyazı paketi seç** ile içe aktar.

Kamera ayarlarında İngilizce metni gösterebilir ve okuma alanını sıfırlayabilirsin. Yatay ve dikey okuma alanları ayrı kaydolur. Kamera görüntüsü telefon üzerinde işlenir ve kayıt yapılmaz. **Duraklat** veya uygulamadan ayrılmak kamerayı kapatır.

## Çeviri akışı

CameraX yalnızca güncel kareleri analize verir. Cihazdaki ML Kit metni ve görüntüdeki konumunu okur. Sistem art arda karelerde görülen satır için önce GTA 6 Türkçe paketinde arama yapar. Yaklaşık eşleşmeyi uzun altyazı satırlarında dener. Okuma alanı veya mod değiştiğinde ya da yeni bir satır doğrulandığında eski çeviri istekleri geçerliliğini yitirir.

Paket bulunmadığında uygulamadaki Töz-Çevir-1 modeli, oyun terimleri ve önceki repliğin bağlamıyla Türkçe üretir. Çıkışta soru, olumsuz komut, yön, sayı ve bilinen karakter adları denetlenir. GTA 6 Türkçe paketindeki eşleşmeler, aynı paket kullanıldığında hazır GameTranslator çevirisine karşılık gelir. Diğer replikler için kalite ve hız, tanınan metne ve telefonun performansına bağlıdır. [GameTranslator v1.9.4](https://gitlab.com/sefflex/GameTranslator/-/releases/v1.9.4) · [GTA 6 metin arşivi](https://github.com/psviethoa/gta6-text-en)

## Derleme

Tam ARM64 sürümü, deponun Android iş akışındaki Flutter, Android SDK, NDK ve sabitlenmiş model sürümleriyle derlenir. Birim testleri için `:app:testDebugUnitTest`, statik analiz için `:app:lintDebug`, imzasız sürüm için `:app:assembleRelease` çalıştırılır. [Android derleme iş akışı](../../.github/workflows/android.yml)
