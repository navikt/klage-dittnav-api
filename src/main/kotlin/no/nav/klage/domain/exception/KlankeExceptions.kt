package no.nav.klage.domain.exception

class KlankeNotFoundException(
    override val message: String = "Klage/anke not found",
) : RuntimeException()

class KlankePdfNotFoundException(
    override val message: String = "PDF for klage/anke is not available yet",
) : RuntimeException()

class FileNotFoundInSafException(
    override val message: String = "Could not find document info in SAF",
) : RuntimeException()

class KlankeIsDeletedException(
    override val message: String = "Klage/anke is deleted",
) : RuntimeException()

class KlankeIsFinalizedException(
    override val message: String = "Klage/anke is already finalized",
) : RuntimeException()

class InvalidIdentException(
    override val message: String = "Oppgitt identifikasjonsnummer er ugyldig.",
) : RuntimeException()

class InvalidFullmaktException(
    override val message: String = "Oppgitt fullmakt er ugyldig.",
) : RuntimeException()

class SectionedValidationErrorWithDetailsException(
    val title: String,
    val sections: List<ValidationSection>,
) : RuntimeException()

data class ValidationSection(
    val section: String,
    val properties: List<InvalidProperty>,
)

data class InvalidProperty(
    val field: String,
    val reason: ValidationReason,
)

/** Serialized by name. Frontend uses the name as translation key. */
enum class ValidationReason {
    MUST_BE_FILLED_OUT,
    REASON_OR_ATTACHMENT_MUST_BE_FILLED_OUT,
    ATTACHMENT_MISSING,
    DATE_CANNOT_BE_IN_THE_FUTURE,
}
