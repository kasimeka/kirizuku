package moe.shizuku.manager.log

/**
 * What a record must never carry: pairing codes, keys, tokens and auth headers. Field names are checked against
 * [FORBIDDEN_NAME_WORDS] when the schema is generated, and every string value against the shapes below when a record is
 * rendered. The schema file lists both.
 */
internal object Secrets {

    /** A field whose snake_case name has one of these words cannot exist. */
    val FORBIDDEN_NAME_WORDS =
        listOf("password", "passcode", "secret", "token", "auth", "authorization", "cookie", "credential", "key")

    /** A field name containing one of these cannot exist either: `code` alone is also an exit code. */
    val FORBIDDEN_NAME_PARTS = listOf("pairing_code", "pair_code", "private_", "public_key")

    /** Readable descriptions of [looksSecret]'s shapes, for the schema file. */
    val FORBIDDEN_VALUE_SHAPES =
        listOf(
            "a pairing code: six digits, alone or as two groups of three",
            "a key or token: $TOKEN_RUN or more characters of letters, digits and +/=_- with at least two digits",
            "a PEM block",
            "an authorization header: Bearer, Basic or Authorization:",
        )

    private const val TOKEN_RUN = 24
    private const val TOKEN_DIGITS = 2

    private val PAIRING_CODE = Regex("""^\s*\d{3}[ -]?\d{3}\s*$""")
    private val TOKEN = Regex("""[A-Za-z0-9+/=_-]{$TOKEN_RUN,}""")
    private val PEM = Regex("""-----BEGIN [A-Z ]+-----""")
    private val AUTH_HEADER = Regex("""(?i)\b(bearer|basic)\s+\S{8,}|authorization\s*:""")

    fun looksSecret(value: String): Boolean =
        PAIRING_CODE.matches(value) ||
            PEM.containsMatchIn(value) ||
            AUTH_HEADER.containsMatchIn(value) ||
            TOKEN.findAll(value).any { run ->
                run.value.count(Char::isDigit) >= TOKEN_DIGITS && run.value.any(Char::isLetter)
            }

    fun forbiddenName(name: String): Boolean =
        name.split('_').any { it in FORBIDDEN_NAME_WORDS } || FORBIDDEN_NAME_PARTS.any { it in name }
}
