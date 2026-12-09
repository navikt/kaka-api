package no.nav.klage.kaka.services

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import no.nav.klage.kaka.domain.KvalitetsvurderingReference
import no.nav.klage.kaka.domain.Saksdata
import no.nav.klage.kaka.domain.kvalitetsvurdering.v3.KvalitetsvurderingV3
import no.nav.klage.kaka.exceptions.MissingTilgangException
import no.nav.klage.kaka.exceptions.SaksdataFinalizedException
import no.nav.klage.kaka.exceptions.SaksdataNotFoundException
import no.nav.klage.kaka.exceptions.SectionedValidationErrorWithDetailsException
import no.nav.klage.kaka.repositories.KvalitetsvurderingV1Repository
import no.nav.klage.kaka.repositories.KvalitetsvurderingV2Repository
import no.nav.klage.kaka.repositories.KvalitetsvurderingV3Repository
import no.nav.klage.kaka.repositories.SaksdataRepository
import no.nav.klage.kodeverk.Source
import no.nav.klage.kodeverk.Type
import no.nav.klage.kodeverk.Utfall
import no.nav.klage.kodeverk.ytelse.Ytelse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Optional
import java.util.UUID
import java.util.stream.Stream

internal class SaksdataServiceTest {
    private val saksbehandlerIdent = "SAKSBEHANDLER_IDENT"
    private val otherIdent = "OTHER_IDENT"
    private val oldModified = LocalDateTime.of(2020, 1, 2, 3, 4)

    val saksdataRepository = mockk<SaksdataRepository>()
    private val kvalitetsvurderingV1Repository = mockk<KvalitetsvurderingV1Repository>()
    private val kvalitetsvurderingV2Repository = mockk<KvalitetsvurderingV2Repository>()
    private val kvalitetsvurderingV3Repository = mockk<KvalitetsvurderingV3Repository>()
    private val kvalitetsvurderingV1Service = mockk<KvalitetsvurderingV1Service>(relaxed = true)
    private val kvalitetsvurderingV2Service = mockk<KvalitetsvurderingV2Service>(relaxed = true)
    private val kvalitetsvurderingV3Service = mockk<KvalitetsvurderingV3Service>(relaxed = true)

    private val saksdataService = createSaksdataService(LocalDate.now().plusDays(1))

    private fun createSaksdataService(sakstype2027Date: LocalDate) =
        SaksdataService(
            saksdataRepository = saksdataRepository,
            kvalitetsvurderingV1Repository = kvalitetsvurderingV1Repository,
            kvalitetsvurderingV2Repository = kvalitetsvurderingV2Repository,
            kvalitetsvurderingV1Service = kvalitetsvurderingV1Service,
            kvalitetsvurderingV2Service = kvalitetsvurderingV2Service,
            tokenUtil = mockk(),
            rolleMapper = mockk(),
            kakaVersion2Date = LocalDate.now().minusYears(1),
            kvalitetsvurderingV3Repository = kvalitetsvurderingV3Repository,
            kvalitetsvurderingV3Service = kvalitetsvurderingV3Service,
            kakaVersion3Date = LocalDate.now(),
            sakstype2027Date = sakstype2027Date,
            klageLookupClient = mockk(),
            saksbehandlerService = mockk(),
        )

    @BeforeEach
    fun beforeEach() {
        every { saksdataRepository.findById(any()) } returns
            Optional.of(
                Saksdata(
                    utfoerendeSaksbehandler = saksbehandlerIdent,
                    tilknyttetEnhet = "4295",
                    kvalitetsvurderingReference =
                        KvalitetsvurderingReference(
                            id = UUID.randomUUID(),
                            version = 1,
                        ),
                ),
            )
    }

    @Test
    fun `both reset entry points reject finalized saksdata without repository writes`() {
        val finalizedSaksdata =
            Saksdata(
                utfoerendeSaksbehandler = saksbehandlerIdent,
                tilknyttetEnhet = "4295",
                avsluttetAvSaksbehandler = LocalDateTime.now(),
                kvalitetsvurderingReference = KvalitetsvurderingReference(id = UUID.randomUUID(), version = 1),
            )
        every { saksdataRepository.findById(any()) } returns Optional.of(finalizedSaksdata)

        assertThrows<SaksdataFinalizedException> {
            saksdataService.resetKvalitetsvurdering(saksdataId = finalizedSaksdata.id, innloggetSaksbehandler = saksbehandlerIdent)
        }
        assertThrows<SaksdataFinalizedException> {
            saksdataService.resetKvalitetsvurderingForSystem(finalizedSaksdata.id)
        }

        verifyNoResetWrites()
    }

    @Test
    fun `both reset entry points reject missing saksdata`() {
        every { saksdataRepository.findById(any()) } returns Optional.empty()
        val missingId = UUID.randomUUID()

        assertThrows<SaksdataNotFoundException> {
            saksdataService.resetKvalitetsvurdering(saksdataId = missingId, innloggetSaksbehandler = saksbehandlerIdent)
        }
        assertThrows<SaksdataNotFoundException> {
            saksdataService.resetKvalitetsvurderingForSystem(missingId)
        }

        verifyNoResetWrites()
    }

    @Test
    fun `reset rejects another saksbehandler without repository writes`() {
        assertThrows<MissingTilgangException> {
            saksdataService.resetKvalitetsvurdering(saksdataId = UUID.randomUUID(), innloggetSaksbehandler = otherIdent)
        }

        verifyNoResetWrites()
    }

    @Test
    fun `throws exception if not allowed to delete`() {
        assertThrows<MissingTilgangException> {
            saksdataService.deleteSaksdata(saksdataId = UUID.randomUUID(), innloggetSaksbehandler = otherIdent)
        }
    }

    @ParameterizedTest
    @MethodSource("searchCutoffCases")
    fun `search returns only klage from the cutoff for both completion statuses`(
        fullfoert: Boolean,
        cutoff: LocalDate,
    ) {
        val anke = saksdataWithOwner().apply { sakstype = Type.ANKE_FOER_2027 }
        val klage = saksdataWithOwner().apply { sakstype = Type.KLAGE }
        val results = listOf(anke, klage)
        if (fullfoert) {
            every {
                saksdataRepository.findByUtfoerendeSaksbehandlerAndAvsluttetAvSaksbehandlerGreaterThanEqualOrderByModified(
                    saksbehandlerIdent = saksbehandlerIdent,
                    fromDate = today.minusDays(7).atStartOfDay(),
                )
            } returns results
        } else {
            every {
                saksdataRepository.findByUtfoerendeSaksbehandlerAndAvsluttetAvSaksbehandlerIsNullOrderByCreated(saksbehandlerIdent)
            } returns results
        }

        val hits = createSaksdataService(cutoff).search(saksbehandlerIdent = saksbehandlerIdent, fullfoert = fullfoert, daysSince = null)

        assertThat(hits).containsExactlyElementsOf(if (cutoff > today) results else listOf(klage))
    }

    @ParameterizedTest
    @MethodSource("rejectedSakstypeCases")
    fun `rejects non klage sakstype on and after cutoff without mutation`(
        sakstype: Type,
        cutoff: LocalDate,
    ) {
        val saksdata =
            Saksdata(
                utfoerendeSaksbehandler = saksbehandlerIdent,
                tilknyttetEnhet = "4295",
                sakstype = Type.KLAGE,
                modified = oldModified,
                kvalitetsvurderingReference = KvalitetsvurderingReference(id = UUID.randomUUID(), version = 3),
            )
        every { saksdataRepository.findById(saksdata.id) } returns Optional.of(saksdata)

        val exception =
            assertThrows<SectionedValidationErrorWithDetailsException> {
                createSaksdataService(cutoff).setSakstype(
                    saksdataId = saksdata.id,
                    sakstype = sakstype,
                    innloggetSaksbehandler = saksbehandlerIdent,
                )
            }

        assertThat(exception.title).isEqualTo("Validation error")
        assertThat(exception.sections).containsExactly(
            no.nav.klage.kaka.exceptions.ValidationSection(
                section = "saksdata",
                properties =
                    listOf(
                        no.nav.klage.kaka.exceptions.InvalidProperty(
                            field = "sakstype",
                            reason = "Bare klage er tillatt som sakstype.",
                        ),
                    ),
            ),
        )
        assertThat(saksdata.sakstype).isEqualTo(Type.KLAGE)
        assertThat(saksdata.modified).isEqualTo(oldModified)
    }

    @ParameterizedTest
    @MethodSource("allCutoffCases")
    fun `accepts klage for every cutoff date`(cutoff: LocalDate) {
        val saksdata = saksdataWithOwner().apply { sakstype = Type.ANKE_FOER_2027 }
        every { saksdataRepository.findById(saksdata.id) } returns Optional.of(saksdata)

        val result =
            createSaksdataService(cutoff).setSakstype(
                saksdataId = saksdata.id,
                sakstype = Type.KLAGE,
                innloggetSaksbehandler = saksbehandlerIdent,
            )

        assertThat(result.sakstype).isEqualTo(Type.KLAGE)
    }

    @Test
    fun `accepts non klage sakstype before cutoff`() {
        val saksdata = saksdataWithOwner()
        every { saksdataRepository.findById(saksdata.id) } returns Optional.of(saksdata)

        val result =
            createSaksdataService(today.plusDays(1)).setSakstype(
                saksdataId = saksdata.id,
                sakstype = Type.ANKE_ETTER_2027,
                innloggetSaksbehandler = saksbehandlerIdent,
            )

        assertThat(result.sakstype).isEqualTo(Type.ANKE_ETTER_2027)
    }

    @Test
    fun `set sakstype still checks missing access and finalization before cutoff validation`() {
        val id = UUID.randomUUID()
        every { saksdataRepository.findById(id) } returns Optional.empty()
        assertThrows<SaksdataNotFoundException> {
            createSaksdataService(today).setSakstype(
                saksdataId = id,
                sakstype = Type.OMGJOERINGSKRAV,
                innloggetSaksbehandler = saksbehandlerIdent,
            )
        }

        val unauthorized = saksdataWithOwner().apply { utfoerendeSaksbehandler = otherIdent }
        every { saksdataRepository.findById(unauthorized.id) } returns Optional.of(unauthorized)
        assertThrows<MissingTilgangException> {
            createSaksdataService(today).setSakstype(
                saksdataId = unauthorized.id,
                sakstype = Type.OMGJOERINGSKRAV,
                innloggetSaksbehandler = saksbehandlerIdent,
            )
        }

        val finalized = saksdataWithOwner().apply { avsluttetAvSaksbehandler = oldModified }
        every { saksdataRepository.findById(finalized.id) } returns Optional.of(finalized)
        assertThrows<SaksdataFinalizedException> {
            createSaksdataService(today).setSakstype(
                saksdataId = finalized.id,
                sakstype = Type.OMGJOERINGSKRAV,
                innloggetSaksbehandler = saksbehandlerIdent,
            )
        }
    }

    @ParameterizedTest
    @MethodSource("cutoffAndAfterCases")
    fun `incoming klage cleans up existing version 3 assessment on and after cutoff`(cutoff: LocalDate) {
        val saksdata = incomingSaksdata()
        every { saksdataRepository.findOneByKvalitetsvurderingReferenceId(any()) } returns saksdata

        createSaksdataService(cutoff).handleIncomingCompleteSaksdata(
            sakenGjelder = "TEST_SAK",
            sakstype = Type.KLAGE,
            ytelse = Ytelse.OMS_OMP,
            mottattVedtaksinstans = null,
            vedtaksinstansEnhet = null,
            mottattKlageinstans = today,
            utfall = Utfall.STADFESTELSE,
            hjemler = emptyList(),
            utfoerendeSaksbehandler = saksbehandlerIdent,
            tilknyttetEnhet = "4295",
            kvalitetsvurderingId = saksdata.kvalitetsvurderingReference.id,
            avsluttetAvSaksbehandler = LocalDateTime.now(),
            source = Source.KABAL,
            tilbakekreving = false,
            version = 3,
        )

        verify(exactly = 1) { kvalitetsvurderingV3Service.cleanUpKvalitetsvurdering(saksdata.kvalitetsvurderingReference.id) }
        verify(exactly = 0) { kvalitetsvurderingV3Repository.save(any()) }
    }

    @ParameterizedTest
    @MethodSource("newSakstypeCutoffCases")
    fun `incoming version 3 clears assessment for new sakstyper on and after cutoff and retains sakstype`(
        sakstype: Type,
        cutoff: LocalDate,
    ) {
        val saksdata = incomingSaksdata()
        every { saksdataRepository.findOneByKvalitetsvurderingReferenceId(any()) } returns saksdata
        val assessmentSlot = slot<KvalitetsvurderingV3>()
        every { kvalitetsvurderingV3Repository.save(capture(assessmentSlot)) } answers { firstArg() }

        val result =
            createSaksdataService(cutoff).handleIncomingCompleteSaksdata(
                sakenGjelder = "TEST_SAK",
                sakstype = sakstype,
                ytelse = Ytelse.OMS_OMP,
                mottattVedtaksinstans = null,
                vedtaksinstansEnhet = null,
                mottattKlageinstans = today,
                utfall = Utfall.STADFESTELSE,
                hjemler = emptyList(),
                utfoerendeSaksbehandler = saksbehandlerIdent,
                tilknyttetEnhet = "4295",
                kvalitetsvurderingId = saksdata.kvalitetsvurderingReference.id,
                avsluttetAvSaksbehandler = LocalDateTime.now(),
                source = Source.KABAL,
                tilbakekreving = false,
                version = 3,
            )

        assertThat(assessmentSlot.captured.id).isEqualTo(saksdata.kvalitetsvurderingReference.id)
        assertThat(assessmentSlot.captured.saerregelverkAutomatiskVedtak).isFalse()
        assertThat(assessmentSlot.captured.saerregelverk).isNull()
        assertThat(result.sakstype).isEqualTo(sakstype)
        verify(exactly = 0) { kvalitetsvurderingV3Service.cleanUpKvalitetsvurdering(any()) }
    }

    @ParameterizedTest
    @MethodSource("newSakstypeVersionCases")
    fun `incoming new sakstyper keep v1 and v2 cleanup behavior`(
        sakstype: Type,
        version: Int,
    ) {
        val saksdata = incomingSaksdata()
        every { saksdataRepository.findOneByKvalitetsvurderingReferenceId(any()) } returns saksdata

        createSaksdataService(today.minusDays(1)).handleIncomingCompleteSaksdata(
            sakenGjelder = "TEST_SAK",
            sakstype = sakstype,
            ytelse = Ytelse.OMS_OMP,
            mottattVedtaksinstans = null,
            vedtaksinstansEnhet = null,
            mottattKlageinstans = today,
            utfall = Utfall.STADFESTELSE,
            hjemler = emptyList(),
            utfoerendeSaksbehandler = saksbehandlerIdent,
            tilknyttetEnhet = "4295",
            kvalitetsvurderingId = saksdata.kvalitetsvurderingReference.id,
            avsluttetAvSaksbehandler = LocalDateTime.now(),
            source = Source.KABAL,
            tilbakekreving = false,
            version = version,
        )

        when (version) {
            1 -> verify(exactly = 1) { kvalitetsvurderingV1Service.cleanUpKvalitetsvurdering(saksdata.kvalitetsvurderingReference.id) }
            2 -> verify(exactly = 1) { kvalitetsvurderingV2Service.cleanUpKvalitetsvurdering(saksdata.kvalitetsvurderingReference.id) }
        }
        verify(exactly = 0) { kvalitetsvurderingV3Repository.save(any()) }
    }

    @ParameterizedTest
    @MethodSource("existingExclusionCases")
    fun `incoming preserves existing sakstype and outcome exclusions`(
        sakstype: Type,
        utfall: Utfall,
    ) {
        val saksdata = incomingSaksdata()
        every { saksdataRepository.findOneByKvalitetsvurderingReferenceId(any()) } returns saksdata
        every { kvalitetsvurderingV3Repository.save(any()) } answers { firstArg() }

        val result =
            createSaksdataService(today.minusDays(1)).handleIncomingCompleteSaksdata(
                sakenGjelder = "TEST_SAK",
                sakstype = sakstype,
                ytelse = Ytelse.OMS_OMP,
                mottattVedtaksinstans = null,
                vedtaksinstansEnhet = null,
                mottattKlageinstans = today,
                utfall = utfall,
                hjemler = emptyList(),
                utfoerendeSaksbehandler = saksbehandlerIdent,
                tilknyttetEnhet = "4295",
                kvalitetsvurderingId = saksdata.kvalitetsvurderingReference.id,
                avsluttetAvSaksbehandler = LocalDateTime.now(),
                source = Source.KABAL,
                tilbakekreving = false,
                version = 3,
            )

        assertThat(result.sakstype).isEqualTo(sakstype)
        verify(exactly = 1) { kvalitetsvurderingV3Repository.save(any()) }
        verify(exactly = 0) { kvalitetsvurderingV3Service.cleanUpKvalitetsvurdering(any()) }
    }

    private fun incomingSaksdata() =
        Saksdata(
            utfoerendeSaksbehandler = saksbehandlerIdent,
            tilknyttetEnhet = "4295",
            kvalitetsvurderingReference = KvalitetsvurderingReference(id = UUID.randomUUID(), version = 3),
            modified = oldModified,
        )

    private fun saksdataWithOwner() =
        Saksdata(
            utfoerendeSaksbehandler = saksbehandlerIdent,
            tilknyttetEnhet = "4295",
            kvalitetsvurderingReference = KvalitetsvurderingReference(id = UUID.randomUUID(), version = 3),
        )

    private fun verifyNoResetWrites() {
        verify(exactly = 0) { saksdataRepository.save(any()) }
        verify(exactly = 0) { kvalitetsvurderingV1Repository.save(any()) }
        verify(exactly = 0) { kvalitetsvurderingV1Repository.deleteById(any()) }
        verify(exactly = 0) { kvalitetsvurderingV2Repository.save(any()) }
        verify(exactly = 0) { kvalitetsvurderingV2Repository.deleteById(any()) }
        verify(exactly = 0) { kvalitetsvurderingV3Repository.save(any()) }
        verify(exactly = 0) { kvalitetsvurderingV3Repository.deleteById(any()) }
    }

    private companion object {
        val today: LocalDate = LocalDate.now()
        private val newSakstyper =
            listOf(
                Type.ANKE_FOER_2027,
            )

        @JvmStatic
        fun searchCutoffCases(): Stream<Arguments> =
            listOf(false, true)
                .flatMap { fullfoert ->
                    listOf(today.plusDays(1), today, today.minusDays(1)).map { cutoff -> Arguments.of(fullfoert, cutoff) }
                }.stream()

        @JvmStatic
        fun rejectedSakstypeCases(): Stream<Arguments> =
            newSakstyper
                .flatMap { sakstype -> listOf(today, today.minusDays(1)).map { cutoff -> Arguments.of(sakstype, cutoff) } }
                .stream()

        @JvmStatic
        fun allCutoffCases(): Stream<Arguments> =
            listOf(today.plusDays(1), today, today.minusDays(1))
                .map { Arguments.of(it) }
                .stream()

        @JvmStatic
        fun cutoffAndAfterCases(): Stream<Arguments> =
            listOf(today, today.minusDays(1))
                .map { Arguments.of(it) }
                .stream()

        @JvmStatic
        fun newSakstypeCases(): Stream<Arguments> = newSakstyper.map { Arguments.of(it) }.stream()

        @JvmStatic
        fun newSakstypeCutoffCases(): Stream<Arguments> =
            newSakstyper
                .flatMap { sakstype -> listOf(today, today.minusDays(1)).map { cutoff -> Arguments.of(sakstype, cutoff) } }
                .stream()

        @JvmStatic
        fun newSakstypeVersionCases(): Stream<Arguments> =
            newSakstyper.flatMap { sakstype -> listOf(1, 2).map { version -> Arguments.of(sakstype, version) } }.stream()

        @JvmStatic
        fun existingExclusionCases(): Stream<Arguments> =
            listOf(
                Arguments.of(Type.BEHANDLING_ETTER_TRYGDERETTEN_OPPHEVET, Utfall.STADFESTELSE),
                Arguments.of(Type.OMGJOERINGSKRAV, Utfall.STADFESTELSE),
                Arguments.of(Type.BEGJAERING_OM_GJENOPPTAK_FOER_2027, Utfall.STADFESTELSE),
                Arguments.of(Type.ANKE_FOER_2027, Utfall.TRUKKET),
            ).stream()
    }
}
