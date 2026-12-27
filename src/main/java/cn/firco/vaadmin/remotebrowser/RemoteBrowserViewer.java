package cn.firco.vaadmin.remotebrowser;

import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;

import java.util.Objects;

public final class RemoteBrowserViewer extends VerticalLayout {
    public static final String DEFAULT_URL = "https://example.com/";

    private static final System.Logger LOG = System.getLogger(RemoteBrowserViewer.class.getName());
    private final RemoteBrowser browser;
    private final Button start = new Button("启动浏览器", event -> open());
    private final Button stop = new Button("关闭会话", event -> close());
    private final Div error = new Div();
    private final BrowserStreamComponent stream = new BrowserStreamComponent();
    private BrowserProfileId profile = BrowserProfileId.DEFAULT;
    private String initialUrl = DEFAULT_URL;
    private RemoteBrowserSession session;

    public RemoteBrowserViewer(RemoteBrowser browser) {
        this.browser = browser;
        stream.setStreamPath(browser.streamPath());
        setSizeFull();
        setSpacing(true);
        HorizontalLayout actions = new HorizontalLayout(start, stop);
        actions.setPadding(false);
        error.setVisible(false);
        error.getElement().setAttribute("role", "alert");
        add(actions, error, stream);
        expand(stream);
    }

    public void setInitialUrl(String url) {
        initialUrl = url == null || url.isBlank() ? DEFAULT_URL : url.trim();
    }

    public void setProfile(BrowserProfileId profileId) {
        profile = Objects.requireNonNull(profileId);
    }

    public void open() {
        openPrivate();
    }

    public void openPrivate() {
        open(true);
    }

    public void openPersistent() {
        open(false);
    }

    public void close() {
        if (session != null) {
            session.close();
            session = null;
        }
        stream.setSessionId(null);
        start.setText("启动浏览器");
        error.setVisible(false);
    }

    @Override
    protected void onDetach(DetachEvent detachEvent) {
        close();
    }

    private void open(boolean requestedPrivate) {
        close();
        try {
            session = requestedPrivate
                    ? browser.openPrivate(profile, initialUrl)
                    : browser.open(profile, initialUrl);
            stream.setSessionId(session.sessionId());
            start.setText("重启浏览器");
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "启动远程浏览器失败", failure);
            error.setText("无法启动浏览器，请检查配置并重试");
            error.setVisible(true);
        }
    }
}
