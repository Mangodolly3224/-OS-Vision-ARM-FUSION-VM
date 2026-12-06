package com.osvision.arm;

public final class TerminalLogTest {
    public static void main(String[] args) {
        TerminalLog log = new TerminalLog();
        log.append("CMD", "qmp", "query-status");
        log.append("ERROR", "qmp", "failure\n\u001b[31mdetails\u001b[0m");
        String snapshot = log.copy();
        if (!snapshot.contains("[CMD] qmp  query-status")
                || !snapshot.contains("[ERROR] qmp  details")
                || snapshot.contains("\u001b")) {
            throw new AssertionError(snapshot);
        }
        if (log.revision() != 2) throw new AssertionError("Missing revision");
        for (int index = 0; index < 200; index++) log.append("OUT", "qemu", "x".repeat(1000));
        log.append("INFO", "state", "Powered off");
        snapshot = log.copy();
        if (snapshot.length() > 96_100
                || !snapshot.startsWith("[Earlier entries trimmed]\n")
                || !snapshot.endsWith("[INFO] state  Powered off\n")) {
            throw new AssertionError("Retention failed");
        }
        System.out.println("Terminal log tests passed");
    }
}
