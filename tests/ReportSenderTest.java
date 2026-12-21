import io.github.khys.cyclereminder.ReportSender;

/** ReportSender の純ロジック (payload / escape / cap) の JVM テスト。 */
public class ReportSenderTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS: " + name); }
        else { failed++; System.out.println("FAIL: " + name); }
    }

    public static void main(String[] args) {
        String payload = ReportSender.buildPayload(
                "io.github.khys.cyclereminder", "周期リマインダー", "1.8", 9,
                "manual", "uid123", "line1\n\"quoted\"", 0L);
        check("payload app", payload.contains(
                "\"app\":{\"stringValue\":\"io.github.khys.cyclereminder\"}"));
        check("payload appName", payload.contains("周期リマインダー"));
        check("payload versionCode", payload.contains(
                "\"versionCode\":{\"integerValue\":\"9\"}"));
        check("payload kind crash", ReportSender.buildPayload(
                "io.github.khys.cyclereminder", "周期リマインダー", "1.8", 9,
                "crash", "uid123", "x", 0L).contains(
                "\"kind\":{\"stringValue\":\"crash\"}"));
        check("payload body escaped", payload.contains(
                "line1\\n\\\"quoted\\\""));
        check("payload server time", payload.contains("REQUEST_TIME"));
        check("jsonString", "abc".equals(ReportSender.jsonString(
                "{\"idToken\":\"abc\",\"localId\":\"u1\"}", "idToken")));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 700000; i++) big.append('x');
        check("trimBody cap", ReportSender.trimBody(big.toString()).length() <= 600000);
        check("trimBody null", ReportSender.trimBody(null).isEmpty());
        check("configured", ReportSender.configured());

        System.out.println("ReportSenderTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
