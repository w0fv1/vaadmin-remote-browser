package cn.firco.vaadmin.remotebrowser;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.select.Select;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RemoteBrowserViewerTest {
    @TempDir Path profileRoot;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void opensViewerAndLaunchesBrowserWithProxyProvider(boolean configured) {
        BrowserProxyProvider.Node node = new BrowserProxyProvider.Node("tokyo", "Tokyo");
        List<String> acquired = new ArrayList<>();
        BrowserProxyProvider provider = new BrowserProxyProvider() {
            @Override public List<Node> nodes() {
                return configured ? List.of(node) : List.of();
            }

            @Override public Optional<String> defaultNode(BrowserProfileId id) {
                return configured ? Optional.of(node.id()) : Optional.empty();
            }

            @Override public void saveDefaultNode(BrowserProfileId id, Optional<String> selected) {
                throw new UnsupportedOperationException();
            }

            @Override public Lease acquire(String id) {
                acquired.add(id);
                return new Lease() {
                    @Override public URI endpoint() { return URI.create("http://127.0.0.1:1"); }
                    @Override public void close() {}
                };
            }
        };
        BrowserRuntimeProperties properties = new BrowserRuntimeProperties(
                BrowserMode.HEADLESS, BrowserChannel.CHROME, profileRoot, null);
        RemoteBrowserViewer viewer = new RemoteBrowserViewer(RemoteBrowser.create(properties, provider));
        Select<?> picker = descendants(viewer)
                .filter(component -> component instanceof Select<?> select && select.getLabel().equals("Profile 默认代理"))
                .map(component -> (Select<?>) component)
                .findFirst().orElseThrow();
        assertThat(picker.getEmptySelectionCaption()).isEqualTo("系统代理");
        assertThat(picker.getValue()).isEqualTo(configured ? node : null);
        viewer.setInitialUrl("about:blank");
        try {
            viewer.open();
            assertThat(descendants(viewer).filter(BrowserStreamComponent.class::isInstance).findFirst().orElseThrow()
                    .getElement().getProperty("sessionId")).isNotBlank();
            assertThat(acquired).containsExactlyElementsOf(configured ? List.of("tokyo") : List.of());
        } finally {
            viewer.close();
        }
    }

    @Test
    void defaultLaunchCreatesIndependentPrivateSessionsAndPersistentLaunchIsExplicit() {
        RemoteBrowser browser = mock(RemoteBrowser.class);
        RemoteBrowserSession first = mock(RemoteBrowserSession.class);
        RemoteBrowserSession second = mock(RemoteBrowserSession.class);
        RemoteBrowserSession persistent = mock(RemoteBrowserSession.class);
        when(browser.profiles()).thenReturn(List.of(BrowserProfileId.DEFAULT));
        when(browser.streamPath()).thenReturn("/stream");
        when(browser.openPrivate(BrowserProfileId.DEFAULT, RemoteBrowserViewer.DEFAULT_URL))
                .thenReturn(first, second);
        when(browser.open(BrowserProfileId.DEFAULT, RemoteBrowserViewer.DEFAULT_URL))
                .thenReturn(persistent);
        when(first.sessionId()).thenReturn("first");
        when(second.sessionId()).thenReturn("second");
        when(persistent.sessionId()).thenReturn("persistent");

        RemoteBrowserViewer one = new RemoteBrowserViewer(browser);
        RemoteBrowserViewer two = new RemoteBrowserViewer(browser);
        try {
            button(one, "启动浏览器").click();
            two.open();
            verify(browser, times(2)).openPrivate(BrowserProfileId.DEFAULT, RemoteBrowserViewer.DEFAULT_URL);
            verify(browser, never()).open(any(), anyString());
            assertThat(descendants(one).filter(BrowserStreamComponent.class::isInstance).findFirst().orElseThrow()
                    .getElement().getProperty("sessionId")).isEqualTo("first");
            assertThat(descendants(two).filter(BrowserStreamComponent.class::isInstance).findFirst().orElseThrow()
                    .getElement().getProperty("sessionId")).isEqualTo("second");

            button(one, "启动持久会话").click();
            verify(first).close();
            verify(second, never()).close();
            verify(browser).open(BrowserProfileId.DEFAULT, RemoteBrowserViewer.DEFAULT_URL);
        } finally {
            one.close();
            two.close();
        }
    }

    private static Button button(RemoteBrowserViewer viewer, String text) {
        return descendants(viewer).filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow();
    }

    private static Stream<Component> descendants(Component root) {
        return Stream.concat(Stream.of(root), root.getChildren().flatMap(RemoteBrowserViewerTest::descendants));
    }
}
