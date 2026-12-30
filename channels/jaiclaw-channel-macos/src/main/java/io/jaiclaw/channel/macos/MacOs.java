package io.jaiclaw.channel.macos;

import java.util.Locale;

/** OS detection for the macOS channel. */
public final class MacOs {

    private MacOs() {}

    public static boolean isMacOs() {
        return isMacOs(System.getProperty("os.name", ""));
    }

    static boolean isMacOs(String osName) {
        return osName != null && osName.toLowerCase(Locale.ROOT).contains("mac");
    }
}
