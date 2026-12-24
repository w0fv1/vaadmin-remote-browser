package cn.firco.vaadmin.remotebrowser;

import tools.jackson.databind.node.ObjectNode;

record BrowserUserAgent(String userAgent, ObjectNode metadata) {
}
