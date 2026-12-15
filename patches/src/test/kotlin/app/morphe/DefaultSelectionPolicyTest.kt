package app.morphe

import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Morphe Manager's simple mode picks every patch in the default selection, so that is where a
 * patch belongs unless there is a reason a reader should choose it on purpose.
 *
 * <p>A patch in the default selection has to leave TikTok as it ships until the reader turns a
 * switch on, and including it can't break installing, updating, signing in or the region. The
 * switches that already started on when 0.69.0 recommended their patches (Remove feed ads, Show
 * the progress bar and a few more) keep doing so, and their README rows say "On by default". The
 * rest are named here with the reason they stay out, so leaving a new patch out of the default
 * is a decision someone wrote down rather than an accident of its declaration.
 */
class DefaultSelectionPolicyTest {
    private val keptOut = mapOf(
        "Vurgu rengi" to "yama sırasında TikTok'un vurgu rengi kaynaklarını değiştirir ve geri alma anahtarı yoktur",
        "P2P video aktarımını engelle" to "yama sırasında aktarım dosyalarını APK'dan çıkarır",
        "Uygulama adını değiştir" to "Android'in uygulama için gösterdiği adı değiştirir",
        "Özel başlatıcı simgesi" to "başlatıcı simgesini değiştirir",
        "Özellik Kapısı Kaydedici" to "TikTok'un özellik kapılarını okumak için geliştirici aracıdır",
        "Play Store güncelleme teklifini gizle" to "sürüm kodunu yükseltir, bu yüzden daha düşük kodlu sürüm üzerine kurulamaz",
        "Risk kontrolü CAPTCHA'sını gizle" to "TikTok'un hesap doğrulama yolu üzerinde yer alır",
        "Mağaza uygulaması gibi görün" to "TikTok'un imza ve yükleyici kontrollerine mağaza uygulaması gibi yanıt verir",
        "Ağ isteği raporu" to "her API isteğini sayan anahtarsız bir araştırma aracıdır",
        "Bölge sahteciliği" to "giriş dahil her yerel ayar ve saat dilimi okumasını değiştirir; mağaza bölgesi anahtarı deneyseldir",
        "CANLI ekstralarını kaldır" to "yama sırasında dosyaları APK'dan çıkarır",
        "İçerik kimlik bilgisi ve kart tarayıcı dosyalarını kaldır" to "yama sırasında dosyaları APK'dan çıkarır",
        "Oluşturma araçlarını kaldır" to "yama sırasında dosyaları APK'dan çıkarır",
        "Kullanılmayan dil paketlerini kaldır" to "yama sırasında dosyaları APK'dan çıkarır",
        "Ses araçlarını kaldır" to "yama sırasında dosyaları APK'dan çıkarır",
        "İlk kurulum ekranlarını atla" to "kurulum ayarlara ulaşılmadan önce çalıştığı için anahtarı açık başlar",
        "Kullanıcı sertifikalarına güven" to "anahtarsız olarak kullanıcı sertifikalarının TikTok trafiğini okumasına izin verir",
    )

    private fun shippedPatches() = run {
        val catalog = File("../patches-list.json").takeIf { it.isFile } ?: File("patches-list.json")
        assertTrue("could not find the patch list from ${File(".").absolutePath}", catalog.isFile)
        JsonParser.parseString(catalog.readText()).asJsonObject.getAsJsonArray("patches")
            .map { it.asJsonObject }
    }

    @Test
    fun `every patch outside the default selection has a written reason`() {
        assertTrue("a reason can't be blank", keptOut.values.none { it.isBlank() })
        val patches = shippedPatches()
        val outside = patches.filter { !it.get("use").asBoolean }.map { it.get("name").asString }
        assertEquals(
            "a patch left out of the default selection needs a reason here, and one put back needs its entry removed",
            keptOut.keys.sorted(), outside.sorted(),
        )
    }

    /** The catalog is generated, so the declarations are checked too, in case it is stale. */
    @Test
    fun `the declarations agree with the catalog`() {
        val root = File("src/main/kotlin").takeIf { it.isDirectory } ?: File("patches/src/main/kotlin")
        assertTrue("could not find the patch sources from ${File(".").absolutePath}", root.isDirectory)
        val header = Regex(
            """(?<![\w.])(?:bytecodePatch|resourcePatch|patch)\(\s*\n(?:\s*//[^\n]*\n)*\s*name = "([^"]+)",(.*?)\n\) \{""",
            RegexOption.DOT_MATCHES_ALL,
        )
        val declared = root.walkTopDown().filter { it.extension == "kt" }
            .flatMap { file -> header.findAll(file.readText()).map { it.groupValues[1] to it.groupValues[2] } }
            .toList()
        assertEquals("every shipped patch is found among the declarations",
            shippedPatches().map { it.get("name").asString }.sorted(), declared.map { it.first }.sorted())
        val outside = declared.filter { (_, rest) -> "default = false," in rest }.map { it.first }
        assertEquals("regenerate the catalog: :patches:generatePatchesList", keptOut.keys.sorted(), outside.sorted())
    }
}
