package com.xedstudio.mediadl;

public final class HistoryRulesTest {
    public static void main(String[] args) {
        String url = "https://youtu.be/a";
        check(HistoryRules.replaces(url, "video", false, url, "video", false), "a new copy replaces the old one");
        check(HistoryRules.replaces(url, "video", false, url, "video", true), "success replaces a failure");
        check(HistoryRules.replaces(url, "video", true, url, "video", true), "a failure replaces a failure");
        check(!HistoryRules.replaces(url, "video", true, url, "video", false), "a failure keeps the saved file");
        check(!HistoryRules.replaces(url, "audio", false, url, "video", false), "formats are separate");
        check(!HistoryRules.replaces("", "video", false, "", "video", false), "entries without a link are kept");
        System.out.println("History rules tests passed");
    }

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }
}
