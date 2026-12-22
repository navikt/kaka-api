package no.nav.klage.kaka.repositories

import no.nav.klage.kaka.domain.kvalitetsvurdering.v3.KvalitetsvurderingV3
import no.nav.klage.kodeverk.hjemmel.Registreringshjemmel
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@ActiveProfiles("local")
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class KvalitetsvurderingV3ConcurrencyTest : PostgresIntegrationTestBase() {
    @Autowired
    lateinit var kvalitetsvurderingV3Repository: KvalitetsvurderingV3Repository

    @Autowired
    lateinit var transactionManager: PlatformTransactionManager

    private val createdIds = mutableListOf<UUID>()

    @AfterEach
    fun cleanup() {
        createdIds.forEach { kvalitetsvurderingV3Repository.deleteById(it) }
    }

    @Test
    fun `concurrent replacement of hjemler list does not cause duplicate key`() {
        val (hjemmelA, hjemmelB) = Registreringshjemmel.entries.take(2)
        val bothHjemler = setOf(hjemmelA, hjemmelB)
        val id =
            kvalitetsvurderingV3Repository
                .save(
                    KvalitetsvurderingV3(
                        saksbehandlingsreglerBegrunnelsespliktenBegrunnelsenNevnerIkkeAvgjoerendeHensynHjemlerList = setOf(hjemmelA),
                    ),
                ).id
                .also { createdIds += it }

        val txTemplate = TransactionTemplate(transactionManager)
        val firstHasFlushed = CountDownLatch(1)
        val secondIsWaiting = CountDownLatch(1)

        val first =
            CompletableFuture.runAsync {
                txTemplate.executeWithoutResult {
                    val kv = kvalitetsvurderingV3Repository.findByIdForUpdate(id)!!
                    kv.saksbehandlingsreglerBegrunnelsespliktenBegrunnelsenNevnerIkkeAvgjoerendeHensynHjemlerList = bothHjemler
                    kvalitetsvurderingV3Repository.flush()
                    firstHasFlushed.countDown()
                    secondIsWaiting.await(5, TimeUnit.SECONDS)
                    // Give the second transaction time to block on the row lock before we commit.
                    Thread.sleep(500)
                }
            }

        val second =
            CompletableFuture.runAsync {
                firstHasFlushed.await(5, TimeUnit.SECONDS)
                txTemplate.executeWithoutResult {
                    secondIsWaiting.countDown()
                    val kv = kvalitetsvurderingV3Repository.findByIdForUpdate(id)!!
                    kv.saksbehandlingsreglerBegrunnelsespliktenBegrunnelsenNevnerIkkeAvgjoerendeHensynHjemlerList = bothHjemler
                }
            }

        CompletableFuture.allOf(first, second).get(15, TimeUnit.SECONDS)

        val result = txTemplate.execute { kvalitetsvurderingV3Repository.findById(id).get() }!!
        assertThat(result.saksbehandlingsreglerBegrunnelsespliktenBegrunnelsenNevnerIkkeAvgjoerendeHensynHjemlerList)
            .containsExactlyInAnyOrder(hjemmelA, hjemmelB)
    }
}
