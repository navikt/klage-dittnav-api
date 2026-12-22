package no.nav.klage.domain

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class EventTest {
    @Test
    fun `reads internal event`() {
        assertThat(jsonToEvent("""{"klageAnkeId":"k","name":"journalpostId","id":"i","data":"123"}"""))
            .isEqualTo(Event(klageAnkeId = "k", name = "journalpostId", id = "i", data = "123"))
    }
}
