package no.nav.klage.kaka.repositories

import jakarta.persistence.LockModeType
import no.nav.klage.kaka.domain.kvalitetsvurdering.v3.KvalitetsvurderingV3
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
interface KvalitetsvurderingV3Repository : JpaRepository<KvalitetsvurderingV3, UUID> {
    // Serializes concurrent writers. Hibernate replaces element collections with delete + insert,
    // which causes duplicate key errors when two transactions do it at the same time.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select k from KvalitetsvurderingV3 k where k.id = :id")
    fun findByIdForUpdate(id: UUID): KvalitetsvurderingV3?
}
