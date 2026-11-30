package no.nav.klage.clients

import io.mockk.mockk
import no.nav.klage.domain.exception.AttachmentNotFoundException
import no.nav.klage.util.TokenUtil
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.web.reactive.function.client.ClientResponse
import org.springframework.web.reactive.function.client.ExchangeFunction
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientResponseException
import reactor.core.publisher.Mono

class FileClientTest {
    private val tokenUtil = mockk<TokenUtil>(relaxed = true)

    @Test
    fun `not found from file store throws AttachmentNotFoundException`() {
        val fileClient = FileClient(fileWebClient = webClientReturning(HttpStatus.NOT_FOUND), tokenUtil = tokenUtil)

        assertThatThrownBy { fileClient.getVedleggFile("ref") }.isInstanceOf(AttachmentNotFoundException::class.java)
    }

    @Test
    fun `server error from file store is not mapped to AttachmentNotFoundException`() {
        val fileClient = FileClient(fileWebClient = webClientReturning(HttpStatus.INTERNAL_SERVER_ERROR), tokenUtil = tokenUtil)

        assertThatThrownBy { fileClient.getVedleggFile("ref") }
            .isInstanceOf(WebClientResponseException.InternalServerError::class.java)
    }

    private fun webClientReturning(status: HttpStatus): WebClient =
        WebClient
            .builder()
            .exchangeFunction(ExchangeFunction { Mono.just(ClientResponse.create(status).build()) })
            .build()
}
