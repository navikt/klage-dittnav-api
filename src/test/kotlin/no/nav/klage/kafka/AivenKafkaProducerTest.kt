package no.nav.klage.kafka

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import no.nav.klage.createTestAggregatedKlageAnke
import no.nav.klage.domain.klage.AggregatedKlageAnke
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.support.SendResult
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CompletableFuture

class AivenKafkaProducerTest {
    private val kafkaTemplate: KafkaTemplate<String, String> = mockk()
    private val producer = AivenKafkaProducer(aivenKafkaTemplate = kafkaTemplate).apply { topic = "test-topic" }

    @Test
    fun `sendToKafka returns when broker acknowledges`() {
        every { kafkaTemplate.send("test-topic", any<String>()) } returns
            CompletableFuture.completedFuture(mockk<SendResult<String, String>>())

        assertDoesNotThrow { producer.sendToKafka(createTestAggregatedKlageAnke()) }
    }

    @Test
    fun `sendToKafka throws KafkaSendException when send fails`() {
        every { kafkaTemplate.send("test-topic", any<String>()) } returns
            CompletableFuture.failedFuture(RuntimeException("broker unavailable"))

        assertThrows<KafkaSendException> { producer.sendToKafka(createTestAggregatedKlageAnke()) }
    }

    @Test
    fun `payload sent to Kafka keeps format`() {
        val payload = slot<String>()
        every { kafkaTemplate.send("test-topic", capture(payload)) } returns
            CompletableFuture.completedFuture(mockk<SendResult<String, String>>())

        producer.sendToKafka(
            createTestAggregatedKlageAnke(id = UUID.fromString("00000000-0000-0000-0000-000000000001")).copy(
                dato = LocalDate.of(2024, 1, 2),
                vedlegg = listOf(AggregatedKlageAnke.Vedlegg(tittel = "Vedlegg", ref = "ref-1")),
                sak = AggregatedKlageAnke.Sak(sakstype = "FAGSAK", fagsaksystem = "AO01", fagsakid = "fagsak-1"),
                klageAnkeType = AggregatedKlageAnke.KlageAnkeType.ANKE,
            ),
        )

        assertThat(payload.captured).isEqualTo(
            """{"id":"00000000-0000-0000-0000-000000000001","identifikasjonsnummer":"12345678910",""" +
                """"fornavn":"Test","mellomnavn":"","etternavn":"Testesen","vedtak":"Ikke angitt","dato":"2024-01-02",""" +
                """"begrunnelse":"fritekst","ytelse":"Arbeidsavklaringspenger","vedlegg":[{"tittel":"Vedlegg","ref":"ref-1"}],""" +
                """"userSaksnummer":null,"internalSaksnummer":null,""" +
                """"sak":{"sakstype":"FAGSAK","fagsaksystem":"AO01","fagsakid":"fagsak-1"},"klageAnkeType":"ANKE",""" +
                """"fullmektigId":null,"innsendingsYtelseId":"ARBEIDSAVKLARINGSPENGER","ettersendelseTilKa":null}""",
        )
    }
}
