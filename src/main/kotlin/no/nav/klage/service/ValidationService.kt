package no.nav.klage.service

import no.nav.klage.clients.FileClient
import no.nav.klage.domain.Type
import no.nav.klage.domain.exception.InvalidFullmaktException
import no.nav.klage.domain.exception.InvalidProperty
import no.nav.klage.domain.exception.KlankeIsDeletedException
import no.nav.klage.domain.exception.KlankeIsFinalizedException
import no.nav.klage.domain.exception.KlankeNotFoundException
import no.nav.klage.domain.exception.SectionedValidationErrorWithDetailsException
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

@Service
class ValidationService(
    private val representasjonService: RepresentasjonService,
    private val tokenUtil: TokenUtil,
    private val fileClient: FileClient,
) {
    companion object {
        @Suppress("JAVA_CLASS_ON_COMPANION")
        private val logger = getLogger(javaClass.enclosingClass)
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
        val validationErrors = mutableListOf<InvalidProperty>()

        if (klanke.fritekst == null && klanke.vedlegg.isEmpty()) {
            validationErrors +=
                InvalidProperty(
                    field = "fritekst,vedlegg",
                    reason = "Fritekst og/eller vedlegg må angis.",
                )
        }

        if (klanke.type == Type.KLAGE_ETTERSENDELSE && klanke.caseIsAtKA == null) {
            validationErrors += createMustBeFilledValidationError("caseIsAtKa")
        }

        // klage-file-api errors propagate as 500, so a klanke is never accepted without a confirmed file.
        klanke.vedlegg
            .filterNot { fileClient.attachmentExists(it.ref) }
            .forEach { vedlegg ->
                logger.error(
                    "File missing in file store for vedlegg {} in klanke {} (ref {}).",
                    vedlegg.id,
                    klanke.id,
                    vedlegg.ref,
                )
                validationErrors +=
                    InvalidProperty(
                        field = "vedlegg",
                        reason = "Vedlegget «${vedlegg.tittel}» mangler. Last det opp på nytt.",
                    )
            }

        val sectionList = mutableListOf<ValidationSection>()

        if (validationErrors.isNotEmpty()) {
            sectionList.add(
                ValidationSection(
                    section = "klankedata",
                    properties = validationErrors,
                ),
            )
        }

        if (sectionList.isNotEmpty()) {
            // Reasons can contain user input such as filenames, so only section and field names are logged.
            logger.warn(
                "Validation error: {}",
                sectionList.map { section -> "${section.section}: ${section.properties.map { it.field }}" },
            )
            throw SectionedValidationErrorWithDetailsException(
                title = "Validation error",
                sections = sectionList,
            )
        }
    }

    private fun createMustBeFilledValidationError(variableName: String): InvalidProperty =
        InvalidProperty(
            field = variableName,
            reason = "Må fylles ut.",
        )
}
