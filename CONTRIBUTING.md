# Katkıda Bulunma Rehberi

Özellik fikirleri, hata bildirimleri ve pull request'ler her zaman memnuniyetle karşılanır.

Kaynak haritası, hedef uygulama sınırları ve yama geliştirme akışı için [uygulama ve yama geliştirme haritasına](concepts/patch-development.md) bakabilirsiniz.

## Hata Bildirimi Açma

Bir hata bildirimi açarken lütfen şu bilgileri ekleyin:

- TikTok paket adı ve sürümü (ör. `com.zhiliaoapp.musically` 48.2.3)
- Morphe Manager sürümü ve Hushfeed paket sürümü
- Ayarlar yaması dahil seçilen tüm yamalar
- Etkilenen alan (Akış, Gelen Kutusu, Yorumlar, İndirilenler vb.)
- Beklenen ve gerçekleşen davranış
- Adım adım yeniden üretme adımları
- Görsel veya çökme sorunlarında tanılama raporu ya da ekran görüntüsü

Tanılama araçları bölümünden gizlenmiş (redacted) tanılama raporunu dışa aktarabilirsiniz. Raporları paylaşmadan önce özel mesaj veya hesap bilgisi içermediğinden emin olun.

## Yerelleştirme ve Ayarlar

- Uygulama içi ayar çevirileri `extensions/tiktok/src/main/l10n/` altındadır (`tr.tsv` Türkçe tablodur). Tabloda değişiklik yaptıktan sonra `python3 scripts/gen-l10n.py` çalıştırılmalıdır.
- Morphe seçenekleri ve varsayılan ayar eşlemeleri `patches/settings-defaults-owners.json`, `patches/src/main/resources/settings-defaults.json` ve `patches/src/main/resources/settings-defaults-tr.json` dosyalarında tutulur.
- Morphe yama kataloğunu (`patches-list.json`) güncellemek için `./gradlew :patches:generatePatchesList` komutu kullanılır.

## Kaynak Bildirimleri

Bir dosyayı değiştirirken veya taşırken mevcut tüm telif hakkı, lisans, yazar ve kaynak kökeni (`Forked from:`) bildirimlerini koruyun. Kaynak kodu testleri (`SourceNoticeTest`) her dosyanın başında bir köken bildirimi bulunmasını zorunlu kılar.
