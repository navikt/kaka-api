package no.nav.klage.kaka.services

import jakarta.transaction.Transactional
import no.nav.klage.kaka.domain.kvalitetsvurdering.v2.KvalitetsvurderingV2
import no.nav.klage.kaka.exceptions.KvalitetsvurderingNotFoundException
import no.nav.klage.kaka.exceptions.MissingTilgangException
import no.nav.klage.kaka.exceptions.SaksdataFinalizedException
import no.nav.klage.kaka.repositories.KvalitetsvurderingV2Repository
import no.nav.klage.kaka.repositories.SaksdataRepository
import no.nav.klage.kaka.util.TokenUtil
import no.nav.klage.kaka.util.setFieldOnObject
import no.nav.klage.kodeverk.hjemmel.Registreringshjemmel
import org.springframework.dao.EmptyResultDataAccessException
import org.springframework.stereotype.Service
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.ArrayNode
import tools.jackson.databind.node.BooleanNode
import tools.jackson.databind.node.IntNode
import tools.jackson.databind.node.NullNode
import tools.jackson.databind.node.StringNode
import java.time.LocalDateTime
import java.util.UUID

@Service
@Transactional
class KvalitetsvurderingV2Service(
    private val kvalitetsvurderingV2Repository: KvalitetsvurderingV2Repository,
    private val saksdataRepository: SaksdataRepository,
    private val tokenUtil: TokenUtil,
) {
    fun createKvalitetsvurdering(): KvalitetsvurderingV2 =
        kvalitetsvurderingV2Repository.save(
            KvalitetsvurderingV2(),
        )

    fun getKvalitetsvurdering(kvalitetsvurderingId: UUID): KvalitetsvurderingV2 {
        val kvalitetsvurdering = kvalitetsvurderingV2Repository.findById(kvalitetsvurderingId)
        if (kvalitetsvurdering.isEmpty) {
            throw KvalitetsvurderingNotFoundException("Could not find kvalitetsvurdering with id $kvalitetsvurderingId")
        }
        return kvalitetsvurdering.get()
    }

    fun patchKvalitetsvurdering(
        kvalitetsvurderingId: UUID,
        input: JsonNode,
    ): KvalitetsvurderingV2 {
        val kvalitetsvurdering = getKvalitetsvurderingAndVerifyOwnershipAndNotFinalized(kvalitetsvurderingId)

        input.properties().forEach { (key, value) ->
            setFieldOnObject(obj = kvalitetsvurdering as Any, fieldToChange = key to getValue(value))
        }
        kvalitetsvurdering.modified = LocalDateTime.now()
        return kvalitetsvurdering
    }

    fun removeFieldsUnusedInAnke(kvalitetsvurderingId: UUID) {
        val kvalitetsvurdering = getKvalitetsvurderingForUpdate(kvalitetsvurderingId)
        kvalitetsvurdering.resetFieldsUnusedInAnke()
        kvalitetsvurdering.modified = LocalDateTime.now()
    }

    fun cleanUpKvalitetsvurdering(kvalitetsvurderingId: UUID) {
        val kvalitetsvurdering = getKvalitetsvurderingForUpdate(kvalitetsvurderingId)
        kvalitetsvurdering.cleanup()
        kvalitetsvurdering.modified = LocalDateTime.now()
    }

    fun deleteKvalitetsvurdering(id: UUID) {
        try {
            kvalitetsvurderingV2Repository.deleteById(id)
        } catch (e: EmptyResultDataAccessException) {
            throw KvalitetsvurderingNotFoundException("Could not find kvalitetsvurdering with id $id")
        }
    }

    private fun getKvalitetsvurderingForUpdate(kvalitetsvurderingId: UUID): KvalitetsvurderingV2 =
        kvalitetsvurderingV2Repository.findByIdForUpdate(kvalitetsvurderingId)
            ?: throw KvalitetsvurderingNotFoundException("Could not find kvalitetsvurdering with id $kvalitetsvurderingId")

    private fun getKvalitetsvurderingAndVerifyOwnershipAndNotFinalized(kvalitetsvurderingId: UUID): KvalitetsvurderingV2 =
        getKvalitetsvurderingForUpdate(kvalitetsvurderingId)
            .also {
                val saksdata = saksdataRepository.findOneByKvalitetsvurderingReferenceId(it.id)
                if (saksdata?.avsluttetAvSaksbehandler != null) {
                    throw SaksdataFinalizedException("Saksdata er allerede fullført")
                }
                if (saksdata != null && saksdata.utfoerendeSaksbehandler != tokenUtil.getIdent()) {
                    throw MissingTilgangException("Kvalitetsvurdering tilhører ikke innlogget saksbehandler")
                }
            }

    private fun getValue(node: JsonNode): Any? =
        when (node) {
            is IntNode -> {
                node.intValue()
            }

            is BooleanNode -> {
                node.booleanValue()
            }

            is StringNode -> {
                node.stringValue()
            }

            is NullNode -> {
                null
            }

            is ArrayNode -> {
                node
                    .elements()
                    .asSequence()
                    .map { Registreringshjemmel.of(getValue(it).toString()) }
                    .toSet()
            }

            else -> {
                error("not supported")
            }
        }
}
