package no.nav.klage.clients

import no.nav.klage.domain.exception.AttachmentNotFoundException
import no.nav.klage.util.TokenUtil
import no.nav.klage.util.getLogger
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.client.MultipartBodyBuilder
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.BodyInserters
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientResponseException
import org.springframework.web.reactive.function.client.bodyToMono
import reactor.core.publisher.Mono

@Component
class FileClient(
    private val fileWebClient: WebClient,
    private val tokenUtil: TokenUtil,
) {
    companion object {
        @Suppress("JAVA_CLASS_ON_COMPANION")
        private val logger = getLogger(javaClass.enclosingClass)
    }

    // TODO: Rydd i fillageret nå som vi ikke lenger trenger det.

    fun uploadVedleggFile(
        vedleggFile: ByteArray,
        tittel: String,
    ): String {
        logger.debug("Uploading attachment to file store.")

        val bodyBuilder = MultipartBodyBuilder()
        bodyBuilder.part("file", vedleggFile).filename(tittel)
        val response =
            fileWebClient
                .post()
                .uri { it.path("/attachment").build() }
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${tokenUtil.getAppAccessTokenWithKlageFileApiScope()}")
                .body(BodyInserters.fromMultipartData(bodyBuilder.build()))
                .retrieve()
                .bodyToMono<VedleggResponse>()
                .block()

        requireNotNull(response)

        logger.debug("Attachment uploaded to file store with id: {}", response.id)
        return response.id
    }

    fun getVedleggFile(vedleggRef: String): ByteArray {
        logger.debug("Fetching vedlegg file with vedlegg ref {}", vedleggRef)
        return fileWebClient
            .get()
            .uri { it.path("/attachment/{id}").build(vedleggRef) }
            .header(HttpHeaders.AUTHORIZATION, "Bearer ${tokenUtil.getAppAccessTokenWithKlageFileApiScope()}")
            .retrieve()
            .onStatus({ it == HttpStatus.NOT_FOUND }) { Mono.error(AttachmentNotFoundException()) }
            .bodyToMono<ByteArray>()
            .block() ?: throw RuntimeException("Attachment could not be fetched")
    }

    fun attachmentExists(vedleggRef: String): Boolean {
        logger.debug("Checking if vedlegg file exists with vedlegg ref {}", vedleggRef)
        return fileWebClient
            .get()
            .uri { it.path("/attachment/{id}/exists").build(vedleggRef) }
            .header(HttpHeaders.AUTHORIZATION, "Bearer ${tokenUtil.getAppAccessTokenWithKlageFileApiScope()}")
            .retrieve()
            .bodyToMono<Boolean>()
            .block() ?: throw RuntimeException("Could not check if attachment exists")
    }

    fun deleteVedleggFile(vedleggRef: String): Boolean {
        logger.debug("Deleting vedlegg file with vedlegg ref {}", vedleggRef)
        val deletedInFileStore =
            fileWebClient
                .delete()
                .uri { it.path("/attachment/{id}").build(vedleggRef) }
                .header(HttpHeaders.AUTHORIZATION, "Bearer ${tokenUtil.getAppAccessTokenWithKlageFileApiScope()}")
                .retrieve()
                .bodyToMono<Boolean>()
                .onErrorResume(WebClientResponseException.NotFound::class.java) { Mono.just(false) }
                .block() ?: throw RuntimeException("Could not delete attachment. Response was null.")

        if (deletedInFileStore) {
            logger.debug("Attachment successfully deleted in file store.")
        } else {
            logger.debug("Attachment $vedleggRef was not deleted in file store. File could be missing from filestore.")
        }

        return deletedInFileStore
    }
}

data class VedleggResponse(
    val id: String,
)
