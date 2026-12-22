package dev.w0fv1.vaadmin.remotebrowser;

final class CdpException extends RuntimeException {
    private final int code;
    private final String detail;

    CdpException(String method, int code, String message) {
        super(method + " 失败 (" + code + "): " + message);
        this.code = code;
        this.detail = message;
    }

    boolean inactivePage() {
        return code == -32000 && "Not attached to an active page".equals(detail);
    }
}
