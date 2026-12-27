package cn.firco.vaadmin.remotebrowser;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BrowserTabTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final CdpSession session = mock(CdpSession.class);
    private final Runnable remove = mock(Runnable.class);
    private final BrowserTab tab = new BrowserTab("tab", "target", session, mock(CdpConnection.class),
            mapper, BrowserMode.HEADLESS, 1, BrowserMediaPolicy.MUTE, null);
    private final CompletableFuture<Consumer<JsonNode>> events = new CompletableFuture<>();

    BrowserTabTest() {
        when(session.on(eq("Page.lifecycleEvent"), any())).thenAnswer(call -> {
            events.complete(call.getArgument(1));
            return remove;
        });
    }

    @Test
    void waitsForTheCurrentLoaderAndItsLoadEvent() throws Exception {
        when(session.call(eq("Page.navigate"), any())).thenReturn(mapper.createObjectNode().put("loaderId", "new"));
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<?> result = worker.submit(tab.prepareOpening("about:blank"));
            Consumer<JsonNode> listener = events.get(3, TimeUnit.SECONDS);
            listener.accept(mapper.createObjectNode().put("name", "load").put("loaderId", "old"));
            listener.accept(mapper.createObjectNode().put("name", "init").put("loaderId", "new"));
            assertThatThrownBy(() -> result.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            listener.accept(mapper.createObjectNode().put("name", "load").put("loaderId", "new"));
            result.get(3, TimeUnit.SECONDS);
        }
        assertThat(tab.loading()).isFalse();
        verify(remove).run();
    }

    @Test
    void loadCanArriveBeforeTheNavigationReply() {
        when(session.call(eq("Page.navigate"), any())).thenAnswer(call -> {
            events.get(3, TimeUnit.SECONDS).accept(mapper.createObjectNode().put("name", "load").put("loaderId", "early"));
            return mapper.createObjectNode().put("loaderId", "early");
        });
        tab.prepareOpening("about:blank").run();
        assertThat(tab.loading()).isFalse();
        verify(remove).run();
    }

    @Test
    void navigationFailureRemovesTheListenerWithoutRunningOrReplayingScripts() {
        when(session.call(eq("Page.navigate"), any())).thenReturn(mapper.createObjectNode().put("errorText", "ERR_ABORTED"));
        assertThatThrownBy(tab.prepareOpening("about:blank")::run).isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("ERR_ABORTED").hasRootCauseMessage("ERR_ABORTED");
        verify(session).call(eq("Page.navigate"), any());
        verify(session, never()).call(eq("Runtime.evaluate"), any());
        verify(remove).run();
        verify(session).call("Page.setLifecycleEventsEnabled", mapper.createObjectNode().put("enabled", false));
    }

    @Test
    void targetClosingDuringCleanupPreservesTheNavigationFailure() {
        IllegalStateException failure = new IllegalStateException("navigation interrupted");
        when(session.call(eq("Page.navigate"), any())).thenThrow(failure);
        when(session.call("Page.setLifecycleEventsEnabled", mapper.createObjectNode().put("enabled", false)))
                .thenThrow(new IllegalStateException("target closed"));
        assertThatThrownBy(tab.prepareOpening("about:blank")::run).isSameAs(failure);
        verify(remove).run();
    }

    @Test
    void newerTargetSupersedesQueuedOpeningAndDoesNotReplayItsScripts() {
        Runnable superseded = tab.prepareOpening("https://first.example/");
        tab.prepareOpening("https://second.example/");
        superseded.run();
        verify(session, never()).call(eq("Page.navigate"), any());
        verify(session, never()).call(eq("Runtime.evaluate"), any());
        assertThat(tab.loading()).isTrue();
        assertThat(tab.url()).isEqualTo("https://second.example/");
    }

    @Test
    void failedOpeningDoesNotPoisonScriptsAfterARefresh() {
        when(session.call(eq("Page.navigate"), any())).thenReturn(mapper.createObjectNode().put("errorText", "ERR_RESET"));
        assertThatThrownBy(tab.prepareOpening("https://site.example/")::run).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> tab.evaluateInDocument("document.title")).hasRootCauseMessage("ERR_RESET");
        verify(session, never()).call(eq("Runtime.evaluate"), any());
        tab.reload();
        tab.markLoaded();
        when(session.call(eq("Runtime.evaluate"), any())).thenReturn(mapper.readTree("{\"result\":{\"value\":\"recovered\"}}"));
        assertThat(tab.evaluateInDocument("document.title").asString()).isEqualTo("recovered");
    }

    @Test
    void sameDocumentReplyRequiresAValidFrameAndDoesNotWaitForAnotherLoad() {
        when(session.call(eq("Page.navigate"), any())).thenReturn(mapper.createObjectNode().put("frameId", "main"));
        tab.prepareOpening("https://site.example/#anchor").run();
        assertThat(tab.loading()).isFalse();
        when(session.call(eq("Page.navigate"), any())).thenReturn(mapper.createObjectNode());
        assertThatThrownBy(tab.prepareOpening("https://site.example/page")::run)
                .isInstanceOf(IllegalStateException.class);
    }
}
