package cn.firco.vaadmin.remotebrowser;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class BrowserTab {
    private static final String CURSOR_PROBE = """
            (() => {
                const element = document.elementFromPoint(%s, %s);
                const cursor = element ? getComputedStyle(element).cursor : '';
                return cursor && cursor !== 'auto' ? cursor : 'auto';
            })();
            """;
    private static final String BLOCK_MEDIA_SCRIPT = """
            (() => {
                const suspend = element => {
                    if (!element) return;
                    try { element.pause(); } catch (ignored) {}
                    try { element.muted = true; } catch (ignored) {}
                };
                const suspendAll = () => document.querySelectorAll('video,audio').forEach(suspend);
                HTMLMediaElement.prototype.play = function () {
                    suspend(this);
                    return Promise.resolve();
                };
                document.addEventListener('play', event => suspend(event.target), true);
                document.addEventListener('loadeddata', suspendAll, true);
                document.addEventListener('DOMContentLoaded', suspendAll, true);
            })();
            """;

    private final String id;
    private final String targetId;
    private final CdpSession session;
    private final CdpConnection connection;
    private final BrowserViewport viewport;
    private final ObjectMapper mapper;
    private final BrowserUserAgent userAgent;
    private String title = "";
    private String url = "about:blank";
    private boolean loading;
    private String error = "";
    private boolean canGoBack;
    private boolean canGoForward;
    private volatile Document document = new Document(CompletableFuture.completedFuture(null), false);

    private record Document(CompletableFuture<Void> ready, boolean completeOnLoad) {}

    BrowserTab(
            String id,
            String targetId,
            CdpSession session,
            CdpConnection connection,
            ObjectMapper mapper,
            BrowserMode mode,
            double deviceScaleFactor,
            BrowserMediaPolicy mediaPolicy,
            BrowserUserAgent userAgent) {
        this.id = id;
        this.targetId = targetId;
        this.session = session;
        this.connection = connection;
        this.mapper = mapper;
        this.userAgent = userAgent;
        this.viewport = new BrowserViewport(mode, targetId, session, connection, mapper, deviceScaleFactor);
        session.call("Page.enable", null);
        if (mode.headless()) {
            ObjectNode focus = mapper.createObjectNode();
            focus.put("enabled", true);
            session.call("Emulation.setFocusEmulationEnabled", focus);
        }
        if (mediaPolicy.blocksPlayback()) {
            ObjectNode parameters = mapper.createObjectNode();
            parameters.put("source", BLOCK_MEDIA_SCRIPT);
            session.call("Page.addScriptToEvaluateOnNewDocument", parameters);
        }

        session.on("Page.javascriptDialogOpening", event -> dismissDialog());
    }



    void reload() {
        prepareRecovery();
        session.call("Page.reload", null);
    }

    boolean canGoBack() {
        return canGoBack;
    }

    boolean canGoForward() {
        return canGoForward;
    }

    void refreshHistory() {
        try {
            JsonNode history = session.call("Page.getNavigationHistory", null);
            int current = history.path("currentIndex").asInt();
            int size = history.path("entries").size();
            canGoBack = current > 0;
            canGoForward = current >= 0 && current < size - 1;
        } catch (CdpException failure) {
            if (!failure.inactivePage()) throw failure;
            canGoBack = false;
            canGoForward = false;
        }
    }

    void stepHistory(int delta) {
        JsonNode history = session.call("Page.getNavigationHistory", null);
        JsonNode entries = history.path("entries");
        int target = history.path("currentIndex").asInt() + delta;
        if (target < 0 || target >= entries.size()) return;
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("entryId", entries.get(target).path("id").asInt());
        prepareRecovery();
        session.call("Page.navigateToHistoryEntry", parameters);
    }

    BrowserResource loadResource(String url, String contentTypePrefix) {
        return new BrowserResourceLoader(session, mapper).load(url, contentTypePrefix);
    }

    JsonNode evaluateInDocument(String expression) {
        Document current = document;
        awaitNavigation(current.ready());
        if (current != document) throw new IllegalStateException("页面已切换，请重试");
        return evaluate(expression);
    }

    JsonNode evaluate(String expression) {
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("expression", expression);
        parameters.put("returnByValue", true);
        parameters.put("awaitPromise", true);
        parameters.put("userGesture", true);
        JsonNode response = session.call("Runtime.evaluate", parameters);
        if (response.has("exceptionDetails")) {
            throw new IllegalStateException(response.path("exceptionDetails").path("exception")
                    .path("description").asString("浏览器脚本执行失败"));
        }
        return response.path("result").path("value");
    }

    String cursorAt(double x, double y) {
        return evaluate(CURSOR_PROBE.formatted(x, y)).asString("auto");
    }

    String id() {
        return id;
    }

    String targetId() {
        return targetId;
    }

    String title() {
        return title;
    }

    String url() {
        return url;
    }

    boolean loading() {
        return loading;
    }

    String error() {
        return error;
    }

    void applyEnvironment(BrowserEnvironmentProfile environment) {
        BrowserPageEnvironment.apply(session, mapper, environment, userAgent);
    }

    void onLoad(Runnable handler) {
        session.on("Page.loadEventFired", event -> handler.run());
    }

    boolean refresh() {
        if (loading) return false;
        String previousUrl = url;
        String previousTitle = title;
        try {
            applyTargetInfo(session.call("Target.getTargetInfo", null).path("targetInfo"));
        } catch (RuntimeException failure) {
            System.getLogger(BrowserTab.class.getName()).log(System.Logger.Level.DEBUG, "Browser target refresh failed", failure);
        }
        if (!previousUrl.equals(url)) refreshHistory();
        return !previousUrl.equals(url) || !previousTitle.equals(title);
    }

    void applyTargetInfo(JsonNode info) {
        url = info.path("url").asString(url);
        title = info.path("title").asString(title);
    }

    private void prepareRecovery() {
        if (document.ready().isCompletedExceptionally()) {
            document = new Document(new CompletableFuture<>(), true);
        }
    }

    private void startNavigation(String target, CompletableFuture<Void> next) {
        CompletableFuture<Void> previous = document.ready();
        document = new Document(next, false);
        if (!previous.isDone()) previous.completeExceptionally(new IllegalStateException("页面已切换，请重试"));
        url = target;
        title = "";
        loading = true;
        error = "";
    }

    private JsonNode requestNavigation(String target) {
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("url", target);
        return session.call("Page.navigate", parameters);
    }

    Runnable prepareOpening(String target) {
        CompletableFuture<Void> ready = new CompletableFuture<>();
        startNavigation(target, ready);
        return () -> {
            if (ready != document.ready()) return;
            try {
                openDocument(target, ready);
            } catch (RuntimeException failure) {
                if (ready.completeExceptionally(failure)) throw failure;
            }
        };
    }

    private void openDocument(String target, CompletableFuture<Void> ready) {
        boolean blank = "about:blank".equals(target);
        String milestone = blank ? "load" : "DOMContentLoaded";
        ConcurrentHashMap<String, CompletableFuture<Void>> loads = new ConcurrentHashMap<>();
        session.call("Page.setLifecycleEventsEnabled", mapper.createObjectNode().put("enabled", true));
        Runnable remove = session.on("Page.lifecycleEvent", event -> {
            if (milestone.equals(event.path("name").asString(""))) {
                String loader = event.path("loaderId").asString("");
                loads.computeIfAbsent(loader, ignored -> new CompletableFuture<>()).complete(null);
            }
        });
        try {
            JsonNode response = requestNavigation(target);
            if (ready != document.ready()) return;
            String loader = response.path("loaderId").asString("");
            boolean download = response.path("isDownload").asBoolean(false);
            if (response.has("errorText") || download || (loader.isEmpty() && response.path("frameId").asString("").isEmpty())) {
                IllegalStateException cause = new IllegalStateException(
                        response.path("errorText").asString(download ? "导航目标是下载文件" : "缺少文档标识"));
                throw new IllegalStateException("页面打开失败，请重新打开浏览器", cause);
            }
            if (!loader.isEmpty()) {
                CompletableFuture<Void> loaded = loads.computeIfAbsent(loader, ignored -> new CompletableFuture<>());
                awaitNavigation(CompletableFuture.anyOf(loaded, ready));
            }
            if (ready != document.ready()) return;
            if (blank || loader.isEmpty()) markLoaded();
            ready.complete(null);
        } finally {
            remove.run();
            try {
                session.call("Page.setLifecycleEventsEnabled", mapper.createObjectNode().put("enabled", false));
            } catch (RuntimeException failure) {
                System.getLogger(BrowserTab.class.getName()).log(System.Logger.Level.WARNING, "无法关闭页面生命周期事件", failure);
            }
        }
    }

    void navigateAndWait(String target) {
        String current = evaluate("location.href").asString("");
        String frameId = session.call("Page.getFrameTree", null)
                .path("frameTree").path("frame").path("id").asString();
        CompletableFuture<Boolean> sameDocument = new CompletableFuture<>();
        Runnable removeFrame = session.on("Page.frameNavigated", event -> {
            if (frameId.equals(event.path("frame").path("id").asString())) sameDocument.complete(false);
        });
        Runnable removeSameDocument = session.on("Page.navigatedWithinDocument", event -> {
            if (frameId.equals(event.path("frameId").asString())) sameDocument.complete(true);
        });
        try {
            startNavigation(target, CompletableFuture.completedFuture(null));
            if (current.equals(target)) {
                reload();
            } else {
                requestNavigation(target);
            }
            if (awaitNavigation(sameDocument)) {
                markLoaded();
                refresh();
                refreshHistory();
            }
        } finally {
            removeFrame.run();
            removeSameDocument.run();
        }
    }

    private static <T> T awaitNavigation(CompletableFuture<T> navigation) {
        try {
            return navigation.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("浏览器导航被中断", failure);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IllegalStateException("浏览器导航未完成", failure);
        }
    }

    void markLoaded() {
        Document current = document;
        if (current.ready().isCompletedExceptionally()) return;
        loading = false;
        error = "";
        if (current.completeOnLoad()) current.ready().complete(null);
    }

    void failNavigation(String message) {
        loading = false;
        error = message;
        Document current = document;
        if (current.completeOnLoad()) current.ready().completeExceptionally(new IllegalStateException(message));
    }

    void activate() {
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("targetId", targetId);
        connection.call("Target.activateTarget", parameters);
    }

    void close() {
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("targetId", targetId);
        connection.call("Target.closeTarget", parameters);
    }

    int viewportWidth() {
        return viewport.clientWidth();
    }

    int viewportHeight() {
        return viewport.clientHeight();
    }

    void resize(int width, int height) {
        viewport.resize(width, height);
    }

    BrowserFrame capture(int quality, int width, int height) {
        ObjectNode parameters = mapper.createObjectNode();
        viewport.resize(width, height);
        parameters.put("format", "jpeg");
        parameters.put("quality", quality);
        parameters.put("fromSurface", true);
        JsonNode result = session.call("Page.captureScreenshot", parameters);
        return new BrowserFrame(Base64.getDecoder().decode(result.path("data").asString("")), viewport.clientWidth(), viewport.clientHeight());
    }

    void move(double x, double y, BrowserInput input) {
        dispatchMouse("mouseMoved", x, y, BrowserMouseButton.NONE, input.buttons(), 1, input);
    }

    void press(double x, double y, BrowserInput input) {
        dispatchMouse(
                "mousePressed",
                x,
                y,
                input.button(),
                input.buttons() == 0 ? input.button().bitmask() : input.buttons(),
                input.clickCount(),
                input);
    }

    void release(double x, double y, BrowserInput input) {
        dispatchMouse("mouseReleased", x, y, input.button(), input.buttons(), input.clickCount(), input);
    }

    void click(double x, double y, BrowserInput input) {
        dispatchMouse(
                "mousePressed",
                x,
                y,
                input.button(),
                input.button().bitmask(),
                input.clickCount(),
                input);
        dispatchMouse("mouseReleased", x, y, input.button(), 0, input.clickCount(), input);
    }

    void wheel(double x, double y, double deltaX, double deltaY) {
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("type", "mouseWheel");
        parameters.put("x", x);
        parameters.put("y", y);
        parameters.put("deltaX", deltaX);
        parameters.put("deltaY", deltaY);
        parameters.put("pointerType", "mouse");
        session.call("Input.dispatchMouseEvent", parameters);
    }

    void key(BrowserKeyInput input) {
        int modifiers = BrowserModifier.mask(input.modifiers());
        boolean printable = input.printable();
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("type", printable ? "keyDown" : "rawKeyDown");
        parameters.put("modifiers", modifiers);
        parameters.put("key", input.key());
        parameters.put("code", input.code());
        parameters.put("windowsVirtualKeyCode", input.keyCode());
        parameters.put("nativeVirtualKeyCode", input.keyCode());
        parameters.put("autoRepeat", input.repeat());
        parameters.put("isKeypad", input.keypad());
        parameters.put("location", input.location());
        if (printable) {
            parameters.put("text", input.key());
            parameters.put("unmodifiedText", input.key());
        }
        session.call("Input.dispatchKeyEvent", parameters);
        parameters.put("type", "keyUp");
        parameters.remove("text");
        parameters.remove("unmodifiedText");
        session.call("Input.dispatchKeyEvent", parameters);
    }

    void insertText(String text) {
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("text", text);
        session.call("Input.insertText", parameters);
    }

    private void dispatchMouse(
            String type,
            double x,
            double y,
            BrowserMouseButton button,
            int buttons,
            int clickCount,
            BrowserInput input) {
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("type", type);
        parameters.put("x", x);
        parameters.put("y", y);
        parameters.put("button", button.cdpName());
        parameters.put("buttons", buttons);
        parameters.put("clickCount", clickCount);
        parameters.put("modifiers", BrowserModifier.mask(input.modifiers()));
        parameters.put("pointerType", "mouse");
        session.call("Input.dispatchMouseEvent", parameters);
    }

    private void dismissDialog() {
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("accept", false);
        session.call("Page.handleJavaScriptDialog", parameters);
    }
}
