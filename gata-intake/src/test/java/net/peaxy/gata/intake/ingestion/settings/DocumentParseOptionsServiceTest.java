package net.peaxy.gata.intake.ingestion.settings;

import net.peaxy.gata.intake.ingestion.settings.DocumentParseOptionsService.DocumentParseOptions;
import net.peaxy.gata.intake.ingestion.settings.IngestionSettingsRepository.DocumentRef;
import net.peaxy.gata.intake.mineru.MineruProperties;
import net.peaxy.gata.intake.mineru.MineruProperties.OcrMode;
import net.peaxy.gata.intake.mineru.MineruProperties.ParseOptions;
import net.peaxy.gata.intake.mineru.MineruProperties.Tier;
import net.peaxy.gata.intake.mineru.ParseOverride;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DocumentParseOptionsServiceTest {

    private static final UUID DOCUMENT = UUID.fromString("0195f0c2-0000-7000-8000-00000000d0c1");
    private static final UUID PROJECT = UUID.fromString("0195f0c2-0000-7000-8000-0000000000a1");
    private static final UUID CUSTOMER = UUID.fromString("0195f0c2-0000-7000-8000-00000000000a");

    private IngestionSettingsRepository documents;
    private DocumentParseOptionsRepository options;
    private DocumentParseOptionsService service;

    @BeforeEach
    void setUp() {
        documents = mock(IngestionSettingsRepository.class);
        options = mock(DocumentParseOptionsRepository.class);
        MineruProperties props = new MineruProperties(MineruProperties.Mode.ROUTER, URI.create("http://mineru:8000"),
                List.of(), Duration.ofSeconds(10), Duration.ofSeconds(180), Duration.ofSeconds(3),
                Duration.ofSeconds(5), Duration.ofMinutes(45), Duration.ofMinutes(10),
                new ParseOptions(null, OcrMode.AUTO));
        service = new DocumentParseOptionsService(documents, options, props);
        when(documents.findDocument(DOCUMENT)).thenReturn(Optional.of(new DocumentRef(DOCUMENT, PROJECT, CUSTOMER, null)));
    }

    @Test
    void getShowsTheOverrideAndWhatTheNextParseSends() {
        when(options.override(DOCUMENT)).thenReturn(new ParseOverride(OcrMode.OCR, null));

        DocumentParseOptions answer = service.get(DOCUMENT);

        assertThat(answer.projectId()).isEqualTo(PROJECT);
        assertThat(answer.override()).isEqualTo(new ParseOverride(OcrMode.OCR, null));
        assertThat(answer.effective()).isEqualTo(new ParseOptions(null, OcrMode.OCR));
    }

    @Test
    void aDocumentWithoutAnOverrideFollowsTheConfiguration() {
        when(options.override(DOCUMENT)).thenReturn(ParseOverride.NONE);

        assertThat(service.get(DOCUMENT).effective()).isEqualTo(new ParseOptions(null, OcrMode.AUTO));
    }

    @Test
    void setStoresTheRequestAsGiven() {
        ParseOverride request = new ParseOverride(null, Tier.ADVANCED);

        DocumentParseOptions answer = service.set(DOCUMENT, request);

        verify(options).save(DOCUMENT, request);
        assertThat(answer.effective()).isEqualTo(new ParseOptions(Tier.ADVANCED, OcrMode.AUTO));
    }

    @Test
    void anEmptyRequestIsRefusedAndPointsToDelete() {
        assertThatThrownBy(() -> service.set(DOCUMENT, ParseOverride.NONE))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).contains("ocrMode").contains("tier").contains("DELETE");
                });
        verify(options, never()).save(any(), any());
    }

    @Test
    void clearRemovesTheOverride() {
        service.clear(DOCUMENT);

        verify(options).save(DOCUMENT, ParseOverride.NONE);
    }

    @Test
    void anUnknownDocumentIsNotFound() {
        UUID unknown = UUID.fromString("0195f0c2-0000-7000-8000-00000000dead");
        when(documents.findDocument(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.set(unknown, new ParseOverride(OcrMode.OCR, null)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.clear(unknown)).isInstanceOf(ResponseStatusException.class);
        verify(options, never()).save(any(), any());
    }
}
