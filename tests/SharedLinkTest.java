package com.xedstudio.mediadl;

public class SharedLinkTest {
    public static void main(String[] args) {
        check("Watch this reel!\nhttps://www.instagram.com/reel/ABC/?igsh=123==\nvia Instagram",
              "https://www.instagram.com/reel/ABC/?igsh=123==");
        check("(https://youtu.be/example).", "https://youtu.be/example");
        check("https://x.com/test/status/1?s=20 https://example.org","https://x.com/test/status/1?s=20");
        check(null, "");
        check("content://video", "");
    }
    private static void check(String text, String expected) {
        if (!SharedLink.extract(text).equals(expected)) throw new AssertionError(text);
    }
}
