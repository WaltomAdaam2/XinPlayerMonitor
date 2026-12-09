package waltomadaam2.xinbot.playermonitor;

import java.util.regex.Pattern;

final class StatText {
    private static final Pattern ANSI_ESCAPE = Pattern.compile("\\u001B\\[[;\\d]*m");

    private StatText() {
    }

    static String normalize(String value) {
        return MinecraftFormatting.strip(ANSI_ESCAPE.matcher(value).replaceAll("")).trim();
    }
}
