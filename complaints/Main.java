import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * نظام شكاوي الجامعة - خادم Java بدون أي مكتبات خارجية.
 * التشغيل:  java Main.java      (يحتاج JDK 11 أو أحدث)
 */
public class Main {

    // ===================== الإعدادات =====================
    static final Path DATA = Paths.get("data");
    static final Path UPLOADS = DATA.resolve("uploads");
    static final Path USERS_FILE = DATA.resolve("users.db");
    static final Path COMPLAINTS_FILE = DATA.resolve("complaints.db");
    static final Path TPL = Paths.get("templates");
    static final Path STATIC = Paths.get("static");
    static final long MAX_IMAGE = 5L * 1024 * 1024;

    static final String STUDENT = "STUDENT", HANDLER = "HANDLER", SUPERVISOR = "SUPERVISOR";
    static final String PENDING = "PENDING", IN_PROGRESS = "IN_PROGRESS", DONE = "DONE";
    static final String[] STATUSES = {PENDING, IN_PROGRESS, DONE};
    static final String[] CATEGORIES = {"كهرباء", "مياه وصرف صحي", "تكييف وتدفئة", "أثاث ومقاعد",
            "نظافة", "إنترنت وشبكات", "مصاعد", "أخرى"};

    static final Pattern USERNAME_RE = Pattern.compile("[A-Za-z0-9_.-]{3,30}");

    // ===================== البيانات =====================
    static class User {
        String username, name, role, salt, hash;
    }

    static class Complaint {
        int id;
        String student, studentName, category, location, title, description, image,
                status, note, handler, created, updated;
    }

    static final Object LOCK = new Object();
    static final Map<String, User> users = new LinkedHashMap<>();
    static final List<Complaint> complaints = new ArrayList<>();
    static final Map<String, String> sessions = new ConcurrentHashMap<>();
    static final Map<String, long[]> failures = new ConcurrentHashMap<>();
    static final SecureRandom RNG = new SecureRandom();
    static int nextId = 1;

    // ===================== التشغيل =====================
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Files.createDirectories(UPLOADS);
        loadData();
        seedSupervisor();

        // داخل Docker نضبط BIND_ADDRESS=0.0.0.0 حتى يصل المتصفح إلى الخادم
        String bind = System.getenv("BIND_ADDRESS");
        InetAddress address = bind == null ? InetAddress.getLoopbackAddress() : InetAddress.getByName(bind);
        HttpServer server = HttpServer.create(new InetSocketAddress(address, port), 0);
        server.createContext("/", Main::dispatch);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        System.out.println("=====================================================");
        System.out.println("  University Complaints System is running");
        System.out.println("  Open in browser:  http://localhost:" + port);
        System.out.println("  Press Ctrl + C to stop");
        System.out.println("=====================================================");
    }

    static void seedSupervisor() throws IOException {
        synchronized (LOCK) {
            for (User u : users.values()) if (SUPERVISOR.equals(u.role)) return;
            addUser("supervisor", "المشرف العام", SUPERVISOR, "admin123");
            System.out.println("Default supervisor created: supervisor / admin123");
        }
    }

    // ===================== تخزين الملفات =====================
    static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); } catch (UnsupportedEncodingException e) { throw new RuntimeException(e); }
    }

    static String dec(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (UnsupportedEncodingException e) { throw new RuntimeException(e); }
    }

    static void loadData() throws IOException {
        if (Files.exists(USERS_FILE)) {
            for (String line : Files.readAllLines(USERS_FILE, StandardCharsets.UTF_8)) {
                if (line.trim().isEmpty()) continue;
                String[] p = line.split("\\|", -1);
                if (p.length < 5) continue;
                User u = new User();
                u.username = dec(p[0]); u.name = dec(p[1]); u.role = dec(p[2]); u.salt = dec(p[3]); u.hash = dec(p[4]);
                users.put(u.username, u);
            }
        }
        if (Files.exists(COMPLAINTS_FILE)) {
            for (String line : Files.readAllLines(COMPLAINTS_FILE, StandardCharsets.UTF_8)) {
                if (line.trim().isEmpty()) continue;
                String[] p = line.split("\\|", -1);
                if (p.length < 13) continue;
                Complaint c = new Complaint();
                c.id = Integer.parseInt(dec(p[0]));
                c.student = dec(p[1]); c.studentName = dec(p[2]); c.category = dec(p[3]); c.location = dec(p[4]);
                c.title = dec(p[5]); c.description = dec(p[6]); c.image = dec(p[7]); c.status = dec(p[8]);
                c.note = dec(p[9]); c.handler = dec(p[10]); c.created = dec(p[11]); c.updated = dec(p[12]);
                complaints.add(c);
                nextId = Math.max(nextId, c.id + 1);
            }
        }
    }

    static void saveUsers() throws IOException {
        List<String> lines = new ArrayList<>();
        for (User u : users.values())
            lines.add(String.join("|", enc(u.username), enc(u.name), enc(u.role), enc(u.salt), enc(u.hash)));
        Files.write(USERS_FILE, lines, StandardCharsets.UTF_8);
    }

    static void saveComplaints() throws IOException {
        List<String> lines = new ArrayList<>();
        for (Complaint c : complaints)
            lines.add(String.join("|", enc("" + c.id), enc(c.student), enc(c.studentName), enc(c.category),
                    enc(c.location), enc(c.title), enc(c.description), enc(c.image), enc(c.status),
                    enc(c.note), enc(c.handler), enc(c.created), enc(c.updated)));
        Files.write(COMPLAINTS_FILE, lines, StandardCharsets.UTF_8);
    }

    // ===================== كلمات السر =====================
    static String hashPassword(String password, String salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), hex(salt), 60000, 256);
            return toHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RNG.nextBytes(b);
        return toHex(b);
    }

    /** يجب استدعاؤها داخل synchronized(LOCK) */
    static void addUser(String username, String name, String role, String password) throws IOException {
        User u = new User();
        u.username = username; u.name = name; u.role = role;
        u.salt = randomHex(16);
        u.hash = hashPassword(password, u.salt);
        users.put(username, u);
        saveUsers();
    }

    static User checkLogin(String username, String password) {
        synchronized (LOCK) {
            User u = users.get(username);
            String salt = u != null ? u.salt : "00000000000000000000000000000000";
            String h = hashPassword(password, salt);
            return (u != null && MessageDigestEq(h, u.hash)) ? u : null;
        }
    }

    static boolean MessageDigestEq(String a, String b) {
        return java.security.MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    // ===================== أدوات HTTP =====================
    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#39;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    static void send(HttpExchange ex, int code, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
        if (body.length > 0) try (OutputStream o = ex.getResponseBody()) { o.write(body); }
    }

    static void html(HttpExchange ex, int code, String s) throws IOException {
        send(ex, code, "text/html; charset=utf-8", s.getBytes(StandardCharsets.UTF_8));
    }

    static void redirect(HttpExchange ex, String loc) throws IOException {
        ex.getResponseHeaders().set("Location", loc);
        ex.sendResponseHeaders(303, -1);
    }

    static byte[] readBody(HttpExchange ex, int max) throws IOException {
        String cl = ex.getRequestHeaders().getFirst("Content-Length");
        if (cl != null && Long.parseLong(cl) > max) throw new IllegalArgumentException("too big");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        try (InputStream in = ex.getRequestBody()) {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > max) throw new IllegalArgumentException("too big");
            }
        }
        return out.toByteArray();
    }

    static Map<String, String> parseQuery(String s) {
        Map<String, String> m = new HashMap<>();
        if (s == null || s.isEmpty()) return m;
        for (String p : s.split("&")) {
            int i = p.indexOf('=');
            m.put(dec(i < 0 ? p : p.substring(0, i)), i < 0 ? "" : dec(p.substring(i + 1)));
        }
        return m;
    }

    static Map<String, String> form(HttpExchange ex) throws IOException {
        return parseQuery(new String(readBody(ex, 100_000), StandardCharsets.UTF_8));
    }

    static String param(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? "" : v.trim();
    }

    // ----- رفع الملفات (multipart) -----
    static class Part {
        String name; boolean isFile; byte[] data;
        String text() { return new String(data, StandardCharsets.UTF_8).trim(); }
    }

    static List<Part> parseMultipart(byte[] body, String boundary) {
        List<Part> parts = new ArrayList<>();
        String s = new String(body, StandardCharsets.ISO_8859_1);
        String delim = "--" + boundary;
        int pos = s.indexOf(delim);
        while (pos >= 0) {
            int start = pos + delim.length();
            if (s.startsWith("--", start)) break;
            start += 2;
            int next = s.indexOf("\r\n" + delim, start);
            if (next < 0) break;
            String part = s.substring(start, next);
            int he = part.indexOf("\r\n\r\n");
            if (he >= 0) {
                String headers = part.substring(0, he);
                Matcher m = Pattern.compile("name=\"([^\"]*)\"").matcher(headers);
                if (m.find()) {
                    Part p = new Part();
                    p.name = m.group(1);
                    p.isFile = headers.contains("filename=");
                    p.data = part.substring(he + 4).getBytes(StandardCharsets.ISO_8859_1);
                    parts.add(p);
                }
            }
            pos = next + 2;
        }
        return parts;
    }

    /** يتأكد أن الملف صورة حقيقية ويرجع الامتداد أو null */
    static String imageExt(byte[] d) {
        if (d.length < 12) return null;
        if ((d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) return "jpg";
        if ((d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') return "png";
        if (d[0] == 'G' && d[1] == 'I' && d[2] == 'F' && d[3] == '8') return "gif";
        if (d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F' && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P') return "webp";
        return null;
    }

    // ----- الجلسات -----
    static User currentUser(HttpExchange ex) {
        String cookie = ex.getRequestHeaders().getFirst("Cookie");
        if (cookie == null) return null;
        for (String c : cookie.split(";")) {
            c = c.trim();
            if (c.startsWith("sid=")) {
                String name = sessions.get(c.substring(4));
                if (name == null) return null;
                synchronized (LOCK) { return users.get(name); }
            }
        }
        return null;
    }

    static String homeFor(User u) {
        if (u == null) return "/login";
        if (STUDENT.equals(u.role)) return "/student";
        if (HANDLER.equals(u.role)) return "/handler";
        return "/supervisor";
    }

    static boolean require(HttpExchange ex, User u, String role) throws IOException {
        if (u == null) { redirect(ex, "/login"); return false; }
        if (!u.role.equals(role)) { redirect(ex, homeFor(u)); return false; }
        return true;
    }

    // ===================== القوالب =====================
    static String tpl(String name, String... kv) throws IOException {
        String t = new String(Files.readAllBytes(TPL.resolve(name)), StandardCharsets.UTF_8);
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        Matcher mt = Pattern.compile("\\{\\{([A-Z_]+)\\}\\}").matcher(t);
        StringBuffer sb = new StringBuffer();
        while (mt.find()) mt.appendReplacement(sb, Matcher.quoteReplacement(m.getOrDefault(mt.group(1), "")));
        mt.appendTail(sb);
        return sb.toString();
    }

    static String roleLabel(String r) {
        if (STUDENT.equals(r)) return "طالب";
        if (HANDLER.equals(r)) return "قسم الصيانة";
        return "مشرف";
    }

    static String page(String title, User u, String flash, String content) throws IOException {
        String box = "";
        if (u != null) {
            box = "<span class=\"who\">" + esc(u.name) + " <small class=\"role\">" + roleLabel(u.role) + "</small></span>"
                    + "<form method=\"post\" action=\"/logout\"><button class=\"btn btn-ghost btn-sm\">تسجيل الخروج</button></form>";
        }
        return tpl("layout.html", "TITLE", esc(title), "USERBOX", box, "FLASH", flash == null ? "" : flash, "CONTENT", content);
    }

    static String alert(String type, String text) {
        return "<div class=\"alert alert-" + type + "\">" + esc(text) + "</div>";
    }

    static String flashFromQuery(Map<String, String> q) {
        String m = q.get("m");
        if (m == null) return "";
        switch (m) {
            case "submitted": return alert("ok", "تم إرسال الشكوى بنجاح، وهي الآن قيد الانتظار.");
            case "updated": return alert("ok", "تم حفظ التعديل.");
            case "created": return alert("ok", "تم إنشاء حساب قسم الصيانة.");
            case "deleted": return alert("ok", "تم حذف الحساب.");
            case "registered": return alert("ok", "تم إنشاء حسابك، سجّل الدخول الآن.");
            case "bad": return alert("err", "تعذر تنفيذ الطلب، تأكد من البيانات.");
            default: return "";
        }
    }

    static String statusLabel(String s) {
        if (PENDING.equals(s)) return "قيد الانتظار";
        if (IN_PROGRESS.equals(s)) return "قيد العمل";
        return "تم التعديل بنجاح";
    }

    static String badge(String s) {
        return "<span class=\"badge s-" + esc(s) + "\">" + statusLabel(s) + "</span>";
    }

    static String nl2br(String s) { return esc(s).replace("\r", "").replace("\n", "<br>"); }

    static String now() { return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date()); }

    static boolean validStatus(String s) {
        for (String x : STATUSES) if (x.equals(s)) return true;
        return false;
    }

    static boolean validCategory(String s) {
        for (String x : CATEGORIES) if (x.equals(s)) return true;
        return false;
    }

    // ===================== التوجيه =====================
    static void dispatch(HttpExchange ex) throws IOException {
        try {
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("X-Frame-Options", "DENY");
            ex.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'self'; img-src 'self'; style-src 'self'; form-action 'self'; frame-ancestors 'none'");
            ex.getResponseHeaders().set("Cache-Control", "no-store");

            String path = ex.getRequestURI().getPath();
            boolean get = ex.getRequestMethod().equals("GET");
            boolean post = ex.getRequestMethod().equals("POST");
            Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
            User u = currentUser(ex);

            if (get && path.equals("/static/style.css")) {
                ex.getResponseHeaders().set("Cache-Control", "no-cache");
                send(ex, 200, "text/css; charset=utf-8", Files.readAllBytes(STATIC.resolve("style.css")));
            } else if (get && path.equals("/")) {
                redirect(ex, homeFor(u));
            } else if (get && path.equals("/login")) {
                if (u != null) redirect(ex, homeFor(u)); else html(ex, 200, loginPage(flashFromQuery(q), ""));
            } else if (post && path.equals("/login")) {
                doLogin(ex);
            } else if (get && path.equals("/register")) {
                html(ex, 200, registerPage(null, "", ""));
            } else if (post && path.equals("/register")) {
                doRegister(ex);
            } else if (post && path.equals("/logout")) {
                String cookie = ex.getRequestHeaders().getFirst("Cookie");
                if (cookie != null) for (String c : cookie.split(";")) if (c.trim().startsWith("sid=")) sessions.remove(c.trim().substring(4));
                ex.getResponseHeaders().add("Set-Cookie", "sid=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
                redirect(ex, "/login");
            } else if (get && path.equals("/student")) {
                if (require(ex, u, STUDENT)) html(ex, 200, studentPage(u, flashFromQuery(q), new HashMap<String, String>()));
            } else if (post && path.equals("/student/submit")) {
                if (require(ex, u, STUDENT)) doSubmit(ex, u);
            } else if (get && path.equals("/handler")) {
                if (require(ex, u, HANDLER)) html(ex, 200, handlerPage(u, flashFromQuery(q), q.get("f")));
            } else if (post && path.equals("/handler/update")) {
                if (require(ex, u, HANDLER)) doUpdate(ex, u);
            } else if (get && path.equals("/supervisor")) {
                if (require(ex, u, SUPERVISOR)) html(ex, 200, supervisorPage(u, flashFromQuery(q), q.get("f")));
            } else if (post && path.equals("/supervisor/create-handler")) {
                if (require(ex, u, SUPERVISOR)) doCreateHandler(ex, u);
            } else if (post && path.equals("/supervisor/delete-handler")) {
                if (require(ex, u, SUPERVISOR)) doDeleteHandler(ex);
            } else if (get && path.startsWith("/uploads/")) {
                serveUpload(ex, u, path.substring("/uploads/".length()));
            } else {
                html(ex, 404, page("غير موجود", u, null, "<div class=\"panel\"><h2>الصفحة غير موجودة</h2><p><a href=\"/\">العودة للرئيسية</a></p></div>"));
            }
        } catch (IllegalArgumentException e) {
            html(ex, 413, "<!DOCTYPE html><meta charset=\"utf-8\"><p dir=\"rtl\">الملف أو الطلب كبير جداً.</p>");
        } catch (Exception e) {
            e.printStackTrace();
            try { html(ex, 500, "<!DOCTYPE html><meta charset=\"utf-8\"><p dir=\"rtl\">حدث خطأ في الخادم.</p>"); } catch (Exception ignored) { }
        } finally {
            ex.close();
        }
    }

    // ===================== تسجيل الدخول / الحساب =====================
    static String loginPage(String flash, String username) throws IOException {
        return page("تسجيل الدخول", null, flash, tpl("login.html", "USERNAME", esc(username)));
    }

    static String registerPage(String error, String username, String name) throws IOException {
        return page("إنشاء حساب", null, error == null ? "" : alert("err", error),
                tpl("register.html", "USERNAME", esc(username), "NAME", esc(name)));
    }

    static void doLogin(HttpExchange ex) throws IOException {
        Map<String, String> f = form(ex);
        String username = param(f, "username"), password = f.getOrDefault("password", "");
        long[] fail = failures.get(username);
        if (fail != null && fail[0] >= 5 && System.currentTimeMillis() - fail[1] < 5 * 60_000) {
            html(ex, 429, loginPage(alert("err", "محاولات كثيرة خاطئة، انتظر 5 دقائق ثم أعد المحاولة."), username));
            return;
        }
        User u = checkLogin(username, password);
        if (u == null) {
            long[] cur = failures.computeIfAbsent(username, k -> new long[]{0, 0});
            if (System.currentTimeMillis() - cur[1] > 5 * 60_000) cur[0] = 0;
            cur[0]++; cur[1] = System.currentTimeMillis();
            html(ex, 401, loginPage(alert("err", "اسم المستخدم أو كلمة السر غير صحيحة."), username));
            return;
        }
        failures.remove(username);
        String sid = randomHex(24);
        sessions.put(sid, u.username);
        ex.getResponseHeaders().add("Set-Cookie", "sid=" + sid + "; Path=/; HttpOnly; SameSite=Strict");
        redirect(ex, homeFor(u));
    }

    static void doRegister(HttpExchange ex) throws IOException {
        Map<String, String> f = form(ex);
        String username = param(f, "username"), name = param(f, "name");
        String p1 = f.getOrDefault("password", ""), p2 = f.getOrDefault("password2", "");
        String err = null;
        if (name.length() < 2 || name.length() > 60) err = "الاسم يجب أن يكون بين 2 و 60 حرفاً.";
        else if (!USERNAME_RE.matcher(username).matches()) err = "الرقم الجامعي: أحرف إنجليزية أو أرقام فقط (3 إلى 30).";
        else if (p1.length() < 6) err = "كلمة السر يجب ألا تقل عن 6 أحرف.";
        else if (!p1.equals(p2)) err = "كلمتا السر غير متطابقتين.";
        if (err == null) {
            synchronized (LOCK) {
                if (users.containsKey(username)) err = "هذا الرقم الجامعي مسجّل مسبقاً.";
                else addUser(username, name, STUDENT, p1);
            }
        }
        if (err != null) { html(ex, 400, registerPage(err, username, name)); return; }
        redirect(ex, "/login?m=registered");
    }

    // ===================== صفحة الطالب =====================
    static String options(String[] values, String selected) {
        StringBuilder b = new StringBuilder();
        for (String v : values)
            b.append("<option value=\"").append(esc(v)).append("\"").append(v.equals(selected) ? " selected" : "").append(">").append(esc(v)).append("</option>");
        return b.toString();
    }

    static String studentPage(User u, String flash, Map<String, String> v) throws IOException {
        List<Complaint> mine = new ArrayList<>();
        synchronized (LOCK) {
            for (Complaint c : complaints) if (c.student.equals(u.username)) mine.add(c);
        }
        Collections.reverse(mine);
        StringBuilder list = new StringBuilder();
        for (Complaint c : mine) list.append(card(c, false, ""));
        if (mine.isEmpty()) list.append("<p class=\"empty\">لم تقدّم أي شكوى بعد.</p>");
        return page("صفحة الطالب", u, flash, tpl("student.html",
                "CATEGORIES", options(CATEGORIES, v.get("category")),
                "LOCATION", esc(v.get("location")), "TITLE", esc(v.get("title")), "DESCRIPTION", esc(v.get("description")),
                "STATS", stats(mine), "LIST", list.toString()));
    }

    static void doSubmit(HttpExchange ex, User u) throws IOException {
        String ct = ex.getRequestHeaders().getFirst("Content-Type");
        if (ct == null || !ct.toLowerCase().startsWith("multipart/form-data") || !ct.contains("boundary=")) {
            redirect(ex, "/student?m=bad"); return;
        }
        String boundary = ct.substring(ct.indexOf("boundary=") + 9).replace("\"", "").trim();
        List<Part> parts = parseMultipart(readBody(ex, (int) MAX_IMAGE + 200_000), boundary);

        Map<String, String> v = new HashMap<>();
        byte[] img = null;
        for (Part p : parts) {
            if (p.isFile) { if (p.name.equals("image") && p.data.length > 0) img = p.data; }
            else v.put(p.name, p.text());
        }
        String category = v.getOrDefault("category", ""), location = v.getOrDefault("location", "");
        String title = v.getOrDefault("title", ""), desc = v.getOrDefault("description", "");

        String err = null;
        String ext = null;
        if (!validCategory(category)) err = "اختر نوع المشكلة.";
        else if (location.isEmpty() || location.length() > 80) err = "اكتب مكان المشكلة (حتى 80 حرفاً).";
        else if (title.isEmpty() || title.length() > 100) err = "اكتب عنواناً للشكوى (حتى 100 حرف).";
        else if (desc.isEmpty() || desc.length() > 1000) err = "اكتب وصف المشكلة (حتى 1000 حرف).";
        else if (img != null) {
            if (img.length > MAX_IMAGE) err = "حجم الصورة أكبر من 5 ميغابايت.";
            else if ((ext = imageExt(img)) == null) err = "الملف المرفق ليس صورة صالحة (JPG, PNG, GIF, WEBP).";
        }
        if (err != null) { html(ex, 400, studentPage(u, alert("err", err), v)); return; }

        String imageName = "";
        if (img != null) {
            imageName = randomHex(16) + "." + ext;
            Files.write(UPLOADS.resolve(imageName), img);
        }
        synchronized (LOCK) {
            Complaint c = new Complaint();
            c.id = nextId++;
            c.student = u.username; c.studentName = u.name; c.category = category; c.location = location;
            c.title = title; c.description = desc; c.image = imageName; c.status = PENDING;
            c.note = ""; c.handler = ""; c.created = now(); c.updated = c.created;
            complaints.add(c);
            saveComplaints();
        }
        redirect(ex, "/student?m=submitted");
    }

    static void serveUpload(HttpExchange ex, User u, String name) throws IOException {
        if (u == null) { redirect(ex, "/login"); return; }
        if (!name.matches("[a-f0-9]{32}\\.(jpg|png|gif|webp)")) { html(ex, 404, "not found"); return; }
        boolean allowed = !STUDENT.equals(u.role);
        if (!allowed) {
            synchronized (LOCK) {
                for (Complaint c : complaints) if (c.image.equals(name) && c.student.equals(u.username)) allowed = true;
            }
        }
        Path p = UPLOADS.resolve(name);
        if (!allowed || !Files.exists(p)) { html(ex, 404, "not found"); return; }
        String type = name.endsWith(".png") ? "image/png" : name.endsWith(".gif") ? "image/gif" : name.endsWith(".webp") ? "image/webp" : "image/jpeg";
        send(ex, 200, type, Files.readAllBytes(p));
    }

    // ===================== بطاقة الشكوى والإحصائيات =====================
    static String card(Complaint c, boolean showStudent, String editForm) {
        StringBuilder b = new StringBuilder();
        b.append("<article class=\"card\"><div class=\"card-head\"><h3>#").append(c.id).append(" ").append(esc(c.title)).append("</h3>")
                .append(badge(c.status)).append("</div><div class=\"meta\">")
                .append("<span>📂 ").append(esc(c.category)).append("</span>")
                .append("<span>📍 ").append(esc(c.location)).append("</span>")
                .append("<span>🕒 ").append(esc(c.created)).append("</span>");
        if (showStudent) b.append("<span>👤 ").append(esc(c.studentName)).append(" (").append(esc(c.student)).append(")</span>");
        b.append("</div><p class=\"desc\">").append(nl2br(c.description)).append("</p>");
        if (!c.image.isEmpty())
            b.append("<a href=\"/uploads/").append(esc(c.image)).append("\" target=\"_blank\"><img class=\"thumb\" src=\"/uploads/")
                    .append(esc(c.image)).append("\" alt=\"صورة الشكوى\"></a>");
        if (!c.note.isEmpty())
            b.append("<div class=\"note\"><strong>ملاحظة قسم الصيانة:</strong><br>").append(nl2br(c.note)).append("</div>");
        if (!c.handler.isEmpty() && !showStudent) { /* لا نعرض اسم الموظف للطالب */ }
        b.append(editForm).append("</article>");
        return b.toString();
    }

    static String stats(List<Complaint> list) {
        int p = 0, i = 0, d = 0;
        for (Complaint c : list) {
            if (PENDING.equals(c.status)) p++; else if (IN_PROGRESS.equals(c.status)) i++; else d++;
        }
        return "<div class=\"stats\">"
                + "<div class=\"stat\"><b>" + list.size() + "</b><span>الكل</span></div>"
                + "<div class=\"stat st-p\"><b>" + p + "</b><span>قيد الانتظار</span></div>"
                + "<div class=\"stat st-i\"><b>" + i + "</b><span>قيد العمل</span></div>"
                + "<div class=\"stat st-d\"><b>" + d + "</b><span>تم التعديل</span></div></div>";
    }

    static String filters(String base, String f) {
        StringBuilder b = new StringBuilder("<nav class=\"chips\">");
        b.append("<a class=\"chip").append(f == null ? " active" : "").append("\" href=\"").append(base).append("\">الكل</a>");
        for (String s : STATUSES)
            b.append("<a class=\"chip").append(s.equals(f) ? " active" : "").append("\" href=\"").append(base).append("?f=").append(s).append("\">").append(statusLabel(s)).append("</a>");
        return b.append("</nav>").toString();
    }

    static List<Complaint> snapshot(String f) {
        List<Complaint> out = new ArrayList<>();
        synchronized (LOCK) {
            for (Complaint c : complaints) if (f == null || c.status.equals(f)) out.add(c);
        }
        Collections.reverse(out);
        return out;
    }

    // ===================== صفحة قسم الصيانة =====================
    static String handlerPage(User u, String flash, String f) throws IOException {
        if (f != null && !validStatus(f)) f = null;
        List<Complaint> all = snapshot(null), shown = snapshot(f);
        StringBuilder list = new StringBuilder();
        for (Complaint c : shown) {
            String form = "<form method=\"post\" action=\"/handler/update\" class=\"edit\">"
                    + "<input type=\"hidden\" name=\"id\" value=\"" + c.id + "\">"
                    + "<input type=\"hidden\" name=\"f\" value=\"" + (f == null ? "" : f) + "\">"
                    + "<select name=\"status\">";
            for (String s : STATUSES)
                form += "<option value=\"" + s + "\"" + (s.equals(c.status) ? " selected" : "") + ">" + statusLabel(s) + "</option>";
            form += "</select><textarea name=\"note\" maxlength=\"500\" placeholder=\"ملاحظة للطالب (اختياري)\">" + esc(c.note) + "</textarea>"
                    + "<button class=\"btn\">حفظ التعديل</button></form>";
            list.append(card(c, true, form));
        }
        if (shown.isEmpty()) list.append("<p class=\"empty\">لا توجد شكاوي في هذه الحالة.</p>");
        return page("قسم الصيانة", u, flash, tpl("handler.html", "STATS", stats(all), "FILTERS", filters("/handler", f), "LIST", list.toString()));
    }

    static void doUpdate(HttpExchange ex, User u) throws IOException {
        Map<String, String> f = form(ex);
        String status = param(f, "status"), note = param(f, "note"), filter = param(f, "f");
        int id;
        try { id = Integer.parseInt(param(f, "id")); } catch (NumberFormatException e) { redirect(ex, "/handler?m=bad"); return; }
        if (!validStatus(status) || note.length() > 500) { redirect(ex, "/handler?m=bad"); return; }
        synchronized (LOCK) {
            for (Complaint c : complaints) {
                if (c.id == id) {
                    c.status = status; c.note = note; c.handler = u.name; c.updated = now();
                    saveComplaints();
                    break;
                }
            }
        }
        redirect(ex, "/handler?" + (validStatus(filter) ? "f=" + filter + "&" : "") + "m=updated");
    }

    // ===================== صفحة المشرف =====================
    static String supervisorPage(User u, String flash, String f) throws IOException {
        if (f != null && !validStatus(f)) f = null;
        List<Complaint> all = snapshot(null), shown = snapshot(f);
        StringBuilder rows = new StringBuilder();
        for (Complaint c : shown) {
            rows.append("<tr><td>").append(c.id).append("</td><td>").append(esc(c.studentName)).append("<br><small>").append(esc(c.student)).append("</small></td>")
                    .append("<td><details><summary>").append(esc(c.title)).append("</summary><p>").append(nl2br(c.description)).append("</p>");
            if (!c.note.isEmpty()) rows.append("<p class=\"note\">").append(nl2br(c.note)).append("</p>");
            rows.append("</details>");
            if (!c.image.isEmpty()) rows.append("<a href=\"/uploads/").append(esc(c.image)).append("\" target=\"_blank\">📷 الصورة</a>");
            rows.append("</td><td>").append(esc(c.category)).append("<br><small>").append(esc(c.location)).append("</small></td>")
                    .append("<td>").append(badge(c.status)).append("</td>")
                    .append("<td>").append(c.handler.isEmpty() ? "—" : esc(c.handler)).append("</td>")
                    .append("<td><small>").append(esc(c.created)).append("<br>").append(esc(c.updated)).append("</small></td></tr>");
        }
        if (shown.isEmpty()) rows.append("<tr><td colspan=\"7\" class=\"empty\">لا توجد شكاوي.</td></tr>");

        StringBuilder staff = new StringBuilder();
        synchronized (LOCK) {
            for (User x : users.values()) {
                if (!HANDLER.equals(x.role)) continue;
                staff.append("<li><span>").append(esc(x.name)).append(" <small>(").append(esc(x.username)).append(")</small></span>")
                        .append("<form method=\"post\" action=\"/supervisor/delete-handler\"><input type=\"hidden\" name=\"username\" value=\"")
                        .append(esc(x.username)).append("\"><button class=\"btn btn-danger btn-sm\">حذف</button></form></li>");
            }
        }
        if (staff.length() == 0) staff.append("<li class=\"empty\">لا توجد حسابات بعد.</li>");
        return page("صفحة المشرف", u, flash, tpl("supervisor.html", "STATS", stats(all), "FILTERS", filters("/supervisor", f),
                "ROWS", rows.toString(), "STAFF", staff.toString()));
    }

    static void doCreateHandler(HttpExchange ex, User u) throws IOException {
        Map<String, String> f = form(ex);
        String username = param(f, "username"), name = param(f, "name"), pass = f.getOrDefault("password", "");
        if (name.length() < 2 || name.length() > 60 || !USERNAME_RE.matcher(username).matches() || pass.length() < 6) {
            redirect(ex, "/supervisor?m=bad"); return;
        }
        synchronized (LOCK) {
            if (users.containsKey(username)) { redirect(ex, "/supervisor?m=bad"); return; }
            addUser(username, name, HANDLER, pass);
        }
        redirect(ex, "/supervisor?m=created");
    }

    static void doDeleteHandler(HttpExchange ex) throws IOException {
        String username = param(form(ex), "username");
        synchronized (LOCK) {
            User x = users.get(username);
            if (x != null && HANDLER.equals(x.role)) {
                users.remove(username);
                saveUsers();
                sessions.values().removeIf(n -> n.equals(username));
            }
        }
        redirect(ex, "/supervisor?m=deleted");
    }
}
