package cn.firco.vaadmin.remotebrowser;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.select.Select;
import org.junit.jupiter.api.Test;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RemoteBrowserViewerTest {
    @Test
    void rendersBrowserControlsWithoutLoadingConfiguration() {
        RemoteBrowser browser = mock(RemoteBrowser.class);
        when(browser.streamPath()).thenReturn("/stream");

        RemoteBrowserViewer viewer = new RemoteBrowserViewer(browser);

        assertThat(descendants(viewer).anyMatch(Select.class::isInstance)).isFalse();
        assertThat(descendants(viewer).filter(Button.class::isInstance).map(Button.class::cast).map(Button::getText))
                .containsExactly("启动浏览器", "关闭会话");
        verify(browser).streamPath();
        verifyNoMoreInteractions(browser);
    }

    @Test
    void defaultLaunchCreatesIndependentPrivateSessionsAndPersistentLaunchIsExplicit() {
        RemoteBrowser browser = mock(RemoteBrowser.class);
        RemoteBrowserSession first = mock(RemoteBrowserSession.class);
        RemoteBrowserSession second = mock(RemoteBrowserSession.class);
        RemoteBrowserSession persistent = mock(RemoteBrowserSession.class);
        BrowserProfileId profile = new BrowserProfileId("custom");
        when(browser.streamPath()).thenReturn("/stream");
        when(browser.openPrivate(BrowserProfileId.DEFAULT, RemoteBrowserViewer.DEFAULT_URL)).thenReturn(first);
        when(browser.openPrivate(profile, "https://example.org/")).thenReturn(second);
        when(browser.open(profile, "https://example.org/")).thenReturn(persistent);
        when(first.sessionId()).thenReturn("first");
        when(second.sessionId()).thenReturn("second");
        when(persistent.sessionId()).thenReturn("persistent");

        RemoteBrowserViewer one = new RemoteBrowserViewer(browser);
        RemoteBrowserViewer two = new RemoteBrowserViewer(browser);
        try {
            button(one, "启动浏览器").click();
            two.setProfile(profile);
            two.setInitialUrl("https://example.org/");
            two.openPrivate();
            verify(browser).openPrivate(BrowserProfileId.DEFAULT, RemoteBrowserViewer.DEFAULT_URL);
            verify(browser).openPrivate(profile, "https://example.org/");
            verify(browser, never()).open(any(), anyString());
            assertThat(sessionId(one)).isEqualTo("first");
            assertThat(sessionId(two)).isEqualTo("second");

            two.openPersistent();
            verify(second).close();
            verify(first, never()).close();
            verify(browser).open(profile, "https://example.org/");
            assertThat(sessionId(two)).isEqualTo("persistent");
        } finally {
            one.close();
            two.close();
        }
        verify(first).close();
        verify(persistent).close();
    }

    private static String sessionId(RemoteBrowserViewer viewer) {
        return descendants(viewer).filter(BrowserStreamComponent.class::isInstance).findFirst().orElseThrow()
                .getElement().getProperty("sessionId");
    }

    private static Button button(RemoteBrowserViewer viewer, String text) {
        return descendants(viewer).filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElseThrow();
    }

    private static Stream<Component> descendants(Component root) {
        return Stream.concat(Stream.of(root), root.getChildren().flatMap(RemoteBrowserViewerTest::descendants));
    }
}
