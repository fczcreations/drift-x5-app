package ch.fczcreations.driftx5.api

/**
 * Analyse tolérante des réponses de la caméra.
 * La doc Drift ne donne pas toujours le format exact (XML, JSON ou texte),
 * donc on essaie plusieurs formes et on garde toujours le texte brut à côté.
 */
object Parsers {

    private val xmlTag = Regex("<([A-Za-z_][\\w.-]*)>([^<]*)</\\1>")
    private val jsonPair = Regex("\"([A-Za-z_]\\w*)\"\\s*:\\s*(?:\"([^\"]*)\"|([-\\w.]+))")
    private val kvLine = Regex("(?m)^\\s*([A-Za-z_]\\w*)\\s*[=:]\\s*(.*?)\\s*$")
    private val kvInline = Regex("([A-Za-z_]\\w*)=([^&;,\\s]*)")

    fun keyValues(body: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        xmlTag.findAll(body).forEach { m[it.groupValues[1].lowercase()] = it.groupValues[2].trim() }
        if (m.isEmpty()) {
            jsonPair.findAll(body).forEach {
                val v = it.groupValues[2].ifEmpty { it.groupValues[3] }
                m[it.groupValues[1].lowercase()] = v.trim()
            }
        }
        if (m.isEmpty()) {
            kvLine.findAll(body).forEach { m[it.groupValues[1].lowercase()] = it.groupValues[2] }
        }
        if (m.isEmpty()) {
            kvInline.findAll(body).forEach { m[it.groupValues[1].lowercase()] = it.groupValues[2] }
        }
        return m
    }

    /** Dossiers DCIM du type 100MEDIA. */
    private val folderRe = Regex("(?<![\\w])(\\d{3}[A-Za-z_]{5})(?![\\w])")

    /** Fichiers, éventuellement précédés de leur dossier (100MEDIA/VID0001.MP4 ou 100MEDIA\VID0001.MP4). */
    private val fileRe = Regex(
        "(?:(\\d{3}[A-Za-z_]{5})[/\\\\]+)?([A-Za-z0-9_\\-]+\\.(?:jpg|jpeg|mp4|mov|thm))",
        RegexOption.IGNORE_CASE,
    )

    fun folders(body: String): List<String> =
        folderRe.findAll(body).map { it.groupValues[1] }
            .filterNot { f -> body.contains("$f.", ignoreCase = true) }
            .distinct().toList()

    fun files(body: String, defaultFolder: String?): List<MediaItem> =
        fileRe.findAll(body).mapNotNull { m ->
            val folder = m.groupValues[1].takeIf { it.isNotEmpty() } ?: defaultFolder
            if (folder == null) null else MediaItem(folder, m.groupValues[2])
        }.distinct().toList()

    /** Liens d'un éventuel index HTML (fallback si list_files ne répond pas). */
    private val hrefRe = Regex("href=\"([^\"?#]+)\"", RegexOption.IGNORE_CASE)

    fun hrefs(html: String): List<String> =
        hrefRe.findAll(html).map { it.groupValues[1].trimEnd('/').substringAfterLast('/') }
            .filter { it.isNotBlank() && it != ".." }
            .distinct().toList()
}
