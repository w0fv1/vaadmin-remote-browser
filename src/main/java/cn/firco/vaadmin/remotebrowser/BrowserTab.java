package cn.firco.vaadmin.remotebrowser;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Base64;
import java.util.concurrent.CompletableFuture;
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
        session.call("Page.navigateToHistoryEntry", parameters);
    }

    BrowserResource loadResource(String url, String contentTypePrefix) {
        return new BrowserResourceLoader(session, mapper).load(url, contentTypePrefix);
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

    void startNavigation(String target) {
        url = target;
        title = "";
        loading = true;
        error = "";
    }

    void navigate(String target) {
        startNavigation(target);
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("url", target);
        session.call("Page.navigate", parameters);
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
            if (current.equals(target)) {
                startNavigation(target);
                reload();
            } else {
                navigate(target);
            }
            if (sameDocument.get(10, TimeUnit.SECONDS)) {
                markLoaded();
                refresh();
                refreshHistory();
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("浏览器导航被中断", failure);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IllegalStateException("浏览器导航未完成", failure);
        } finally {
            removeFrame.run();
            removeSameDocument.run();
        }
    }

    void markLoaded() {
        loading = false;
        error = "";
    }

    void failNavigation(String message) {
        loading = false;
        error = message;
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
