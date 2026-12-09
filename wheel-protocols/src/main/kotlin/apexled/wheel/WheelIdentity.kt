package apexled.wheel

/**
 * Reconhece monociclos pelo nome Bluetooth (e pelo serviço anunciado), para a busca mostrar só rodas e com
 * a marca. Nomes típicos vistos na comunidade/WheelLog:
 *  - Begode/Gotway: "GotWay_1234", "Begode_…", "GW…"
 *  - Leaperkim/Veteran: "LK…" (ex.: "LK1234"), "Veteran…", nome do modelo
 *  - Nosfet: "Nosfet…", "NF…", "Apex/Aero/Aeon…"
 *  - Kingsong: "KS-S18…", "KS-16X…"
 *  - Inmotion: "V11-…", "V12HS…", "V13…", "V14…", "V9…", "V5F…", "V8F…", "V10F…", "P6…", "Glide 3…"
 * Sem nome conhecido mas com o serviço de roda (FFE0/Nordic UART) e sem cara de controlador de LED:
 * "Possível monociclo".
 */
object WheelIdentity {
    enum class Brand(val label: String) {
        BEGODE("Begode"), LEAPERKIM("Leaperkim"), NOSFET("Nosfet"), KINGSONG("Kingsong"), INMOTION("Inmotion"), UNKNOWN("Possível monociclo"),
    }

    private val rules: List<Pair<Regex, Brand>> = listOf(
        Regex("^(gotway|begode|gw[_ -]?\\d|bg[_ -]?\\d)", RegexOption.IGNORE_CASE) to Brand.BEGODE,
        Regex("^(nosfet|nf[_ -]?\\d|apex|aero|aeon)", RegexOption.IGNORE_CASE) to Brand.NOSFET,
        Regex("^(lk[_ -]?\\d|lk[_ -]|veteran|leaperkim|sherman|patton|lynx|abrams|oryx)", RegexOption.IGNORE_CASE) to Brand.LEAPERKIM,
        Regex("^(ks-|ksn|kingsong|rockw)", RegexOption.IGNORE_CASE) to Brand.KINGSONG,
        Regex("^(inmotion|v(5|8|9|10|11|12|13|14)([a-z]{0,3})?([ _-]|\\d|$)|p6|glide)", RegexOption.IGNORE_CASE) to Brand.INMOTION,
    )

    /** Coisas que nunca são roda (controladores de LED, fones…). */
    private val notWheel = Regex("^(sp6|sp1|banlan|elk-|triones|qhm|led|buds|airpods|jbl|watch|galaxy|mi band|tv|\\[tv\\])", RegexOption.IGNORE_CASE)

    /** Marca provável, ou null se não parece monociclo. */
    fun identify(name: String?, wheelService: Boolean, looksLikeLed: Boolean): Brand? {
        val n = name?.trim().orEmpty()
        if (looksLikeLed || (n.isNotEmpty() && notWheel.containsMatchIn(n))) return null
        if (n.isNotEmpty()) rules.firstOrNull { it.first.containsMatchIn(n) }?.let { return it.second }
        return if (wheelService) Brand.UNKNOWN else null
    }
}
