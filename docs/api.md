# API 与调用示例

[文档首页](../README.md) · [运行配置](runtime.md)

公开 API 位于 `cn.firco.vaadmin.remotebrowser`。这是 Java API；WebSocket 用于组件画面与输入，库没有提供独立的 HTTP REST 下载服务。

## 入口

| 类型 | 用途 |
| --- | --- |
| [RemoteBrowser](../src/main/java/cn/firco/vaadmin/remotebrowser/RemoteBrowser.java) | 注入门面：会话、环境画像、一次性资源读取 |
| [RemoteBrowserSession](../src/main/java/cn/firco/vaadmin/remotebrowser/RemoteBrowserSession.java) | AutoCloseable 会话：标识、脚本执行、资源读取、释放 |
| [RemoteBrowserViewer](../src/main/java/cn/firco/vaadmin/remotebrowser/RemoteBrowserViewer.java) | 带启动与关闭入口的 Vaadin 组件 |
| [BrowserStreamComponent](../src/main/java/cn/firco/vaadmin/remotebrowser/BrowserStreamComponent.java) | 用于自定义布局的画面与输入组件 |
| [BrowserResource](../src/main/java/cn/firco/vaadmin/remotebrowser/BrowserResource.java) | 最终 URL、MIME、原始字节 |

## 创建与释放会话

```java
RemoteBrowserSession persistent = browser.open(BrowserProfileId.DEFAULT, "https://example.com/");
RemoteBrowserSession isolated = browser.openPrivate(BrowserProfileId.DEFAULT, "https://example.com/");
```

`open` 复用 Profile 的持久化状态；同一 Profile 的句柄共享浏览器，最后一个句柄关闭才释放进程。`openPrivate` 创建独立临时目录，关闭后删除状态。两者都必须由调用方管理 `close()`，不要在交互完成前关闭会话。

新会话以 `about:blank` 初始化时，返回后可以立即对该空白文档调用 `evaluate`。普通网页异步打开，紧接着调用的 `evaluate` 会等待目标文档的 `DOMContentLoaded`。动态内容仍需等待所需元素出现。导航被替换时，等待中的脚本会失败，调用方应先确认当前页面再决定是否重新执行。

`profiles()` 列举配置，`environment(profileId)` 读取环境画像，`saveEnvironment(environment)` 保存画像，`isOpen(profileId)` 查询活动状态。画像在新建会话时生效；字段定义见 [BrowserEnvironmentProfile](../src/main/java/cn/firco/vaadmin/remotebrowser/BrowserEnvironmentProfile.java)。

## 持久化窗口

[窗口生命周期 API](../src/main/java/cn/firco/vaadmin/remotebrowser/RemoteBrowser.java) 使用宿主提供的 UUID，窗口数据位于 `browser.remote.profile-root` 下的 `windows/<uuid>/profile`。关闭会话后可以用同一 UUID 恢复。删除窗口前关闭活动会话。窗口可通过 `openWindow(windowId, url, BrowserProxyMode.SYSTEM, nodeId)` 指定[代理节点](#代理)。关闭窗口后再以同一 UUID 打开，可更换代理并保留该窗口的 Cookie 和站点数据。

## 代理

无需启动 Spring 容器即可使用 HTTP 或 SOCKS5 端点。会话代理用于该会话的默认上下文，标签页代理为该页创建独立上下文。

```java
var browser = RemoteBrowser.create(new BrowserRuntimeProperties(null, null, null, null));
var profile = BrowserProfileId.DEFAULT;
try (var session = browser.openPrivate(profile, "https://example.com/",
        URI.create("http://127.0.0.1:8080"))) {
    String pageId = session.openTab("https://example.org/", URI.create("socks5://127.0.0.1:1080"));
}
```

使用 [BrowserProxyProvider](../src/main/java/cn/firco/vaadmin/remotebrowser/BrowserProxyProvider.java) 时，宿主提供节点列表、保存 Profile 的默认节点，并把节点 ID 解析为 HTTP 或 SOCKS5 代理端点。Spring Boot 应用注册一个该类型的 Bean。独立 Java 程序调用 `RemoteBrowser.create(properties, provider)`。端点使用含主机和端口的无凭据 URI，若上游协议需要认证，由宿主提供的本地代理处理。

```java
provider.saveDefaultNode(profile, "tokyo");
try (var session = browser.open(profile, "https://example.com/")) {
    String pageId = session.openTabWithProxyNode("https://example.org/", "singapore");
    String restoredId = session.switchTabProxy(pageId, null);
}
```

由宿主代码管理 Profile 和代理。工具栏新建的标签页沿用会话设置。`switchTabProxy` 切换节点时重新打开原网址并返回新的标签页 ID，传入 `null` 恢复会话设置。指定节点的标签页使用独立 Cookie 和站点数据，可能需要重新登录。关闭相应浏览器上下文或会话会释放代理租约。

### 直连

```java
RemoteBrowserSession session = browser.openPrivate(
        BrowserProfileId.DEFAULT, "about:blank", BrowserProxyMode.DIRECT);
```

同时支持持久配置的 `browser.open(profileId, url, BrowserProxyMode.DIRECT)`。`SYSTEM` 优先使用宿主配置的 Profile 默认节点，未配置时沿用操作系统的代理。切换持久 Profile 的默认代理前需要关闭现有会话的全部句柄。

## 嵌入纯页面

```java
BrowserStreamComponent stream = new BrowserStreamComponent();
stream.setStreamPath(browser.streamPath());
stream.setSessionId(session.sessionId());
stream.setOnlyPage(true);
add(stream);
```

`onlyPage` 隐藏组件的标签栏和地址导航栏，保留画面与输入。组件移除时由拥有会话的调用方释放会话。

## 执行脚本

```java
var title = session.evaluate("document.title");
```

返回 Jackson `JsonNode`，作用于当前页面。只执行调用方可信的表达式。`sessionId()`、`profileId()`、`environmentMode()` 可用于识别会话。

## 读取图片或其他资源

一次性读取会自动创建和关闭独立私有会话：

```java
BrowserResource image = browser.loadResource(url, "image/", BrowserProxyMode.DIRECT);
String finalUrl = image.url();
String mime = image.contentType();
byte[] bytes = image.content();
```

连续读取时复用会话，可以保留该会话的 Cookie，避免重复启动浏览器：

```java
try (var session = browser.openPrivate(BrowserProfileId.DEFAULT, "about:blank", BrowserProxyMode.DIRECT)) {
    BrowserResource first = session.loadResource(firstUrl, "image/");
    BrowserResource second = session.loadResource(secondUrl, "image/");
}
```

该方法导航当前页面，让真实浏览器执行页面脚本，然后读取符合 MIME 前缀的成功响应体。应使用专用资源会话，避免替换用户正在操作的页面。它是阻塞 API，适合在虚拟线程中调用；不要阻塞 Vaadin UI 锁。

支持 HTTP(S)，返回实际文件字节而非截图；不会自动完成人工验证码，也不保证所有下载或挑战页面都支持。当前等待和体积限制以 [BrowserResourceLoader](../src/main/java/cn/firco/vaadmin/remotebrowser/BrowserResourceLoader.java) 为准，失败抛出异常。同一会话的资源读取串行执行。库不缓存结果，缓存策略与向前端提供下载响应由宿主负责。

行为验证入口：[BrowserResourceTest](../src/test/java/cn/firco/vaadmin/remotebrowser/BrowserResourceTest.java)、[BrowserSessionContractTest](../src/test/java/cn/firco/vaadmin/remotebrowser/BrowserSessionContractTest.java)、[BrowserStreamLayoutTest](../src/test/java/cn/firco/vaadmin/remotebrowser/BrowserStreamLayoutTest.java)。
