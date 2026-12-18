package no.nav.klage.service

import no.nav.klage.clients.KlageDittnavPdfgenClient
import no.nav.klage.clients.foerstesidegenerator.FoerstesidegeneratorClient
import no.nav.klage.clients.foerstesidegenerator.domain.FoerstesideRequest
import no.nav.klage.clients.foerstesidegenerator.domain.FoerstesideRequest.Bruker
import no.nav.klage.clients.foerstesidegenerator.domain.FoerstesideRequest.Bruker.Brukertype
import no.nav.klage.clients.foerstesidegenerator.domain.FoerstesideRequest.Foerstesidetype
import no.nav.klage.clients.foerstesidegenerator.domain.FoerstesideRequest.Spraakkode
import no.nav.klage.clients.klagelookup.KlageLookupClient
import no.nav.klage.controller.view.OpenKlankeInput
import no.nav.klage.domain.LanguageEnum
import no.nav.klage.domain.Type
import no.nav.klage.domain.exception.InvalidIdentException
import no.nav.klage.domain.toPDFInput
import no.nav.klage.kodeverk.innsendingsytelse.Innsendingsytelse
import no.nav.klage.kodeverk.innsendingsytelse.innsendingsytelseToAnkeEnhet
import no.nav.klage.kodeverk.innsendingsytelse.innsendingsytelseToTema
import no.nav.klage.util.getLogger
import no.nav.klage.util.getTeamLogger
import no.nav.klage.util.isValidFnrOrDnr
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.multipdf.PDFMergerUtility
import org.springframework.stereotype.Service
import java.io.ByteArrayOutputStream

@Service
class KlageDittnavPdfgenService(
    private val klageDittnavPdfgenClient: KlageDittnavPdfgenClient,
    private val foerstesidegeneratorClient: FoerstesidegeneratorClient,
    private val klageLookupClient: KlageLookupClient,
) {
    companion object {
        @Suppress("JAVA_CLASS_ON_COMPANION")
        private val logger = getLogger(javaClass.enclosingClass)
        private val teamLogger = getTeamLogger()
    }

    fun createKlankePdfWithFoersteside(input: OpenKlankeInput): ByteArray {
        validateIdent(input.foedselsnummer)
        if (input.fullmektigFoedselsnummer != null) {
            validateIdent(input.fullmektigFoedselsnummer)
        }
        val fullmektigNavn =
            if (input.fullmektigFoedselsnummer != null) {
                klageLookupClient
                    .getPerson(
                        fnr = input.fullmektigFoedselsnummer,
                        tema = innsendingsytelseToTema[input.innsendingsytelse],
                    ).sammensattNavn
            } else {
                null
            }

        val klankePDF =
            if (input.type.name.contains("ETTERSENDELSE")) {
                klageDittnavPdfgenClient.getEttersendelsePDF(input.toPDFInput(fullmektigNavn = fullmektigNavn))
            } else {
                klageDittnavPdfgenClient.getKlageAnkePDF(input.toPDFInput(fullmektigNavn = fullmektigNavn))
            }

        if (input.innsendingsytelse == Innsendingsytelse.LONNSGARANTI && input.type == Type.KLAGE) {
            return klankePDF
        }

        val foerstesidePDF = foerstesidegeneratorClient.createFoersteside(input.toFoerstesideRequest())
        return mergeDocuments(foerstesidePDF = foerstesidePDF, klageAnkePDF = klankePDF)
    }

    private fun mergeDocuments(
        foerstesidePDF: ByteArray,
        klageAnkePDF: ByteArray,
    ): ByteArray {
        val merger = PDFMergerUtility()
        val outputStream = ByteArrayOutputStream()
        merger.destinationStream = outputStream

        merger.addSource(RandomAccessReadBuffer(foerstesidePDF))
        merger.addSource(RandomAccessReadBuffer(klageAnkePDF))

        merger.mergeDocuments(IOUtils.createMemoryOnlyStreamCache())

        return outputStream.toByteArray()
    }

    private fun validateIdent(foedselsnummer: String) {
        if (!isValidFnrOrDnr(foedselsnummer)) {
            throw InvalidIdentException()
        }
    }

    private fun OpenKlankeInput.toFoerstesideRequest(): FoerstesideRequest {
        val text: String
        val arkivtittel: String
        val navSkjemaId: String
        val foerstesidetype: Foerstesidetype

        when (type) {
            Type.KLAGE -> {
                text = if (language == LanguageEnum.EN) "Complaint form" else "Klageskjema"
                arkivtittel = "Klage"
                navSkjemaId = "NAV 90-00.08 K"
                foerstesidetype = Foerstesidetype.SKJEMA
            }

            Type.ANKE -> {
                text = if (language == LanguageEnum.EN) "Appeal form" else "Ankeskjema"
                arkivtittel = "Anke"
                navSkjemaId = "NAV 90-00.08 A"
                foerstesidetype = Foerstesidetype.SKJEMA
            }

            Type.KLAGE_ETTERSENDELSE -> {
                text =
                    if (language == LanguageEnum.EN) "Form for additional documentation for complaint" else "Ettersendelsesskjema"
                arkivtittel = "Ettersendelse til klage"
                navSkjemaId = "NAV 90-00.08 K"
                foerstesidetype = Foerstesidetype.ETTERSENDELSE
            }

            Type.ANKE_ETTERSENDELSE -> {
                text =
                    if (language == LanguageEnum.EN) "Form for additional documentation for appeal" else "Ettersendelsesskjema"
                arkivtittel = "Ettersendelse til anke"
                navSkjemaId = "NAV 90-00.08 A"
                foerstesidetype = Foerstesidetype.ETTERSENDELSE
            }
        }

        val documentList = mutableListOf(text)
        if (hasVedlegg) {
            documentList += if (language == LanguageEnum.EN) "Attachments" else "Vedlegg"
        }
        return FoerstesideRequest(
            spraakkode = Spraakkode.valueOf(language.name),
            netsPostboks = "1400", // always
            bruker =
                Bruker(
                    brukerId = foedselsnummer,
                    brukerType = Brukertype.PERSON,
                ),
            avsender = fullmektigFoedselsnummer?.let { FoerstesideRequest.Avsender(avsenderId = it) },
            tema = innsendingsytelseToTema[innsendingsytelse]!!.name,
            arkivtittel = arkivtittel,
            navSkjemaId = navSkjemaId,
            overskriftstittel = "$arkivtittel $navSkjemaId",
            dokumentlisteFoersteside = documentList,
            foerstesidetype = foerstesidetype,
            enhetsnummer =
                getEnhetsnummerOverride(
                    type = type,
                    foedselsnummer = foedselsnummer,
                    innsendingsytelse = innsendingsytelse,
                    ettersendelseTilKa = caseIsAtKA,
                ),
        )
    }

    private fun getEnhetsnummerOverride(
        type: Type,
        foedselsnummer: String,
        innsendingsytelse: Innsendingsytelse,
        ettersendelseTilKa: Boolean?,
    ): String? {
        try {
            val personInfo = klageLookupClient.getPersonAsSystemUser(fnr = foedselsnummer)
            if (personInfo.strengtFortrolig || personInfo.strengtFortroligUtland) {
                return null
            }
        } catch (e: Exception) {
            logger.error("Error when retrieving person info.")
            teamLogger.error("Error when retrieving person info:", e)
        }

        return if (shouldBeSentToKA(klageAnkeType = type, ettersendelseToKA = ettersendelseTilKa == true)) {
            innsendingsytelseToAnkeEnhet[innsendingsytelse]!!.navn
        } else {
            null
        }
    }

    private fun shouldBeSentToKA(
        klageAnkeType: Type,
        ettersendelseToKA: Boolean,
    ): Boolean =
        (klageAnkeType == Type.KLAGE_ETTERSENDELSE && ettersendelseToKA) ||
            (klageAnkeType in listOf(Type.ANKE, Type.ANKE_ETTERSENDELSE))
}
