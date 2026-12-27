package cn.firco.vaadmin.remotebrowser;

import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public final class RemoteBrowserViewer extends VerticalLayout {
    public static final String DEFAULT_URL = "https://example.com/";

    private static final System.Logger LOG = System.getLogger(RemoteBrowserViewer.class.getName());
    private final RemoteBrowser browser;
    private final Select<BrowserProfileId> profile = new Select<>("浏览器配置");
    private final Select<BrowserProxyProvider.Node> defaultProxy = new Select<>("Profile 默认代理");
    private final Button start = new Button("启动浏览器", event -> open());
    private final Button persistentWindow = new Button("启动持久会话", event -> openPersistent());
    private final Button stop = new Button("关闭会话", event -> close());
    private final Div status = new Div();
    private final BrowserStreamComponent stream = new BrowserStreamComponent();
    private String initialUrl = DEFAULT_URL;
    private RemoteBrowserSession session;
    private BrowserProfileId activeProfile;
    private boolean privateMode;

    public RemoteBrowserViewer(RemoteBrowser browser) {
        this.browser = browser;
        profile.setItems(browser.profiles());
        profile.setItemLabelGenerator(BrowserProfileId::value);
        profile.setValue(BrowserProfileId.DEFAULT);
        stream.setStreamPath(browser.streamPath());
        setSizeFull();
        setSpacing(true);
        HorizontalLayout actions = new HorizontalLayout(start, persistentWindow, stop);
        actions.setPadding(false);
        add(profile);
        browser.proxyProvider().ifPresent(this::configureDefaultProxy);
        add(actions, status, stream);
        expand(stream);
        renderStatus();
    }

    private void configureDefaultProxy(BrowserProxyProvider provider) {
        defaultProxy.setEmptySelectionAllowed(true);
        defaultProxy.setEmptySelectionCaption("系统代理");
        defaultProxy.setItemLabelGenerator(node -> node == null ? defaultProxy.getEmptySelectionCaption() : node.name());
        profile.addValueChangeListener(event -> refreshDefaultProxy(provider));
        defaultProxy.addValueChangeListener(event -> {
            if (!event.isFromClient()) return;
            try {
                provider.saveDefaultNode(profile.getValue(),
                        Optional.ofNullable(event.getValue()).map(BrowserProxyProvider.Node::id));
                if (session != null) status.setText("重新启动浏览器后应用默认代理");
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "保存 Profile 代理失败", failure);
                defaultProxy.setValue(event.getOldValue());
                status.setText("保存默认代理失败，请刷新页面后重试");
            }
        });
        add(defaultProxy);
        refreshDefaultProxy(provider);
    }

    private void refreshDefaultProxy(BrowserProxyProvider provider) {
        try {
            String selected = provider.defaultNode(profile.getValue()).orElse(null);
            List<BrowserProxyProvider.Node> nodes = provider.nodes();
            Optional<BrowserProxyProvider.Node> selectedNode = nodes.stream()
                    .filter(node -> Objects.equals(node.id(), selected)).findFirst();
            if (selected != null && selectedNode.isEmpty()) {
                BrowserProxyProvider.Node removed = new BrowserProxyProvider.Node(selected, "已移除的节点");
                nodes = new ArrayList<>(nodes);
                nodes.add(removed);
                selectedNode = Optional.of(removed);
            }
            defaultProxy.setItems(nodes);
            defaultProxy.setValue(selectedNode.orElse(null));
            defaultProxy.setEnabled(true);
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "读取 Profile 代理失败", failure);
            defaultProxy.setEnabled(false);
            status.setText("暂时无法读取默认代理，请刷新页面后重试");
        }
    }

    public void setInitialUrl(String url) {
        initialUrl = url == null || url.isBlank() ? DEFAULT_URL : url.trim();
        renderStatus();
    }

    public void setProfile(BrowserProfileId profileId) {
        profile.setValue(profileId);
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
        renderStatus();
    }

    @Override
    protected void onDetach(DetachEvent detachEvent) {
        close();
    }

    private void open(boolean requestedPrivate) {
        close();
        BrowserProfileId profileId = profile.getValue();
        if (profileId == null) {
            status.setText("请选择浏览器配置");
            return;
        }
        try {
            session = requestedPrivate
                    ? browser.openPrivate(profileId, initialUrl)
                    : browser.open(profileId, initialUrl);
            activeProfile = profileId;
            privateMode = requestedPrivate;
            stream.setSessionId(session.sessionId());
            start.setText("重启浏览器");
            renderStatus();
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "启动远程浏览器失败", failure);
            status.setText("无法启动浏览器，请检查配置并重试");
        }
    }

    private void renderStatus() {
        if (session == null) {
            status.setText("尚未创建会话，首个标签页地址 " + initialUrl);
            return;
        }
        String source = privateMode
                ? "独立会话，环境模板 " + activeProfile.value() + "，关闭后清空全部状态"
                : "持久配置 " + activeProfile.value();
        status.setText("会话 " + session.sessionId() + " 已就绪，" + source
                + "，环境 " + session.environmentMode());
    }
}
