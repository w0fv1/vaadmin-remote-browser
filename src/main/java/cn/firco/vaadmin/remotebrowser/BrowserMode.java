package cn.firco.vaadmin.remotebrowser;

public enum BrowserMode {
    HEADED(false),
    HEADLESS(true);

    private final boolean headless;

    BrowserMode(boolean headless) {
        this.headless = headless;
    }

    public boolean headless() {
        return headless;
    }
}
