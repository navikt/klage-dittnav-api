package no.nav.klage.controller

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jakarta.servlet.ServletException
import no.nav.klage.clients.FileClient
import no.nav.klage.config.SseShutdownSignal
import no.nav.klage.config.problem.GlobalExceptionHandler
import no.nav.klage.createTestKlanke
import no.nav.klage.domain.KlageAnkeStatus
import no.nav.klage.domain.Type
import no.nav.klage.domain.jpa.Vedlegg
import no.nav.klage.repository.KlankeRepository
import no.nav.klage.service.CommonService
import no.nav.klage.service.RepresentasjonService
import no.nav.klage.service.ValidationService
import no.nav.klage.util.TokenUtil
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hamcrest.Matchers.containsInAnyOrder
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.everyItem
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.reactive.function.client.WebClientResponseException
import java.time.LocalDate
import java.util.Optional

class KlankeValidationTest {
    private val klanke = createTestKlanke(status = KlageAnkeStatus.DRAFT)
    private val originalModifiedByUser = klanke.modifiedByUser
    private val originalCreated = klanke.created
    private val klankeRepository = mockk<KlankeRepository>()
    private val tokenUtil = mockk<TokenUtil>()
    private val representasjonService = mockk<RepresentasjonService>()
    private val applicationEventPublisher = mockk<ApplicationEventPublisher>()
    private val fileClient = mockk<FileClient>()
    private val expectedVedlegg = mutableSetOf<Vedlegg>()
    private val validationService =
        ValidationService(representasjonService = representasjonService, tokenUtil = tokenUtil, fileClient = fileClient)
    private val commonService =
        CommonService(
            klankeRepository = klankeRepository,
            validationService = validationService,
            klageAnkeMetrics = mockk(),
            vedleggMetrics = mockk(),
            klageDittnavPdfgenService = mockk(),
            documentService = mockk(),
            representasjonService = representasjonService,
            klageLookupClient = mockk(),
            tokenUtil = tokenUtil,
            safSelvbetjeningService = mockk(),
            applicationEventPublisher = applicationEventPublisher,
            brukerService = mockk(),
        )
    private val mockMvc =
        MockMvcBuilders
            .standaloneSetup(
                KlankeController(
                    vedleggService = mockk(),
                    kafkaEventClient = mockk(),
                    commonService = commonService,
                    sseShutdownSignal = SseShutdownSignal(),
                ),
            ).setControllerAdvice(GlobalExceptionHandler())
            .build()
    private val validationPath = "/api/klanker/${klanke.id}/validate"

    @BeforeEach
    fun setup() {
        every { klankeRepository.findById(klanke.id) } returns Optional.of(klanke)
        every { tokenUtil.getSubject() } returns klanke.foedselsnummer
    }

    @AfterEach
    fun `validation does not write or publish events`() {
        verify(exactly = 1) { klankeRepository.findById(klanke.id) }
        verify(exactly = 0) { klankeRepository.save(any()) }
        verify { applicationEventPublisher wasNot Called }
        assertThat(klanke.modifiedByUser).isEqualTo(originalModifiedByUser)
        assertThat(klanke.created).isEqualTo(originalCreated)
        assertThat(klanke.markedCompleted).isNull()
        assertThat(klanke.journalpostId).isNull()
        assertThat(klanke.pdfDownloaded).isNull()
        assertThat(klanke.vedlegg).isEqualTo(expectedVedlegg)
    }

    @Test
    fun `valid stored draft returns no content without finalizing`() {
        mockMvc
            .perform(post(validationPath))
            .andExpect(status().isNoContent)
            .andExpect(content().string(""))

        assertThat(klanke.status).isEqualTo(KlageAnkeStatus.DRAFT)
        assertThat(klanke.fritekst).isEqualTo("fritekst")
    }

    @Test
    fun `invalid stored draft returns validation sections without finalizing`() {
        klanke.fritekst = null

        mockMvc
            .perform(post(validationPath))
            .andExpect(status().isBadRequest)
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.title").value("Validation error"))
            .andExpect(jsonPath("$.sections.length()").value(1))
            .andExpect(jsonPath("$.sections[0].section").value("form"))
            .andExpect(jsonPath("$.sections[0].properties.length()").value(2))
            .andExpect(jsonPath("$.sections[0].properties[0].field").value("fritekst"))
            .andExpect(jsonPath("$.sections[0].properties[0].reason").value("REASON_OR_ATTACHMENT_MUST_BE_FILLED_OUT"))
            .andExpect(jsonPath("$.sections[0].properties[1].field").value("vedlegg"))
            .andExpect(jsonPath("$.sections[0].properties[1].reason").value("REASON_OR_ATTACHMENT_MUST_BE_FILLED_OUT"))

        assertThat(klanke.status).isEqualTo(KlageAnkeStatus.DRAFT)
        assertThat(klanke.fritekst).isNull()
    }

    @Test
    fun `ettersendelse returns all missing fields`() {
        klanke.fritekst = null
        klanke.type = Type.KLAGE_ETTERSENDELSE

        mockMvc
            .perform(post(validationPath))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.sections[0].section").value("form"))
            .andExpect(jsonPath("$.sections[0].properties.length()").value(3))
            .andExpect(jsonPath("$.sections[0].properties[0].field").value("caseIsAtKa"))
            .andExpect(jsonPath("$.sections[0].properties[0].reason").value("MUST_BE_FILLED_OUT"))
            .andExpect(jsonPath("$.sections[0].properties[1].field").value("fritekst"))
            .andExpect(jsonPath("$.sections[0].properties[2].field").value("vedlegg"))
    }

    @Test
    fun `form and attachment errors are returned in separate sections`() {
        klanke.fritekst = null
        klanke.type = Type.KLAGE_ETTERSENDELSE
        val missing = addVedlegg(ref = "ref-missing", exists = false)

        mockMvc
            .perform(post(validationPath))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.sections.length()").value(2))
            .andExpect(jsonPath("$.sections[0].section").value("form"))
            .andExpect(jsonPath("$.sections[0].properties.length()").value(1))
            .andExpect(jsonPath("$.sections[0].properties[0].field").value("caseIsAtKa"))
            .andExpect(jsonPath("$.sections[1].section").value("attachments"))
            .andExpect(jsonPath("$.sections[1].properties[0].field").value(missing.id.toString()))
            .andExpect(jsonPath("$.sections[1].properties[0].reason").value("ATTACHMENT_MISSING"))
    }

    @Test
    fun `vedtakDate in the future returns form error`() {
        klanke.vedtakDate = LocalDate.now().plusDays(1)

        mockMvc
            .perform(post(validationPath))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.sections.length()").value(1))
            .andExpect(jsonPath("$.sections[0].section").value("form"))
            .andExpect(jsonPath("$.sections[0].properties.length()").value(1))
            .andExpect(jsonPath("$.sections[0].properties[0].field").value("vedtakDate"))
            .andExpect(jsonPath("$.sections[0].properties[0].reason").value("DATE_CANNOT_BE_IN_THE_FUTURE"))
    }

    @Test
    fun `vedtakDate today is valid`() {
        klanke.vedtakDate = LocalDate.now()

        mockMvc.perform(post(validationPath)).andExpect(status().isNoContent)
    }

    @Test
    fun `unknown klanke returns not found`() {
        every { klankeRepository.findById(klanke.id) } returns Optional.empty()

        mockMvc.perform(post(validationPath)).andExpect(status().isNotFound)

        verify { tokenUtil wasNot Called }
    }

    @ParameterizedTest
    @EnumSource(value = KlageAnkeStatus::class, names = ["DRAFT", "DELETED", "SENDING", "DONE"])
    fun `non-owner cannot see status or validation errors`(klankeStatus: KlageAnkeStatus) {
        klanke.status = klankeStatus
        klanke.fritekst = null
        every { tokenUtil.getSubject() } returns "other-user"

        mockMvc
            .perform(post(validationPath))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.sections").doesNotExist())

        assertThat(klanke.status).isEqualTo(klankeStatus)
    }

    @ParameterizedTest
    @EnumSource(value = KlageAnkeStatus::class, names = ["SENDING", "DONE"])
    fun `finalized klanker are rejected before content validation`(klankeStatus: KlageAnkeStatus) {
        klanke.status = klankeStatus
        klanke.fritekst = null

        mockMvc
            .perform(post(validationPath))
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.sections").doesNotExist())

        assertThat(klanke.status).isEqualTo(klankeStatus)
    }

    @Test
    fun `deleted klanker are rejected before content validation`() {
        klanke.status = KlageAnkeStatus.DELETED
        klanke.fritekst = null

        mockMvc
            .perform(post(validationPath))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.sections").doesNotExist())

        assertThat(klanke.status).isEqualTo(KlageAnkeStatus.DELETED)
    }

    @Test
    fun `authorized representative can validate draft`() {
        klanke.fullmektigFoedselsnummer = "representative"
        every { tokenUtil.getSubject() } returns "representative"
        every { representasjonService.representasjonIsValid(fullmaktsgiverId = klanke.foedselsnummer, tema = any()) } returns true

        mockMvc.perform(post(validationPath)).andExpect(status().isNoContent)

        assertThat(klanke.status).isEqualTo(KlageAnkeStatus.DRAFT)
    }

    @Test
    fun `revoked fullmakt is rejected before status or content validation`() {
        klanke.fullmektigFoedselsnummer = "representative"
        klanke.status = KlageAnkeStatus.DONE
        klanke.fritekst = null
        every { tokenUtil.getSubject() } returns "representative"
        every { representasjonService.representasjonIsValid(fullmaktsgiverId = klanke.foedselsnummer, tema = any()) } returns false

        mockMvc
            .perform(post(validationPath))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.sections").doesNotExist())
    }

    @Test
    fun `another representative cannot validate klanke`() {
        klanke.fullmektigFoedselsnummer = "representative"
        every { tokenUtil.getSubject() } returns "other-representative"

        mockMvc.perform(post(validationPath)).andExpect(status().isNotFound)

        verify { representasjonService wasNot Called }
    }

    @Test
    fun `draft whose files all exist returns no content`() {
        addVedlegg(ref = "ref-1", exists = true)
        addVedlegg(ref = "ref-2", exists = true)

        mockMvc.perform(post(validationPath)).andExpect(status().isNoContent)

        verify(exactly = 1) { fileClient.attachmentExists("ref-1") }
        verify(exactly = 1) { fileClient.attachmentExists("ref-2") }
    }

    @Test
    fun `draft with missing files returns attachment error per missing vedlegg id`() {
        addVedlegg(ref = "ref-ok", exists = true)
        val missing1 = addVedlegg(ref = "ref-missing-1", exists = false, tittel = "mangler.pdf")
        val missing2 = addVedlegg(ref = "ref-missing-2", exists = false)
        val logger = LoggerFactory.getLogger(ValidationService::class.java) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)

        try {
            mockMvc
                .perform(post(validationPath))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.sections.length()").value(1))
                .andExpect(jsonPath("$.sections[0].section").value("attachments"))
                .andExpect(jsonPath("$.sections[0].properties.length()").value(2))
                .andExpect(
                    jsonPath("$.sections[0].properties[*].field")
                        .value(containsInAnyOrder(missing1.id.toString(), missing2.id.toString())),
                ).andExpect(jsonPath("$.sections[0].properties[*].reason").value(everyItem(equalTo("ATTACHMENT_MISSING"))))
                .andExpect(content().string(not(containsString("mangler.pdf"))))
        } finally {
            logger.detachAppender(appender)
        }

        assertThat(appender.list.filter { it.level == Level.ERROR }).hasSize(2)
        assertThat(appender.list.map { it.formattedMessage }).noneMatch { it.contains("mangler.pdf") }
    }

    @Test
    fun `file store error fails validation instead of accepting the klanke`() {
        val vedlegg = Vedlegg(tittel = "vedlegg.pdf", ref = "ref", contentType = "application/pdf", sizeInBytes = 1)
        klanke.vedlegg.add(vedlegg)
        expectedVedlegg.add(vedlegg)
        every { fileClient.attachmentExists("ref") } throws
            WebClientResponseException.create(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Service Unavailable",
                HttpHeaders.EMPTY,
                ByteArray(0),
                null,
                null,
            )

        // Standalone MockMvc rethrows unhandled exceptions. In the app they become 500.
        assertThatThrownBy { mockMvc.perform(post(validationPath)) }
            .isInstanceOf(ServletException::class.java)
            .hasCauseInstanceOf(WebClientResponseException::class.java)
    }

    @ParameterizedTest
    @EnumSource(value = KlageAnkeStatus::class, names = ["SENDING", "DONE"])
    fun `finalized klanker do not check the file store`(klankeStatus: KlageAnkeStatus) {
        klanke.status = klankeStatus
        val vedlegg = Vedlegg(tittel = "vedlegg.pdf", ref = "ref", contentType = "application/pdf", sizeInBytes = 1)
        klanke.vedlegg.add(vedlegg)
        expectedVedlegg.add(vedlegg)

        mockMvc.perform(post(validationPath)).andExpect(status().isConflict)

        verify { fileClient wasNot Called }
    }

    private fun addVedlegg(
        ref: String,
        exists: Boolean,
        tittel: String = "vedlegg.pdf",
    ): Vedlegg {
        val vedlegg = Vedlegg(tittel = tittel, ref = ref, contentType = "application/pdf", sizeInBytes = 1)
        klanke.vedlegg.add(vedlegg)
        expectedVedlegg.add(vedlegg)
        every { fileClient.attachmentExists(ref) } returns exists
        return vedlegg
    }
}
