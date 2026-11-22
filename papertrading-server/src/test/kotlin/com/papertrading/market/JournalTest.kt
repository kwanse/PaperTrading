package com.papertrading.market

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.papertrading.storage.DurableJournal
import com.papertrading.storage.JournalLimits
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class JournalTest {
    @TempDir lateinit var directory: Path
    private val mapper = jacksonObjectMapper()
    private val limits = JournalLimits(100, 0)

    @Test fun `reopen retains producer sequence and unacknowledged records`() {
        val record = JournalRecord(RecordKind.FX, time = 1000, rate = 1400.toBigDecimal())
        val producer = DurableJournal(directory, mapper, limits).use { journal ->
            journal.append(listOf(record))
            journal.producer
        }
        DurableJournal(directory, mapper, limits).use { journal ->
            assertThat(journal.producer).isEqualTo(producer)
            assertThat(journal.read(10)).containsExactly(JournalEntry(1, record))
            journal.append(listOf(record.copy(rate = 1500.toBigDecimal())))
            journal.acknowledge(1)
            assertThat(journal.read(10).map { it.sequence }).containsExactly(2)
            assertThat(journal.read(10).single().record.rate).isEqualByComparingTo("1500")
        }
    }
}
