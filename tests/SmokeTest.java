import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.util.*;

/**
 * اختبارات تكامل بدون أي مكتبات.
 * التشغيل:  java tests/SmokeTest.java http://localhost:8080 [all|write|read]
 *   all   : كل الاختبارات
 *   write : ينشئ مستخدم وشكوى (لاختبار بقاء البيانات)
 *   read  : يتأكد أن المستخدم والشكوى ما زالا موجودين
 */
public class SmokeTest {
    static String base;
    static int passed = 0, failed = 0;
    static final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    /** عميل بسيط يحفظ الكوكي */
    static class Resp { int code; String body; String location; String cookie; }

    static Resp send(HttpRequest.Builder b, String cookie) throws Exception {
        if (cookie != null) b.header("Cookie", cookie);
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        Resp o = new Resp();
        o.code = r.statusCode();
        o.body = r.body();
        o.location = r.headers().firstValue("Location").orElse("");
        o.cookie = r.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("sid=")).findFirst()
                .map(c -> c.split(";")[0]).orElse(null);
        return o;
    }

    static Resp get(String path, String cookie) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base + path)).GET(), cookie);
    }

    static Resp post(String path, String form, String cookie) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)), cookie);
    }

    static Resp submitComplaint(String cookie, String title, boolean withImage) throws Exception {
        String boundary = "----T" + System.nanoTime();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String[][] fields = {{"category", "كهرباء"}, {"location", "Test Hall 1"}, {"title", title}, {"description", "auto test"}};
        for (String[] f : fields) {
            out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + f[0] + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(f[1].getBytes(StandardCharsets.UTF_8));
            out.write("\r\n".getBytes());
        }
        if (withImage) {
            out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"image\"; filename=\"a.png\"\r\nContent-Type: image/png\r\n\r\n").getBytes());
            out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 0, 0, 0, 0, 0});
            out.write("\r\n".getBytes());
        }
        out.write(("--" + boundary + "--\r\n").getBytes());
        return send(HttpRequest.newBuilder(URI.create(base + "/student/submit"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())), cookie);
    }

    static void check(String name, boolean ok, String detail) {
        if (ok) { passed++; System.out.println("PASS  " + name); }
        else { failed++; System.out.println("FAIL  " + name + "   -> " + detail); }
    }

    static String login(String user, String pass) throws Exception {
        Resp r = post("/login", "username=" + user + "&password=" + pass, null);
        return r.cookie;
    }

    public static void main(String[] args) throws Exception {
        base = args.length > 0 ? args[0] : "http://localhost:8080";
        String phase = args.length > 1 ? args[1] : "all";
        if (phase.equals("write")) { write(); }
        else if (phase.equals("read")) { read(); }
        else { all(); }
        System.out.println("\nResult: " + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void all() throws Exception {
        Resp r = get("/login", null);
        check("T1  login page opens (200)", r.code == 200, "code=" + r.code);

        r = get("/register", null);
        check("T2  register page opens (200)", r.code == 200, "code=" + r.code);

        r = get("/student", null);
        check("T3  /student without login redirects to /login", r.code == 303 && r.location.equals("/login"), r.code + " " + r.location);

        r = get("/no-such-page", null);
        check("T4  unknown page gives 404", r.code == 404, "code=" + r.code);

        String user = "stu" + (System.currentTimeMillis() % 100000000L);
        r = post("/register", "name=Test+Student&username=" + user + "&password=secret1&password2=secret1", null);
        check("T5  register new student", r.code == 303 && r.location.contains("registered"), r.code + " " + r.location);

        r = post("/register", "name=Test+Student&username=" + user + "&password=secret1&password2=secret1", null);
        check("T6  duplicate username rejected (400)", r.code == 400, "code=" + r.code);

        r = post("/register", "name=Test&username=ab&password=secret1&password2=secret1", null);
        check("T7  invalid username rejected (400)", r.code == 400, "code=" + r.code);

        r = post("/register", "name=Test&username=" + user + "x&password=123&password2=123", null);
        check("T8  short password rejected (400)", r.code == 400, "code=" + r.code);

        r = post("/login", "username=" + user + "&password=wrongpass", null);
        check("T9  wrong password rejected (401)", r.code == 401, "code=" + r.code);

        String sid = login(user, "secret1");
        check("T10 student login works", sid != null, "no cookie");

        r = get("/student", sid);
        check("T11 student page opens after login", r.code == 200, "code=" + r.code);

        r = get("/supervisor", sid);
        check("T12 student cannot open supervisor page", r.code == 303 && r.location.equals("/student"), r.code + " " + r.location);

        String title = "Complaint " + System.nanoTime();
        r = submitComplaint(sid, title, false);
        check("T13 submit complaint without image", r.code == 303 && r.location.contains("submitted"), r.code + " " + r.location);

        r = get("/student", sid);
        check("T14 complaint appears in student list", r.body.contains(title), "title not found");

        r = submitComplaint(sid, title + " IMG", true);
        check("T15 submit complaint with image", r.code == 303 && r.location.contains("submitted"), r.code + " " + r.location);

        r = post("/student/submit", "title=x", sid);
        check("T16 non-multipart submit rejected", r.code == 303 && r.location.contains("bad"), r.code + " " + r.location);

        String sup = login("supervisor", "admin123");
        check("T17 default supervisor login works", sup != null, "no cookie");

        r = get("/supervisor", sup);
        check("T18 supervisor sees the student complaint", r.code == 200 && r.body.contains(title), "code=" + r.code);

        r = get("/handler", sup);
        check("T19 supervisor cannot open handler page", r.code == 303, "code=" + r.code);

        r = post("/logout", "", sid);
        check("T20 logout redirects to /login", r.code == 303 && r.location.equals("/login"), r.code + " " + r.location);
    }

    static final String PU = "persist_user";
    static final String PT = "PERSIST-CHECK-COMPLAINT";

    static void write() throws Exception {
        post("/register", "name=Persist+User&username=" + PU + "&password=secret1&password2=secret1", null);
        String sid = login(PU, "secret1");
        check("W1  persist user can log in", sid != null, "no cookie");
        if (sid == null) return;
        Resp r = submitComplaint(sid, PT, false);
        check("W2  persist complaint submitted", r.code == 303, "code=" + r.code);
    }

    static void read() throws Exception {
        String sid = login(PU, "secret1");
        check("R1  user still exists after restart", sid != null, "login failed - data lost");
        if (sid == null) return;
        Resp r = get("/student", sid);
        check("R2  complaint still exists after restart", r.body.contains(PT), "complaint missing - data lost");
    }
}
