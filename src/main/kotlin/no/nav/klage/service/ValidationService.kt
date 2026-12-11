package no.nav.klage.service

import no.nav.klage.clients.FileClient
import no.nav.klage.domain.Type
import no.nav.klage.domain.exception.InvalidFullmaktException
import no.nav.klage.domain.exception.InvalidProperty
import no.nav.klage.domain.exception.KlankeIsDeletedException
import no.nav.klage.domain.exception.KlankeIsFinalizedException
import no.nav.klage.domain.exception.KlankeNotFoundException
import no.nav.klage.domain.exception.SectionedValidationErrorWithDetailsException
import no.nav.klage.domain.exception.ValidationReason
import no.nav.klage.domain.exception.ValidationSection
import no.nav.klage.domain.jpa.Klanke
import no.nav.klage.domain.jpa.isAccessibleToUser
import no.nav.klage.domain.jpa.isDeleted
import no.nav.klage.domain.jpa.isFinalized
import no.nav.klage.kodeverk.Tema
import no.nav.klage.kodeverk.innsendingsytelse.innsendingsytelseToTema
import no.nav.klage.util.TokenUtil
import no.nav.klage.util.getLogger
import org.springframework.stereotype.Service
import java.time.LocalDate

@Service
class ValidationService(
    private val representasjonService: RepresentasjonService,
    private val tokenUtil: TokenUtil,
    private val fileClient: FileClient,
) {
    companion object {
        @Suppress("JAVA_CLASS_ON_COMPANION")
        private val logger = getLogger(javaClass.enclosingClass)

        const val SECTION_FORM = "form"
        const val SECTION_ATTACHMENTS = "attachments"
    }

    fun validateKlankeAccess(klanke: Klanke) {
        val currentLoggedInFnr = tokenUtil.getSubject()
        if (klanke.fullmektigFoedselsnummer != null) {
            if (currentLoggedInFnr != klanke.fullmektigFoedselsnummer) {
                throw KlankeNotFoundException()
            }
            validateKlankeAccessForFullmektig(
                klanke = klanke,
            )
        } else {
            validateKlankeAccessForIdentifikasjonsnummer(
                klanke = klanke,
                identifikasjonsnummer = currentLoggedInFnr,
            )
        }
    }

    fun validateFullmakt(
        fullmaktsgiverId: String,
        tema: Tema,
    ) {
        if (!representasjonService.representasjonIsValid(
                fullmaktsgiverId = fullmaktsgiverId,
                tema = tema,
            )
        ) {
            throw InvalidFullmaktException("Oppgitt fullmaktsforhold er ugyldig.")
        }
    }

    private fun validateKlankeAccessForFullmektig(klanke: Klanke) {
        validateFullmakt(
            fullmaktsgiverId = klanke.foedselsnummer,
            tema = innsendingsytelseToTema[klanke.innsendingsytelse]!!,
        )
    }

    fun validateKlankeAccessForIdentifikasjonsnummer(
        klanke: Klanke,
        identifikasjonsnummer: String,
    ) {
        if (!klanke.isAccessibleToUser(identifikasjonsnummer)) {
            throw KlankeNotFoundException()
        }
    }

    fun checkKlankeStatus(
        klanke: Klanke,
        includeFinalized: Boolean = true,
    ) {
        if (klanke.isDeleted()) {
            throw KlankeIsDeletedException()
        }

        if (includeFinalized && klanke.isFinalized()) {
            throw KlankeIsFinalizedException()
        }
    }

    fun validateKlanke(klanke: Klanke) {
        val formErrors = mutableListOf<InvalidProperty>()

        if (klanke.type == Type.KLAGE_ETTERSENDELSE && klanke.caseIsAtKA == null) {
            formErrors += InvalidProperty(field = "caseIsAtKa", reason = ValidationReason.MUST_BE_FILLED_OUT)
        }

        if (klanke.fritekst.isNullOrBlank() && klanke.vedlegg.isEmpty()) {
            formErrors += InvalidProperty(field = "fritekst", reason = ValidationReason.REASON_OR_ATTACHMENT_MUST_BE_FILLED_OUT)
            formErrors += InvalidProperty(field = "vedlegg", reason = ValidationReason.REASON_OR_ATTACHMENT_MUST_BE_FILLED_OUT)
        }

        if (klanke.vedtakDate?.isAfter(LocalDate.now()) == true) {
            formErrors += InvalidProperty(field = "vedtakDate", reason = ValidationReason.DATE_CANNOT_BE_IN_THE_FUTURE)
        }

        // klage-file-api errors propagate as 500, so a klanke is never accepted without a confirmed file.
        val attachmentErrors =
            klanke.vedlegg
                .filterNot { fileClient.attachmentExists(it.ref) }
                .map { vedlegg ->
                    logger.error(
                        "File missing in file store for vedlegg {} in klanke {} (ref {}).",
                        vedlegg.id,
                        klanke.id,
                        vedlegg.ref,
                    )
                    // Field is the vedlegg id so the frontend can show the error on the right attachment.
                    InvalidProperty(field = vedlegg.id.toString(), reason = ValidationReason.ATTACHMENT_MISSING)
                }

        val sectionList =
            listOfNotNull(
                formErrors.takeIf { it.isNotEmpty() }?.let { ValidationSection(section = SECTION_FORM, properties = it) },
                attachmentErrors.takeIf { it.isNotEmpty() }?.let { ValidationSection(section = SECTION_ATTACHMENTS, properties = it) },
            )

        if (sectionList.isNotEmpty()) {
            logger.warn(
                "Validation error: {}",
                sectionList.map { section -> "${section.section}: ${section.properties.map { "${it.field}=${it.reason}" }}" },
            )
            throw SectionedValidationErrorWithDetailsException(
                title = "Validation error",
                sections = sectionList,
            )
        }
    }
}
