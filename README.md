<div align="center">
  <img src="app/src/main/res/drawable-nodpi/connection_cover.webp" width="900" alt="Gece ışıkları altında sahil şehri">
  <br><br>
  <img src="app/src/main/res/drawable-nodpi/brand_mark.webp" width="68" height="68" alt="">
  <h1>DraBornTranslate</h1>
  <p><strong>PlayStation oyunlarını Türkçe oku.</strong><br>Canlı altyazı, oyun içi metin çevirisi ve PS App yakalamaları.</p>
  <a href="https://github.com/DrabornEagle/DraBornTranslate/releases/download/v0.7.33/DraBornTranslate-v0.7.33-Android-arm64.apk"><img src="https://img.shields.io/badge/ANDROID-v0.7.33%20APK-74F0D0?style=for-the-badge&amp;logo=android&amp;logoColor=74F0D0&amp;labelColor=161529" alt="v0.7.33 imzalı APK’yı indir"></a>
  <a href="docs/KURULUM.md"><img src="https://img.shields.io/badge/KURULUM-REHBER%C4%B0-BDA5FF?style=for-the-badge&amp;labelColor=161529" alt="Kurulum rehberi"></a>
  <a href="https://github.com/DrabornEagle/DraBornTranslate/releases/tag/v0.7.33"><img src="https://img.shields.io/badge/S%C3%9CR%C3%9CM-NOTLARI-FFB59B?style=for-the-badge&amp;labelColor=161529" alt="v0.7.33 sürüm notları"></a>
  <p><sub>İmzalı APK · Android 10+ · ARM64</sub></p>
</div>

## Portal için Canlı Kamera Çevirisi

**Ana ekran → Canlı Kamera Çevirisi** yolunu izle ve telefonun arka kamerasını Portal’a tut. GTA 6’da İngilizce altyazıları aç. **Altyazı** modu konuşmaları Türkçe gösterir. **Ekran metni** modu görev, menü ve telefon yazılarının Türkçesini kamera görüntüsüne yerleştirir.

Yatayda **Canlı Kamera Çevirisi** başlığı, **Kontroller** düğmesinin solundadır. **Odakla**, **Alan seç** ve **Parlaklık** düğmeleri Kontroller’in sağındadır. Dikeyde **Dar açı** ve **Geniş açı** daha küçük kamera düğmeleridir. Türkçe altyazıda konuşmacıların adları renkli gösterilir.

**Sahne algılama** yatayda **Kontroller**, dikeyde üç nokta menüsünden açılır. Arama sırasında **Sahne Aranıyor** yazısı görünür. Arşivde eşleşen İngilizce altyazı bulunduğunda panelde görevin adı görünür. Başlangıç ve bitiş kodları yüklüyse Türkçe altyazı o sahne içinde kamera görüntüsünden bağımsız devam eder. Kodları eksik sinematikler için üç nokta menüsünde **Tahmini sinematik takibi** de bulunur. [Sahne zaman paketi biçimi](packs/gta-6/README.md#kamera-sahne-zaman-paketi)

## Portal için Canlı Ses Çevirisi

**Ana ekran → Canlı Ses Çevirisi** üzerinden **Normal Çeviri** veya **GTA 6-Özel Çeviri** modunu seçip **Canlı Çeviriyi Başlat** düğmesine dokun. Uygulama, telefonun dahili mikrofonundan gelen İngilizce konuşmayı cihazda tanır ve Canlı Kamera Çevirisi’ndeki Töz motoruyla Türkçe altyazıya dönüştürür.

**GTA 6-Özel Çeviri** modu, duyulan repliği görev arşiviyle eşleştirir. Güvenilir bir eşleşme bulunduğunda görev adı ve arşivdeki Türkçe replik görünür. Arşivde karşılığı bulunmayan replikler Töz’e gönderilir.

Ses ve kamera aynı bağlamsal altyazı çevirisini kullanır. Ses modu, şüpheli İngilizce replikleri telefondaki ikinci tanıma modeliyle kontrol eder. Hızlı diyaloglarda sıra uzarsa uygulama en güncel repliğe geçebilir.

## PS App klip çevirisi

PS App’te telefona indirdiğin klipler **Yakalamalar → Klipler** bölümünde açılır. **Otomatik çeviri** açıkken klip sesi ve seçili video alanları cihazda Türkçeye çevrilir.

- **Altyazı ayarları** boyutu, yazı ve arka plan renklerini, saydamlığı ve konumu kaydeder. Altyazıyı ekranda sürükleyebilir ve videoya dokunarak yatay tam ekrana geçebilirsin.
- Oynatıcıdaki **Altyazı + Lens** menüsünden iki çeviri katmanını birlikte veya ayrı ayrı açabilirsin. **Alanları seç** ile görev, bildirim veya telefon yazılarının videoda nerede okunacağını belirle.
- **Yakalamalar → Seç → Sil** ile seçtiğin fotoğrafları ve klipleri kaldırabilirsin.

[Kaynak dosyaları ve derleme](releases/v0.7.21/README.md)

## GTA 6 profili

**Portal’a bağlan → Oyun profili → GTA 6** yoluyla altyazı, görev, ipucu, mesaj bildirimi ve oyun içi telefon alanlarını otomatik seç. Telefon paneli için sohbet balonlarını veya sade görünümü seçebilirsin. Çevirileri Portal panelinde de görmek için **Telefon ve Portal paneli** çıkışını seç.

GTA 6 canlı altyazı paketi ilk altyazıdan itibaren önceliklidir. Aynı repliğin bozuk okunan bir karesi pakette bulunamadığında ekrandaki doğru çeviri korunur.

**Capiche · Türkçe dublaj** GTA 6 profilinden ve konsol ayarlarından açılır. Konsolun ham oyun görüntüsü aynı ağdaki bilgisayarda bir tarayıcı penceresine aktarılabilir. Dublajı Capiche’nin masaüstü sayfası yürütür. Duraklatma menüsündeki sol liste oyuna dönünce ilk yeni okumada kapanır. [Capiche kurulum adımları](docs/KURULUM.md#capiche-ile-t%C3%BCrk%C3%A7e-dublaj)

## GTA 6 Görev Ara/Oku

v0.7.24, yayımlanan v0.7.21’in 204 görevlik kataloğunu, konuşma arşivini, görev simgelerini ve bölüm filtrelerini kullanır. Görev Ara/Oku, görevleri Türkçe ve İngilizce ad, harita başlığı ve teknik kodla bulur. **Meet Raul’s Crew** araması **Credit Check** görevini açar.

**Görev Metinleri → Konuşmalar**, kayıtlarla eşleştirilen sahneleri görev akışıyla gösterir. Sahne türü, karakter adı ve sahne görselleri ilgili metnin yanında yer alır. **Sahnelere göre** ve **Hızlı Oku** aynı sırayı kullanır. **Daha Fazla Oku** sıradaki replikleri açar. Görev Detayı başlığının sağındaki ok sayfanın başına döner. [Görev akışı kaynakları](releases/v0.7.13/README.md)

## Uygulamadan · v0.5.5

<table>
  <tr>
    <th>Ana ekran</th>
    <th>PlayStation Portal</th>
  </tr>
  <tr>
    <td align="center"><a href="docs/media/v0.5.5-ana-ekran.webp"><img src="docs/media/v0.5.5-ana-ekran.webp" width="270" alt="DraBornTranslate ana ekranı ve bağlantı seçenekleri"></a></td>
    <td align="center"><a href="docs/media/v0.5.5-portal.webp"><img src="docs/media/v0.5.5-portal.webp" width="270" alt="PlayStation Portal yayın ve çeviri ekranı"></a></td>
  </tr>
</table>

## Oyun görüntüsünü bağla

| Oynadığın yer | Ana ekrandaki seçenek | Çeviri |
| --- | --- | --- |
| PS5 ve TV | **PS5 ve TV’ye bağlan** | Telefon ya da aynı ağdaki TV tarayıcısı |
| PlayStation Portal | **Portal’a bağlan** | PlayStation App yayını, telefon ya da desteklenen Portal yan paneli |
| PlayStation Portal veya TV | **Canlı Kamera Çevirisi** | Arka kamerayla okunan Türkçe altyazı ve ekran metni |
| Telefondaki PS Remote Play | **Telefonda oyna** | Oyun görüntüsünün üzerinde altyazı |

- **Canlı altyazı** oyun metnini telefonda okur ve Türkçeye çevirir. **Oyun paketleri → GTA 6 altyazı paketini indir** yoluyla GTA 6 canlı altyazı paketini ekleyebilirsin. Pakete uyan satırlar yerel tablodan, diğer metinler cihazdaki Töz-Çevir modelinden gelir.
- **Görsel Çeviri** görüntüde seçtiğin alanın Türkçesini kareye yerleştirir. Kareyi tam ekranda yakınlaştırabilir ve orijinal görüntüye geçebilirsin.
- **Güncel oyun karesini al** açık oturumdaki son kareyi getirir. Kare yoksa görüntü kaynağını seçebilirsin. Kayıtlı fotoğraflar ve klipler **Yakalamalar** bölümünden açılır.
- **Yakalamalar** PS App’ten indirilen fotoğraf ve klipleri listeler. **Paylaş → DraBornTranslate** ile bir yakalamayı doğrudan açabilir, klipte çevrilecek kareyi seçebilirsin.

## İndir ve kur

1. [DraBornTranslate v0.7.33 imzalı APK’yı indir](https://github.com/DrabornEagle/DraBornTranslate/releases/download/v0.7.33/DraBornTranslate-v0.7.33-Android-arm64.apk).
2. APK’yı Android telefonunda aç. Önceki v5 serisi kurulumunun üzerine yükleyebilirsin.
3. Portal ekranını kamerayla okumak için **Canlı Kamera Çevirisi** seçeneğini aç. [PS5, Portal ve Remote Play kurulum adımları](docs/KURULUM.md).

## Derleme ve kaynaklar

[Android derlemesi](https://github.com/DrabornEagle/DraBornTranslate/actions/workflows/android.yml) · [İmzalanabilir APK derleme adımları](releases/v0.7.24/README.md#imzalanabilir-apk-derlemesi) · [Çeviri bileşeni eşitleme](https://github.com/DrabornEagle/DraBornTranslate/actions/workflows/translation-sync.yml)
