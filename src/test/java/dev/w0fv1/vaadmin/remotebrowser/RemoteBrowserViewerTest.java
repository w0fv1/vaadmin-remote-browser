package dev.w0fv1.vaadmin.remotebrowser;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RemoteBrowserViewerTest {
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
