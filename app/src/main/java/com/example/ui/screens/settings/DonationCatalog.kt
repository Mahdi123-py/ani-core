package com.example.ui.screens.settings

/**
 * Single authoritative source of truth for AniCore donation recipients and official links.
 * Verified against upstream CluvexStudio/Aether README and current maintainer records.
 */
data class DonationAddress(
    val symbol: String,
    val networkLabel: String,
    val address: String
)

data class ExternalProjectLink(
    val label: String,
    val url: String
)

data class DonationRecipient(
    val id: String,
    val sectionTitle: String,
    val displayName: String,
    val roleLabel: String,
    val description: String,
    val addresses: List<DonationAddress>,
    val links: List<ExternalProjectLink> = emptyList(),
    val statusNotice: String? = null
)

object DonationCatalog {

    val aetherProject = DonationRecipient(
        id = "aether_cluvex",
        sectionTitle = "Support Aether (CluvexStudio)",
        displayName = "CluvexStudio — Aether Project",
        roleLabel = "Upstream censorship-circumvention native core (AGPL-3.0)",
        description = "Aether is an independent open-source censorship circumvention core by CluvexStudio, integrated directly into AniCore for internal tunneling. All contributions below go directly to the Aether maintainer.",
        addresses = listOf(
            DonationAddress(
                symbol = "TRX",
                networkLabel = "Tron (TRC20)",
                address = "TRxVSHcoADZnBfztFmFb2TQopusAwWYEVR"
            ),
            DonationAddress(
                symbol = "BTC",
                networkLabel = "Bitcoin",
                address = "bc1qnjnvzsa5avgj7n0uy383cv5zdxfjnvvp257egm"
            ),
            DonationAddress(
                symbol = "TON",
                networkLabel = "Toncoin (TON)",
                address = "UQAH75bXaaRUhZMwiF0ZujOXFDDmvLSPASKoOsWF0HNasiaM"
            )
        ),
        links = listOf(
            ExternalProjectLink(
                label = "Aether GitHub Repository",
                url = "https://github.com/CluvexStudio/Aether"
            ),
            ExternalProjectLink(
                label = "CluvexStudio Telegram Community",
                url = "https://t.me/CluvexStudio"
            )
        )
    )

    val aniCoreDeveloper = DonationRecipient(
        id = "anicore_developer",
        sectionTitle = "Support AniCore Developer",
        displayName = "A man from somewhere",
        roleLabel = "AniCore Android Application Developer",
        description = "Dedicated to supporting the AniCore application developer, ongoing UI refinements, player maintenance, and new Android features.",
        addresses = listOf(
            DonationAddress(
                symbol = "TRX",
                networkLabel = "TRON",
                address = "TFazdGbmCtR16EuN3AWNB1FzhbMLkM6JSA"
            ),
            DonationAddress(
                symbol = "BTC",
                networkLabel = "Bitcoin",
                address = "bc1q64m6s0ck83sheuvvsd3xv3hk343junldt603jc"
            ),
            DonationAddress(
                symbol = "TON",
                networkLabel = "The Open Network",
                address = "UQAwTrlPlyTTWJN6-bFAi-KbnXqmasSk0hxad-5AbcEaMSSn"
            ),
            DonationAddress(
                symbol = "XMR",
                networkLabel = "Monero",
                address = "44whEmCPppfUA2sHhiz9FmhvFzy8R5kyUM5hnm89qHpfHr3XCGSMJyCPCnveZLuuoyQPhW9GZYr62aREUch4hpqsFwPpiyr"
            )
        ),
        links = emptyList(),
        statusNotice = null
    )

    val recipients: List<DonationRecipient> = listOf(
        aetherProject,
        aniCoreDeveloper
    )

    private val trxRegex = Regex("^T[1-9A-HJ-NP-Za-km-z]{33}$")
    private val btcBech32Regex = Regex("^bc1[qpzry9x8gf2tvdw0s3jn54khce6mua7l]{38,59}$")
    private val btcBase58Regex = Regex("^[13][1-9A-HJ-NP-Za-km-z]{25,34}$")
    private val tonFriendlyRegex = Regex("^(EQ|UQ)[A-Za-z0-9_-]{46}$")
    private val xmrStandardRegex = Regex("^[48][1-9A-HJ-NP-Za-km-z]{94}$")
    private val xmrIntegratedRegex = Regex("^4[1-9A-HJ-NP-Za-km-z]{105}$")

    /**
     * Validates basic wallet address formatting without modifying the underlying value.
     * Returns null if valid, or a descriptive validation message if malformed.
     */
    fun validateAddressFormat(symbol: String, address: String): String? {
        if (address.isEmpty()) return "$symbol address is empty"
        if (address.any { it.isWhitespace() }) return "$symbol address contains whitespace"
        val valid = when (symbol.uppercase()) {
            "TRX" -> trxRegex.matches(address)
            "BTC" -> btcBech32Regex.matches(address) || btcBase58Regex.matches(address)
            "TON" -> tonFriendlyRegex.matches(address)
            "XMR" -> xmrStandardRegex.matches(address) || xmrIntegratedRegex.matches(address)
            else -> false
        }
        return if (valid) null else "Invalid $symbol wallet address format"
    }
}
