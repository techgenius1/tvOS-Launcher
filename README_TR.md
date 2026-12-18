# tvOS Launcher (`v2.5.0`)

> 🇬🇧 **For English documentation and setup guide:** **[README.md (English)](README.md)**  
> 📦 **En Son APK İndir (`v2.5.0`):** **[GitHub Releases](https://github.com/techgenius1/tvOS-Launcher/releases/latest)**

![tvOS Launcher Afiş](screenshots_tr/Header_TR.jpg)

Android TV ve Google TV cihazlar için hiçbir üçüncü parti çalışma zamanı (runtime) kütüphanesi kullanılmadan **%100 saf Java** ile geliştirilmiş, hızlı ve ultra hafif **tvOS 26 & macOS** tasarımlı ana ekran başlatıcısı (**20 tam dil ile ~7.0 MB APK boyutu, arka planda `%0.0` CPU kullanımı ve önbelleğe alınmış Liquid Glass**). **Android 6.0 (API 23)** cihazlardan **Android 14+** televizyonlara ve **1 GB RAM'li** TV kutularına kadar akıcı çalışırken; **boyutlandırılabilir çok satırlı macOS Liquid Glass Dock (`%50–%150`, `1–3 satır`) ve tvOS 26 şeffaf Liquid Glass Klasik Dock**, **Uygulama Kilidi ve Profil PIN Kilidi (Açılışta Kilit + Liquid Glass Tuş Takımı)**, **Bildirim Paneli ve 1×4 Medya Kontrolleri Destekli Ana Ekran Hızlı Ayarları**, **Sistem Geneli Tüm Uygulamalar Katmanı**, **macOS 26 tarzı Uygulama Arşivi (`Diğer Uygulamalar`)**, **Yerel Liquid Glass Evrensel Arama ve Sistem Geneli Arama Katmanı**, **Özel Ön Plan Derinlik Katmanlı Gece Sahneleri (Büyük veya Küçük Saat)**, **12 Etkileşimli Ana Ekran Widget'ı** (**Bellek Temizliği**, **Vizyondakiler**, **Notlar ve Takvim**, **Günün Ayeti**, **Namaz Vakitleri**, **Futbol**, **Kriket**, **Canlı Haberler**), **Maksimum Doğal Çözünürlük Destekli Özel Duvar Kağıtları**, **Uygulama Simgesi ve İsim Özelleştirme**, **Otomatik GitHub Güncellemeleri**, **CleanYourTV Debloat Aracı**, **Çift Modlu Yerel ADB (Güvenli Mod & Android 11+ ADB Wi-Fi TLS/SPAKE2)**, **Son Uygulamalar Değiştiricisi**, **ScanCode Destekli Kumanda Tuş Atayıcı** ve **Tek Tıkla Windows TV Yükleyicisi** özelliklerini sunar.

---

## ✨ Öne Çıkan Özellikler

- **Yerel Liquid Glass Evrensel Arama & Ana Ekran Arama Kısayolu**
  - *Diğer Uygulamalar* penceresiyle uyumlu, ortalanmış macOS 26 tarzı Liquid Glass **Arama** arayüzü; sesli dikte ve klavye desteğiyle birlikte.
  - **Film ve Dizi** sonuçlarını yalnızca TV'nizde yüklü yayın uygulamalarına ve etkin bölgenize göre filtreler; yüklü uygulamalarda hızlı arama (**Uygulamalarda Ara**) ve **Uygulama İçi Sonuçlar** sunar.
  - Ana ekranda Hava Durumu ve Denetim Paneli butonlarının yanında isteğe bağlı kapatılabilir **Arama kısayolu** (**Ayarlar → Ana Ekran Widget'ları / Hızlı ve Ana Ekran**).

- **Ana Ekran Widget Paneli (12 Etkileşimli ve Özelleştirilebilir Widget)**
  - Yerel Liquid Glass detay pencerelerine sahip yatay kaydırılabilir widget kartları görüntüler (herhangi bir widget üzerinde **OK tuşuna basılı tutarak** doğrudan Ana Ekrandan **Taşıyabilir** veya **Devre Dışı Bırakabilirsiniz**):
    - 🧠 **Bellek Temizliği**: Dairesel yüzde halkası ve kullanılan/toplam bellek göstergesi ile Son Uygulamalarla eşzamanlı tek tuş bellek temizliği.
    - 🎥 **Vizyondakiler**: Güncel sinema filmleri, afişler, IMDb puanları ve dahili tam ekran fragman oynatıcısı.
    - 📝 **Notlar ve Takvim**: Hızlı TV notları ve yerel / iCal / cihaz takvim etkinlikleri (`vi` dili seçiliyken Vietnam Ay Takvimi desteğiyle).
    - 📖 **Günün Ayeti**: Widget satırında yer alan ve gece yarısı/açılışta yenilenen günlük ayet widget'ı (Namaz Vakitleri ile birlikte varsayılan olarak kapalıdır, Ayarlardan açılabilir).
    - 🕌 **Namaz Vakitleri**: Günlük namaz vakitleri, sonraki vakte canlı geri sayım, 10 hesaplama yöntemi ve **Ülke/Şehir seçici** veya **Hava Durumu konumuyla otomatik eşitleme** (varsayılan olarak kapalıdır, Kurulum veya Ayarlardan açılabilir).
    - ⚽ **Etkileşimli Futbol Maçları**: Tüm lig ve turnuvalardaki yaklaşan ve canlı maçlar, çift takım logosu ve Sol/Sağ tuşlarıyla gezinme.
    - 🎬 **Çok İzlenenler**: JustWatch altyapısıyla arayüz diliniz veya seçtiğiniz ülkelere göre popüler film ve diziler.
    - ⛅ **Hava Durumu**: Anlık sıcaklık, hava durumu ikonu, konum ve bugün/yarın tahmini.
    - 🏏 **Canlı Kriket Skorları**: Uluslararası ve lig kriket maçlarının anlık skorları.
    - 📰 **Canlı Haberler**: Güncel son dakika başlıkları ve **Ülke seçici** (`VN:vi` dahil, varsayılan olarak arayüz dilinizle eşitlenir).
    - 🍿 **En İyi Film ve Diziler**: En yüksek puanlı popüler film ve dizi önerileri.
  - Hem **Gece Sahneleri** hem de **Klasik Görünüm** ile tam uyumludur.

- **Uygulama Kilidi, Profil PIN Kilidi ve Açılış Kilidi (Liquid Glass Tuş Takımı)**
  - **Uygulama Kilidi (`Ayarlar → Uygulamalar → Uygulama Kilidi`)**: 4 haneli PIN belirleyip seçtiğiniz uygulamaları Ana Ekran, Dock, Son Uygulamalar, Tüm Uygulamalar Katmanı, Arama ve Bildirimler dahil her yerde koruma altına alın.
  - **Profil PIN ve Açılış Kilidi**: İlk Kurulumda isteğe bağlı veya **Ayarlar → Kişiler** bölümünden her profil için 4 haneli PIN ayarlayın. PIN'li profiller hem Klasik hem Gece Sahneleri modunda cihaz açılışında/yeniden başlatmada ve profil değiştirirken bulanık **Liquid Glass** tuş takımıyla PIN sorar (normal kullanımda veya uyku sonrası tekrar sormaz).

- **Çift Görünüm Modu (`Gece Sahneleri` & `Klasik`) + Çok Satırlı Dock**
  - **Gece Sahneleri (Night Scenes)**: Dağ ve manzara katmanlarının arkasında duran dev cam saat veya sol üstte **Küçük Saat** seçeneği, **Özel Ön Plan PNG Derinlik Katmanı** desteği, canlı hava durumu ve dinamik boyutlanan **macOS Liquid Glass Dock (`%50` – `%150`, `1–3 satır`)**.
  - **macOS 26 Uygulama Arşivi, Sistem Geneli Tüm Uygulamalar Katmanı & Gizli Uygulamalar**: **Düğme Eşleyici** ile her ekranın üzerinde bulanık veya şeffaf cam olarak açılabilen **Tüm Uygulamalar Katmanı** (gizli uygulamalar hariç tüm uygulamaları gösterir). Herhangi bir uygulamada **OK basılı tutarak** yeniden adlandırabilir, simgesini değiştirebilir, taşıyabilir veya gizleyebilirsiniz.
  - **Klasik Görünüm (tvOS 26 Şeffaf Liquid Glass Dock)**: Orijinal tvOS 26 tarzı `15dp` yuvarlatılmış kutucuklar, `24dp` boşluk, eşmerkezli `29dp` optik kırılmalı şeffaf Liquid Glass dock, isteğe bağlı **Kompakt Kare Dock** görünümü ve `Sol / Orta / Sağ` hizalamalı **Büyük Cam Saat**.

- **Gelişmiş Özel Duvar Kağıdı Motoru (`1–60 Dakika` & Maksimum Doğal Çözünürlük Seçeneği)**
  - Yerel görseller, klasörden rastgele karıştırma ve Reddit duvar kağıtları; ek olarak **Görünüm ve Sahneler** ayarlarından seçilebilen **Maksimum Doğal Çözünürlük** desteği.

- **Tüm Medya Uygulamaları İçin Evrensel İzlemeye Devam Et (Varsayılan Açık)**
  - Kurulumdan itibaren varsayılan olarak açıktır; YouTube, SmartTube, Netflix, Prime Video, Disney+, Apple TV+, HBO Max, Stremio, Nuvio, Lampa ve TV kanallarıyla tam entegre çalışır.

- **Bağımsız TV Girişleri (Inputs) Paneli & Giriş Yöneticisi (`Ayarlar → Denetim Paneli → Girişler`)**
  - Kumanda Tuş Atayıcı veya Denetim Panelinden açılabilen cam tasarımlı giriş paneli.
  - **Giriş Yöneticisi**: Kullanmadığınız HDMI/TV girişlerini gizleyebilir veya her girişe özel isim verebilirsiniz.

- **Caffeine Modu (`Ayarlar → Gelişmiş`)**
  - Android'in boşta kalma (idle) modunu reddeder ve Android TV'nin otomatik Ortam Modu'nun / ekran koruyucusunun devreye girmesini önleyerek TV'nizi uyanık tutar.

- **Evrensel Cam Denetim Paneli (`Hızlı Ayarlar`), Bildirim Paneli & 1×4 Medya Kontrolleri**
  - Ana ekrandan veya herhangi bir uygulamanın üzerindeyken **Bulanık** veya **Şeffaf** arka plan moduyla, dikey ortalanmış hizalamayla ve en üst satırdan **Yukarı** basıldığında en alt satıra döngüsel geçişle açılır.
  - **Bildirim Paneli (Ana Ekran Hızlı Ayarları)**: Hızlı Ayarların sol yanında aktif TV bildirimlerini görüntüleyin, odaklı bildirimin üzerindeyken tekrar **Sol** tuşuna basarak kaydırıp silin veya başlık yanındaki ayar simgesinden **Bildirimlerde Gizlenecek Uygulamalar** menüsüne ulaşın.
  - **1×4 Medya Kontrol Widget'ı**: Arka planda medya çalarken hem Ana Ekran hem Katman Denetim Panelinde Hava Durumu altında otomatik görünür; albüm kapağı, parça adı ve önce **Oynat/Duraklat** odaklı kontrol butonları (`|<`, `||`, `>|`) sunar. Hem Bildirim Paneli hem Medya Kontrolleri **Ayarlar → Denetim Paneli** altından açılıp kapatılabilir.
  - Orijinal **Apple TV Arayüz Ses Efektleri**, dairesel **RAM / Son Uygulamalar** kutucuğu, özelleştirilebilir **Güç Kutucuğu**, **Genişletilmiş Hava Durumu**, **Girişler**, **Tuş Atayıcı**, **Ayarlar** ve **Arama** kısayollarını içerir.

- **Son Uygulamalar Değiştiricisi (Recent Apps Switcher) & RAM Temizleyici**
  - Atanmış kumanda tuşuyla veya Denetim Panelindeki **RAM** kutucuğuna basılı tutarak açılır; özelleştirilmiş uygulama adları ve özel simgelerle tam eşitlenmiştir, pürüzsüz kart kapanış animasyonu, **Yukarı (DPAD UP)** ile tekil uygulama kapatma, **Tümünü Kapat** ve bellek temizlemede ön plan uygulaması koruması içerir.

- **Çoklu Basış Kumanda Tuş Atayıcı, ScanCode Desteği & 3 Modlu Ses Tuşu Düzeltmesi**
  - Kullanıcı kilidi açıldıktan sonra çalışan Erişilebilirlik Servisi ile kumandadaki tuşlara **Tek Basış (1x)**, **Çift Basış (2x)** ve **Üçlü Basış (3x)** için bağımsız görevler veya **Tuş Kodu Gönder** atayabilirsiniz. Keep Alive, etkin ama bağlanmamış servisi yeniden bağlayabilir.
  - **Donanım ScanCode Desteği & Bluetooth Kumanda Uyumluluğu**: Aynı Android keyCode değerini paylaşan farklı tuşları (ör. Philips TV'lerde `#602` keyCode gönderen *Kaynaklar* `scanCode 757` ve *Ayarlar* `scanCode 641` tuşlarını) birbirinden ayırır; oyun kolu (gamepad) tuşlarını ve klavye yön tuşu basılı tutma hareketlerini Bluetooth kumandaları engellemeden doğrudan geçirir.
  - **Ana Ekran Tuşu Düzeltmesi & Gecikmesiz Açılış**: Açılış ve kullanıcı kilidi açıldıktan sonra tvOS Launcher'ı OEM başlatıcıyı beklemeden ekrana getirir.
  - **Evrensel Ses Tuşu Basılı Tutma Düzeltmesi**: Standart, HY320 Projeksiyon ve Onn TV Box modlarıyla hem Güvenli Modda hem Kalıcı ADB Modunda çalışır.

- **CleanYourTV (Beta) — Bilgisayar Gerektirmeyen Dahili Debloat Aracı & Kaldırma Yardımcısı (`Ayarlar → Gelişmiş`)**
  - **[CleanYourTV](https://github.com/Gathin23/cleanyourtv)** son sürüm paketini isteğe bağlı olarak `Download/cleanyourtv` klasörüne indirir, canlı ilerleme penceresiyle çıkartır ve TV modelinizi seçtikten sonra gereksiz diğer model dosyalarını temizleyerek depolama alanı tasarrufu sağlar.
  - **Sistem Başlatıcılarını Devre Dışı Bırakma & Manuel Debloat**: Stok başlatıcıları (*Google TV Home, Android TV Home, TCL, Philips, Xiaomi, Sony, Amlogic/Droidlogic*) güvenlik uyarılarıyla yönetme.
  - **Güvenli Kaldırma Yardımcısı (`tvOS Launcher'ı Kaldır`)**: Gelişmiş ayarlarda yer alan kaldırma seçeneği; kaldırılmadan önce debloat edilen uygulamaları ve devre dışı bırakılan başlatıcıları geri yüklemeyi teklif eder, özel izinleri temizler ve Android uygulama kaldırma ekranına yönlendirir.

- **Ayarları Yedekleme ve Geri Yükleme (`Ayarlar → Sistem / Hakkında / Hızlı ve Ana Ekran`)**
  - Tüm başlatıcı tercihleri, dock sıralaması, özel uygulama isimleri ve simgeleri tek dokunuşla `Download/tvos-launcher-settings.json` dosyasına yedeklenebilir ve geri yüklenebilir.

- **Uygulama Simgesi Değiştirici & Simge Düzenleyici (`JPG / PNG / ICO`)**
  - İstediğiniz uygulamaya basılı tutarak simgesini değiştirebilir; dahili simge düzenleyici ile renk, boyut ve konumunu özelleştirebilirsiniz.

- **Otomatik ve Manuel GitHub Güncellemeleri (`Ayarlar → Güncellemeler`)**
  - Güncellemeleri `Download/tvOSLauncherUpdates` klasörüne indirir (aynı sürümü tekrar indirmez), Kalıcı ADB Modunda arka planda otomatik olarak (`pm install -r`), Güvenli Modda ise paket yükleyici ile kurar ve güncelleme sonrası ilk açılışta kurulum dosyalarını otomatik temizler.

- **Dinamik Port Algılamalı Çift Modlu Güvenli Yerel ADB ve Android 11+ ADB Wi-Fi (TLS/SPAKE2)**
  - Yerel ADB portunu (`5555`, `5070`, `adb.tcp.port`) otomatik bulur ve bağlanır; port `5555`'i kapalı **Android 11–14+ Google TV** cihazlar içinse BoringSSL uyumlu TLS 1.3 + SPAKE2 **Kablosuz Hata Ayıklama (ADB Wi-Fi)** eşleştirme desteği sunar.
  - **Güvenli Mod (Varsayılan & Önerilen)**: İzinleri tek seferde verip ağ ADB portunu hemen kapatır.
  - **Kalıcı ADB Modu**: Çalışma zamanında debloat, Son Uygulamalar yönetimi ve sessiz otomatik güncellemeler için portu açık tutar.

- **Dil Desteği (İbranice ve Arapça İçin Tam Sağdan Sola Arayüz Desteği)**
  - **Türkçe, İngilizce, Azerbaycan dili (Azərbaycan dili), İsveççe, Korece (한국어), İbranice (עברית), Almanca, Fransızca, İspanyolca, İtalyanca, Rusça, Lehçe, Portekizce, Brezilya Portekizcesi (Português do Brasil), Arapça, Hintçe, Japonca, Çince ve Vietnamca (Tiếng Việt)** dillerinde yerelleştirilmiş arayüz.

- **Çoklu Kullanıcı Profilleri & Canlı Hava Durumu**
  - 3'e kadar bağımsız kullanıcı profili ve API anahtarı gerektirmeyen 5 günlük hava durumu tahmini.

- **Ultra Hafif ve Hızlı (Android 6.0 – Android 14+)**
  - Saf Android SDK Java — Gradle yok, Kotlin yok, AndroidX yükü yok. Önbelleğe alınmış Liquid Glass yüzeyleri, yerinde widget güncellemeleri, yanıp sönmeyen Ana Ekran geçişi ve **Android 6.0 (API 23)** ile **Android 14+** arası tam uyumluluk.

---

## 📸 Ekran Görüntüleri

### Ana Ekran, Denetim Paneli ve Son Uygulamalar Değiştiricisi

| Gece Sahneleri Ana Ekranı & macOS Cam Dock | Cam Denetim Paneli (Control Panel) |
| :---: | :---: |
| ![Ana Ekran](screenshots_tr/Home.png) | ![Denetim Paneli](screenshots_tr/controlpanel.png) |

| Son Uygulamalar Değiştiricisi & RAM Temizleyici |
| :---: |
| ![Son Uygulamalar](screenshots_tr/Recent%20apps.png) |

---

### İlk Kurulum Sihirbazı

| 1. Hoş Geldiniz & Dil Seçimi | 2. Profil & Avatar Kurulumu |
| :---: | :---: |
| ![Hoş Geldiniz](screenshots_tr/Welcome.png) | ![Profil Kurulumu](screenshots_tr/User.png) |

| 3. Görünüm Modu (`Gece Sahneleri` / `Klasik`) | 4. Hava Durumu & Konum |
| :---: | :---: |
| ![Görünüm Kurulumu](screenshots_tr/Apperance.png) | ![Hava Durumu Kurulumu](screenshots_tr/Weather.png) |

| 5. Kolay Kurulum (Otomatik ADB) ve Manuel İzinler | 6. Kumanda Tuş Atayıcı Kurulumu (`1x / 2x / 3x`) |
| :---: | :---: |
| ![Kurulumu Tamamla](screenshots_tr/Setup.png) | ![Tuş Atayıcı Kurulumu](screenshots_tr/buttonmapper.png) |

---

### Ana Ekran Ayarları

| Görünüm & Sahneler (`Dock Boyutu %50–%150`) | Denetim Paneli (`Hızlı Ayarlar`) |
| :---: | :---: |
| ![Ayarlar - Görünüm ve Sahneler](screenshots_tr/Setting1.png) | ![Ayarlar - Denetim Paneli](screenshots_tr/Setting2.png) |

| Düğme Eşleyici (`1x / 2x / 3x` & Home Tuşu Düzeltmesi) | Gelişmiş, ADB Durumu & İzin Kontrolü (`5 / 5`) |
| :---: | :---: |
| ![Ayarlar - Düğme Eşleyici](screenshots_tr/Setting3.png) | ![Ayarlar - Gelişmiş ve ADB](screenshots_tr/Setting4.png) |

| CleanYourTV — Sistem Başlatıcılarını Devre Dışı Bırak | Otomatik ve Manuel GitHub Güncellemeleri |
| :---: | :---: |
| ![Ayarlar - Sistem Başlatıcılarını Devre Dışı Bırak](screenshots_tr/Setting5.png) | ![Ayarlar - Güncellemeler](screenshots_tr/Setting6.png) |

---

## 🚀 Hızlı Başlangıç (Derleme & Kurulum)

### Gereksinimler
- **JDK 17+** (`javac`, `jar`)
- **Android SDK** (`build-tools;34.0.0` ve `platforms;android-34`)

### Windows'ta Derleme (PowerShell)
```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
# Çıktı APK -> build\tvos-launcher-debug.apk
```

### macOS / Linux'ta Derleme
```sh
./build.sh
# Çıktı APK -> build/tvos-launcher-debug.apk
```

### Tek Tıkla Windows TV Yükleyicisi
Wi-Fi üzerinden TV'leri (`5555` / `5070`) otomatik bulmak, uyumluluğu doğrulamak ve APK'yı kurup varsayılan ana ekran yapmak için [`tools/windows-installer/Install-tvOS-TV.cmd`](tools/windows-installer/Install-tvOS-TV.cmd) dosyasına çift tıklayabilirsiniz (temiz kaldırma için [`Uninstall-tvOS-TV.cmd`](tools/windows-installer/Uninstall-tvOS-TV.cmd)).

### ADB ile Kurulum
```sh
adb connect <tv-ip>:5555
adb install -r build/tvos-launcher-debug.apk
adb shell am start -n pt.oficinaos.tvlauncher/com.techgenius.tvoslauncher.MainActivity
```

---

## 📋 Sistem Gereksinimleri

- **Android TV / Google TV 6.0+ (API 23+)**

---

## 🙌 Teşekkürler & Katkıda Bulunan Projeler

**tvOS Launcher** projesine ilham veren ve katkıda bulunan açık kaynak projelere teşekkürler:

- **[Hume Launcher](https://github.com/petrobot-admin/hume-launcher)** ([@petrobot-admin](https://github.com/petrobot-admin)) — Sıfır bağımlılıklı Android TV Java mimarisi, Klasik ana ekran düzeni ve sistem entegrasyonları için temel yapı.
- **[Couch TV](https://github.com/Seagey/couch-tv)** ([@Seagey](https://github.com/Seagey)) — Gece Sahneleri derinlikli duvar kağıtları, dev cam saat ve cam efektli Ayarlar arayüzü tasarımı.
- **[CleanYourTV](https://github.com/Gathin23/cleanyourtv)** ([@Gathin23](https://github.com/Gathin23)) — Dahili CleanYourTV (Beta) aracına güç veren topluluk tarafından hazırlanmış Android TV / Google TV debloat profilleri (`examples/`).
- **Inter Yazı Tipi** (SIL Open Font License 1.1) & **Project Nayuki QR Kod Üretici** (MIT Lisansı).
- Hava durumu verileri: **Open-Meteo**, **MET Norway** ve **wttr.in**.

---

## 📄 Lisans

**Apache License 2.0** kapsamında lisanslanmıştır — ayrıntılar için [LICENSE](LICENSE) ve [NOTICE](NOTICE) dosyalarına göz atabilirsiniz.
