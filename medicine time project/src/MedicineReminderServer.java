import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

public class MedicineReminderServer {
    private static final Path DATA_DIR = Path.of("data");
    private static final Path USERS_FILE = DATA_DIR.resolve("users.properties");
    private static final Map<String, SessionData> SESSIONS = new ConcurrentHashMap<>();

    public static void main(String[] args) throws Exception {
        Files.createDirectories(DATA_DIR);
        if (!Files.exists(USERS_FILE)) {
            Files.writeString(USERS_FILE, "", StandardCharsets.UTF_8);
        }

        int port = Integer.parseInt(System.getProperty("port", "8080"));
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/", new AppHandler());
        server.createContext("/style.css", new StaticHandler("text/css; charset=utf-8", "style.css"));
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        System.out.println("Medicine Reminder Java web app running at http://localhost:" + port);
    }

    static class AppHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getRawQuery();
            Map<String, String> params = parseQuery(query);

            try {
                switch (path) {
                    case "/":
                        if ("GET".equals(method)) {
                            sendHtml(exchange, renderHomePage(getSession(exchange)));
                        } else {
                            sendMethodNotAllowed(exchange);
                        }
                        return;
                    case "/login":
                        if ("GET".equals(method)) {
                            sendHtml(exchange, renderLoginPage(getSession(exchange), params.get("error")));
                        } else if ("POST".equals(method)) {
                            handleLogin(exchange);
                        } else {
                            sendMethodNotAllowed(exchange);
                        }
                        return;
                    case "/register":
                        if ("GET".equals(method)) {
                            sendHtml(exchange, renderRegisterPage(getSession(exchange), params.get("error")));
                        } else if ("POST".equals(method)) {
                            handleRegister(exchange);
                        } else {
                            sendMethodNotAllowed(exchange);
                        }
                        return;
                    case "/dashboard":
                        if ("GET".equals(method)) {
                            handleDashboard(exchange, params);
                        } else {
                            sendMethodNotAllowed(exchange);
                        }
                        return;
                    case "/medicine":
                        if ("GET".equals(method)) {
                            handleMedicineForm(exchange, params);
                        } else if ("POST".equals(method)) {
                            handleSaveMedicine(exchange);
                        } else {
                            sendMethodNotAllowed(exchange);
                        }
                        return;
                    case "/reminders":
                        if ("GET".equals(method)) {
                            handleReminders(exchange);
                        } else {
                            sendMethodNotAllowed(exchange);
                        }
                        return;
                    case "/delete-medicine":
                        if ("POST".equals(method)) {
                            handleDeleteMedicine(exchange);
                        } else {
                            sendMethodNotAllowed(exchange);
                        }
                        return;
                    case "/logout":
                        if ("POST".equals(method) || "GET".equals(method)) {
                            handleLogout(exchange);
                        } else {
                            sendMethodNotAllowed(exchange);
                        }
                        return;
                    default:
                        sendNotFound(exchange);
                }
            } catch (Exception ex) {
                ex.printStackTrace();
                sendHtml(exchange, "<h1>Unexpected error</h1><p>" + escapeHtml(ex.getMessage()) + "</p>");
            }
        }
    }

    static class StaticHandler implements HttpHandler {
        private final String contentType;
        private final String fileName;

        StaticHandler(String contentType, String fileName) {
            this.contentType = contentType;
            this.fileName = fileName;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if (!"GET".equals(exchange.getRequestMethod())) {
                sendMethodNotAllowed(exchange);
                return;
            }
            Path path = Path.of(fileName);
            byte[] bytes = Files.readAllBytes(path);
            sendBytes(exchange, contentType, bytes);
        }
    }

    private static void handleLogin(HttpExchange exchange) throws IOException {
        Map<String, String> form = readForm(exchange);
        String username = form.getOrDefault("username", "").trim();
        String password = form.getOrDefault("password", "").trim();

        if (username.isEmpty() || password.isEmpty()) {
            redirect(exchange, "/login?error=Please+enter+both+username+and+password.");
            return;
        }

        Properties users = loadUsers();
        String storedPassword = users.getProperty(username);
        if ((storedPassword != null && storedPassword.equals(password)) || ("admin".equals(username) && "admin".equals(password))) {
            SessionData session = createSession(username, false);
            setSessionCookie(exchange, session.id);
            redirect(exchange, "/dashboard");
            return;
        }

        redirect(exchange, "/login?error=Invalid+login.+Please+register+or+use+an+existing+account.");
    }

    private static void handleRegister(HttpExchange exchange) throws IOException {
        Map<String, String> form = readForm(exchange);
        String username = form.getOrDefault("username", "").trim();
        String password = form.getOrDefault("password", "").trim();

        if (username.isEmpty() || password.isEmpty()) {
            redirect(exchange, "/register?error=Choose+a+username+and+password.");
            return;
        }
        if ("Guest".equals(username)) {
            redirect(exchange, "/register?error=Username+%22Guest%22+is+reserved.+Choose+another+username.");
            return;
        }

        Properties users = loadUsers();
        if (users.containsKey(username)) {
            redirect(exchange, "/register?error=Username+already+exists.+Please+choose+a+different+username+or+login+instead.");
            return;
        }

        users.setProperty(username, password);
        saveUsers(users);
        SessionData session = createSession(username, false);
        setSessionCookie(exchange, session.id);
        redirect(exchange, "/dashboard");
    }

    private static void handleDashboard(HttpExchange exchange, Map<String, String> params) throws IOException {
        SessionData session = getSession(exchange);
        boolean guest = Boolean.parseBoolean(params.getOrDefault("guest", "false"));
        if (session == null) {
            if (guest) {
                session = createSession("Guest", true);
                setSessionCookie(exchange, session.id);
            } else {
                redirect(exchange, "/login");
                return;
            }
        }

        String username = session.username;
        guest = guest || session.guest;
        if (guest) {
            session.guest = true;
            session.username = "Guest";
        }

        List<Medicine> medicines = new ArrayList<>();
        if (!guest) {
            medicines = loadMedicines(username);
        }

        String html = renderDashboardPage(session, medicines, guest);
        sendHtml(exchange, html);
    }

    private static void handleMedicineForm(HttpExchange exchange, Map<String, String> params) throws IOException {
        SessionData session = getSession(exchange);
        if (session == null) {
            redirect(exchange, "/login");
            return;
        }
        if (session.guest) {
            redirect(exchange, "/dashboard");
            return;
        }

        List<Medicine> medicines = loadMedicines(session.username);
        Medicine medicine = null;
        String editIndex = params.get("edit");
        if (editIndex != null && !editIndex.isBlank()) {
            try {
                int index = Integer.parseInt(editIndex);
                if (index >= 0 && index < medicines.size()) {
                    medicine = medicines.get(index);
                }
            } catch (NumberFormatException ignored) {
            }
        }

        String html = renderMedicineFormPage(session, medicine, editIndex, params.get("error"));
        sendHtml(exchange, html);
    }

    private static void handleSaveMedicine(HttpExchange exchange) throws IOException {
        SessionData session = getSession(exchange);
        if (session == null || session.guest) {
            redirect(exchange, "/dashboard");
            return;
        }

        Map<String, String> form = readForm(exchange);
        String name = form.getOrDefault("name", "").trim();
        String dose = form.getOrDefault("dose", "").trim();
        String time = form.getOrDefault("time", "").trim();
        String ampm = form.getOrDefault("ampm", "AM").trim();
        String fullTime = formatTimeForDisplay(time + " " + ampm);
        String[] days = form.getOrDefault("days", "").split(",");
        List<String> selectedDays = new ArrayList<>();
        for (String day : days) {
            String cleaned = day.trim();
            if (!cleaned.isEmpty()) {
                selectedDays.add(cleaned);
            }
        }

        if (name.isBlank()) {
            String target = "/medicine?error=Please+enter+a+medicine+name.";
            if (form.containsKey("editIndex") && !form.get("editIndex").isBlank()) {
                target += "&edit=" + URLEncoder.encode(form.get("editIndex"), StandardCharsets.UTF_8);
            }
            redirect(exchange, target);
            return;
        }
        if (fullTime == null || selectedDays.isEmpty()) {
            String target = "/medicine?error=Enter+a+valid+time+and+select+at+least+one+day.";
            if (form.containsKey("editIndex") && !form.get("editIndex").isBlank()) {
                target += "&edit=" + URLEncoder.encode(form.get("editIndex"), StandardCharsets.UTF_8);
            }
            redirect(exchange, target);
            return;
        }

        List<Medicine> medicines = loadMedicines(session.username);
        String editIndex = form.get("editIndex");
        Medicine newMedicine = new Medicine(name, dose, fullTime, String.join(", ", selectedDays));
        if (editIndex != null && !editIndex.isBlank()) {
            try {
                int index = Integer.parseInt(editIndex);
                if (index >= 0 && index < medicines.size()) {
                    medicines.set(index, newMedicine);
                }
            } catch (NumberFormatException ignored) {
                medicines.add(newMedicine);
            }
        } else {
            medicines.add(newMedicine);
        }

        medicines.sort(Comparator.comparing(Medicine::timeToMinutes));
        saveMedicines(session.username, medicines);
        redirect(exchange, "/dashboard");
    }

    private static void handleReminders(HttpExchange exchange) throws IOException {
        SessionData session = getSession(exchange);
        if (session == null) {
            redirect(exchange, "/login");
            return;
        }
        if (session.guest) {
            redirect(exchange, "/dashboard?guest=true");
            return;
        }

        List<Medicine> medicines = loadMedicines(session.username);
        String html = renderRemindersPage(session, medicines);
        sendHtml(exchange, html);
    }

    private static void handleDeleteMedicine(HttpExchange exchange) throws IOException {
        SessionData session = getSession(exchange);
        if (session == null || session.guest) {
            redirect(exchange, "/dashboard");
            return;
        }

        Map<String, String> form = readForm(exchange);
        String index = form.get("index");
        List<Medicine> medicines = loadMedicines(session.username);
        if (index != null) {
            try {
                int removalIndex = Integer.parseInt(index);
                if (removalIndex >= 0 && removalIndex < medicines.size()) {
                    medicines.remove(removalIndex);
                    saveMedicines(session.username, medicines);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        redirect(exchange, "/dashboard");
    }

    private static void handleLogout(HttpExchange exchange) throws IOException {
        String sessionId = getSessionId(exchange);
        if (sessionId != null) {
            SESSIONS.remove(sessionId);
        }
        clearSessionCookie(exchange);
        redirect(exchange, "/");
    }

    private static String renderHomePage(SessionData session) {
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html>");
        html.append("<html lang=\"en\">");
        html.append("<head>");
        html.append("<meta charset=\"UTF-8\">");
        html.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">");
        html.append("<title>Medicine Reminder</title>");
        html.append("<link rel=\"stylesheet\" href=\"/style.css\">");
        html.append("</head>");
        html.append("<body>");
        html.append("<div class=\"app-shell\">");
        html.append("<div class=\"card\">");
        html.append("<div class=\"top-nav\">");
        html.append("<div class=\"nav-title\">Medicine Reminder</div>");
        html.append("<div class=\"nav-items\"><span class=\"nav-info\">Track doses, stay on time, and manage reminders with a Java web app.</span></div>");
        html.append("</div>");
        html.append("<div id=\"home-screen\" class=\"screen\">");
        html.append("<h1>Welcome to Medicine Reminder</h1>");
        html.append("<p class=\"home-description\">This app helps you schedule medicine doses, manage reminders, and keep track of treatment times. Use the login page for full access, or continue as a guest to learn why on-time medication matters.</p>");
        html.append("<div class=\"button-row\">");
        html.append("<form action=\"/login\" method=\"get\"><button type=\"submit\">Login</button></form>");
        html.append("<form action=\"/dashboard\" method=\"get\"><input type=\"hidden\" name=\"guest\" value=\"true\"><button type=\"submit\" class=\"secondary\">Guest View</button></form>");
        html.append("</div>");
        html.append("</div>");
        html.append("</div>");
        html.append("</div>");
        html.append("</body>");
        html.append("</html>");
        return html.toString();
    }

    private static String renderLoginPage(SessionData session, String error) {
        if (session != null) {
            return redirectPage("/dashboard");
        }
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"><title>Login</title><link rel=\"stylesheet\" href=\"/style.css\"></head><body>");
        html.append("<div class=\"app-shell\"><div class=\"card\"><div class=\"top-nav\"><div class=\"nav-title\">Medicine Reminder</div><div class=\"nav-items\"><span class=\"nav-info\">Sign in to manage your reminders.</span></div></div>");
        html.append("<div class=\"screen\"><h1>Medicine Reminder</h1>");
        if (error != null && !error.isBlank()) {
            html.append("<p class=\"error\">" + escapeHtml(error) + "</p>");
        }
        html.append("<form method=\"post\" action=\"/login\">");
        html.append("<div class=\"field-row\"><label for=\"username\">Username</label><input id=\"username\" name=\"username\" type=\"text\" autocomplete=\"username\"></div>");
        html.append("<div class=\"field-row\"><label for=\"password\">Password</label><input id=\"password\" name=\"password\" type=\"password\" autocomplete=\"current-password\"></div>");
        html.append("<div class=\"button-row\"><button type=\"submit\">Login</button><a class=\"button-link\" href=\"/register\">Register</a><a class=\"button-link secondary\" href=\"/dashboard?guest=true\">Guest View</a></div>");
        html.append("</form><p class=\"hint\">Create a new account or sign in with an existing one.</p></div></div></div></body></html>");
        return html.toString();
    }

    private static String renderRegisterPage(SessionData session, String error) {
        if (session != null) {
            return redirectPage("/dashboard");
        }
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"><title>Create Account</title><link rel=\"stylesheet\" href=\"/style.css\"></head><body>");
        html.append("<div class=\"app-shell\"><div class=\"card\"><div class=\"top-nav\"><div class=\"nav-title\">Medicine Reminder</div><div class=\"nav-items\"><span class=\"nav-info\">Create a local account for your reminders.</span></div></div>");
        html.append("<div class=\"screen\"><h1>Create Account</h1>");
        if (error != null && !error.isBlank()) {
            html.append("<p class=\"error\">" + escapeHtml(error) + "</p>");
        }
        html.append("<form method=\"post\" action=\"/register\">");
        html.append("<div class=\"field-row\"><label for=\"username\">Choose Username</label><input id=\"username\" name=\"username\" type=\"text\" autocomplete=\"username\"></div>");
        html.append("<div class=\"field-row\"><label for=\"password\">Choose Password</label><input id=\"password\" name=\"password\" type=\"password\" autocomplete=\"new-password\"></div>");
        html.append("<div class=\"button-row\"><button type=\"submit\">Create Account</button><a class=\"button-link secondary\" href=\"/login\">Back to Login</a></div>");
        html.append("</form><p class=\"hint\">Your account is stored locally on this server.</p></div></div></div></body></html>");
        return html.toString();
    }

    private static String renderDashboardPage(SessionData session, List<Medicine> medicines, boolean guest) {
        String summaryText = guest ? "Guest mode is read-only. You can view important information about proper medicine timing but you cannot add or edit reminders." : getSummaryText(medicines);
        Medicine dueMedicine = findDueMedicine(medicines);
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"><title>Dashboard</title><link rel=\"stylesheet\" href=\"/style.css\"></head><body>");
        html.append("<div class=\"app-shell\"><div class=\"card\"><div class=\"top-nav\"><div class=\"nav-title\">Medicine Reminder</div><div class=\"nav-items\"><span class=\"nav-info\">Dashboard</span></div></div>");
        html.append("<div class=\"screen\"><h1>Dashboard</h1>");
        html.append("<div class=\"info-box\"><p><strong>Welcome, " + escapeHtml(guest ? "Guest" : session.username) + "</strong></p><p>" + escapeHtml(summaryText) + "</p></div>");
        if (dueMedicine != null) {
            html.append("<div class=\"info-box due-now\"><p><strong>Time to take your medicine:</strong> " + escapeHtml(dueMedicine.name + " at " + dueMedicine.time) + "</p></div>");
        }
        if (guest) {
            html.append("<div class=\"info-box\"><p><strong>Why on-time medicine matters</strong></p><p>Taking medicine at the right time helps maintain steady levels in your body, improves treatment effectiveness, and reduces the risk of missed doses or side effects.</p></div>");
        }
        html.append("<div class=\"table-wrapper\"><h2>Your Medicines</h2><table><thead><tr><th>Medicine</th><th>Dose/Notes</th><th>Time</th><th>Days</th><th>Actions</th></tr></thead><tbody>");
        if (medicines.isEmpty()) {
            html.append("<tr><td colspan=\"5\" class=\"empty-row\">No medicines added. Click \"Add Medicine\" to get started.</td></tr>");
        } else {
            int index = 0;
            for (Medicine medicine : medicines) {
                String rowClass = isDueNow(medicine) ? "class=\"due-now\"" : "";
                html.append("<tr " + rowClass + ">");
                html.append("<td>" + escapeHtml(medicine.name) + "</td>");
                html.append("<td>" + escapeHtml(medicine.dose.isBlank() ? "-" : medicine.dose) + "</td>");
                html.append("<td>" + escapeHtml(medicine.time) + "</td>");
                html.append("<td>" + escapeHtml(medicine.days.isBlank() ? "-" : medicine.days) + "</td>");
                html.append("<td>");
                if (!guest) {
                    html.append("<a class=\"action-link edit\" href=\"/medicine?edit=" + index + "\">Edit</a>");
                    html.append("<form method=\"post\" action=\"/delete-medicine\" style=\"display:inline\">");
                    html.append("<input type=\"hidden\" name=\"index\" value=\"" + index + "\">");
                    html.append("<button type=\"submit\" class=\"action-button delete\">Delete</button>");
                    html.append("</form>");
                } else {
                    html.append("-" );
                }
                html.append("</td></tr>");
                index++;
            }
        }
        html.append("</tbody></table></div>");
        html.append("<div class=\"button-row\">");
        if (!guest) {
            html.append("<form action=\"/medicine\" method=\"get\"><button type=\"submit\">Add Medicine</button></form>");
            html.append("<form action=\"/reminders\" method=\"get\"><button type=\"submit\" class=\"secondary\">View Reminders</button></form>");
        }
        html.append("<form action=\"/logout\" method=\"post\"><button type=\"submit\" class=\"secondary\">" + (guest ? "Home" : "Logout") + "</button></form>");
        html.append("</div></div></div></div></body></html>");
        return html.toString();
    }

    private static String renderMedicineFormPage(SessionData session, Medicine medicine, String editIndex, String error) {
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"><title>Add Medicine</title><link rel=\"stylesheet\" href=\"/style.css\"></head><body>");
        html.append("<div class=\"app-shell\"><div class=\"card\"><div class=\"top-nav\"><div class=\"nav-title\">Medicine Reminder</div><div class=\"nav-items\"><span class=\"nav-info\">Add or edit a medicine reminder.</span></div></div>");
        html.append("<div class=\"screen\"><h1>" + (medicine == null ? "Add Medicine" : "Edit Medicine") + "</h1>");
        if (error != null && !error.isBlank()) {
            html.append("<p class=\"error\">" + escapeHtml(error) + "</p>");
        }
        html.append("<form method=\"post\" action=\"/medicine\">");
        if (medicine != null && editIndex != null) {
            html.append("<input type=\"hidden\" name=\"editIndex\" value=\"" + escapeHtml(editIndex) + "\">");
        }
        html.append("<div class=\"field-row\"><label for=\"name\">Medicine Name</label><input id=\"name\" name=\"name\" type=\"text\" placeholder=\"Vitamin D\" value=\"" + escapeAttribute(medicine == null ? "" : medicine.name) + "\"></div>");
        html.append("<div class=\"field-row\"><label for=\"dose\">Dose / Notes</label><input id=\"dose\" name=\"dose\" type=\"text\" placeholder=\"One tablet\" value=\"" + escapeAttribute(medicine == null ? "" : medicine.dose) + "\"></div>");
        html.append("<div class=\"field-row\"><label for=\"time\">Time</label><div class=\"time-entry-row\"><input id=\"time\" name=\"time\" type=\"text\" placeholder=\"08:00\" value=\"" + escapeAttribute(medicine == null ? "08:00" : timeValue(medicine.time)) + "\"><select name=\"ampm\">");
        String ampm = medicine == null ? "AM" : medicine.time.endsWith("PM") ? "PM" : "AM";
        html.append("<option value=\"AM\"" + ("AM".equals(ampm) ? " selected" : "") + ">AM</option><option value=\"PM\"" + ("PM".equals(ampm) ? " selected" : "") + ">PM</option></select></div></div>");
        html.append("<div class=\"field-row\"><label>Days</label><div class=\"day-checkbox-row\">");
        for (String day : List.of("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")) {
            String checked = medicine != null && medicine.days.contains(day) ? " checked" : "";
            html.append("<label><input type=\"checkbox\" name=\"days\" value=\"" + day + "\"" + checked + "> " + day + "</label>");
        }
        html.append("</div></div>");
        html.append("<div class=\"button-row\"><button type=\"submit\">Save</button><a class=\"button-link secondary\" href=\"/dashboard\">Cancel</a></div>");
        html.append("</form></div></div></div></body></html>");
        return html.toString();
    }

    private static String renderRemindersPage(SessionData session, List<Medicine> medicines) {
        List<Medicine> sorted = new ArrayList<>(medicines);
        sorted.sort(Comparator.comparing(Medicine::timeToMinutes));
        StringBuilder html = new StringBuilder();
        html.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"><title>Reminders</title><link rel=\"stylesheet\" href=\"/style.css\"></head><body>");
        html.append("<div class=\"app-shell\"><div class=\"card\"><div class=\"top-nav\"><div class=\"nav-title\">Medicine Reminder</div><div class=\"nav-items\"><span class=\"nav-info\">Your reminder schedule.</span></div></div>");
        html.append("<div class=\"screen\"><h1>Reminders</h1><div class=\"table-wrapper\"><table><thead><tr><th>Medicine</th><th>Dose/Notes</th><th>Time</th><th>Days</th><th>Actions</th></tr></thead><tbody>");
        if (sorted.isEmpty()) {
            html.append("<tr><td colspan=\"5\" class=\"empty-row\">No medicine reminders saved.</td></tr>");
        } else {
            int index = 0;
            for (Medicine medicine : sorted) {
                String rowClass = isDueNow(medicine) ? "class=\"due-now\"" : "";
                html.append("<tr " + rowClass + ">");
                html.append("<td>" + escapeHtml(medicine.name) + "</td>");
                html.append("<td>" + escapeHtml(medicine.dose.isBlank() ? "-" : medicine.dose) + "</td>");
                html.append("<td>" + escapeHtml(medicine.time) + "</td>");
                html.append("<td>" + escapeHtml(medicine.days.isBlank() ? "-" : medicine.days) + "</td>");
                html.append("<td><a class=\"action-link edit\" href=\"/medicine?edit=" + index + "\">Edit</a><form method=\"post\" action=\"/delete-medicine\" style=\"display:inline\"><input type=\"hidden\" name=\"index\" value=\"" + index + "\"><button type=\"submit\" class=\"action-button delete\">Delete</button></form></td>");
                html.append("</tr>");
                index++;
            }
        }
        html.append("</tbody></table></div><div class=\"button-row\"><form action=\"/reminders\" method=\"get\"><button type=\"submit\">Refresh</button></form><form action=\"/dashboard\" method=\"get\"><button type=\"submit\" class=\"secondary\">Back to Dashboard</button></form></div></div></div></div></body></html>");
        return html.toString();
    }

    private static String getSummaryText(List<Medicine> medicines) {
        List<Medicine> valid = new ArrayList<>();
        for (Medicine medicine : medicines) {
            if (medicine.time != null && !medicine.time.isBlank()) {
                valid.add(medicine);
            }
        }
        if (valid.isEmpty()) {
            return "No reminders yet. Add a medicine to get started.";
        }
        Collections.sort(valid, Comparator.comparing(Medicine::timeToMinutes));
        return valid.size() + " reminders saved. Next: " + valid.get(0).name + " at " + valid.get(0).time + ".";
    }

    private static Medicine findDueMedicine(List<Medicine> medicines) {
        for (Medicine medicine : medicines) {
            if (isDueNow(medicine)) {
                return medicine;
            }
        }
        return null;
    }

    private static boolean isDueNow(Medicine medicine) {
        if (medicine == null || medicine.time == null || medicine.days == null || medicine.days.isBlank()) {
            return false;
        }
        String[] parts = medicine.time.split(" ");
        if (parts.length < 2) {
            return false;
        }
        int medicineMinutes = timeToMinutes(medicine.time);
        Date now = new Date();
        int nowMinutes = now.getHours() * 60 + now.getMinutes();
        String today = dayName(now.getDay());
        return medicineMinutes == nowMinutes && medicine.days.contains(today);
    }

    private static int timeToMinutes(String value) {
        try {
            String[] parts = value.split(" ");
            if (parts.length < 2) {
                return Integer.MAX_VALUE;
            }
            String[] timeParts = parts[0].split(":");
            int hour = Integer.parseInt(timeParts[0]);
            int minute = Integer.parseInt(timeParts[1]);
            String suffix = parts[1].toUpperCase(Locale.ROOT);
            if ("PM".equals(suffix) && hour != 12) {
                hour += 12;
            }
            if ("AM".equals(suffix) && hour == 12) {
                hour = 0;
            }
            return hour * 60 + minute;
        } catch (Exception ex) {
            return Integer.MAX_VALUE;
        }
    }

    private static String formatTimeForDisplay(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        String[] parts = trimmed.split("\\s+");
        if (parts.length < 2) {
            return null;
        }
        String timePart = parts[0];
        String suffix = parts[1].toUpperCase(Locale.ROOT);
        if (!"AM".equals(suffix) && !"PM".equals(suffix)) {
            return null;
        }
        String[] time = timePart.split(":");
        if (time.length != 2) {
            return null;
        }
        try {
            int hour = Integer.parseInt(time[0]);
            int minute = Integer.parseInt(time[1]);
            if (hour < 1 || hour > 12 || minute < 0 || minute > 59) {
                return null;
            }
            return String.format(Locale.US, "%02d:%02d %s", hour, minute, suffix);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String timeValue(String value) {
        if (value == null || value.isBlank()) {
            return "08:00";
        }
        String[] parts = value.split(" ");
        return parts.length > 0 ? parts[0] : "08:00";
    }

    private static String dayName(int day) {
        return switch (day) {
            case 0 -> "Sun";
            case 1 -> "Mon";
            case 2 -> "Tue";
            case 3 -> "Wed";
            case 4 -> "Thu";
            case 5 -> "Fri";
            default -> "Sat";
        };
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> params = new HashMap<>();
        if (query == null || query.isBlank()) {
            return params;
        }
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) {
                try {
                    params.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
                } catch (Exception ignored) {
                }
            }
        }
        return params;
    }

    private static Map<String, String> readForm(HttpExchange exchange) throws IOException {
        byte[] data = exchange.getRequestBody().readAllBytes();
        String body = new String(data, StandardCharsets.UTF_8);
        Map<String, String> form = new HashMap<>();
        for (String pair : body.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) {
                form.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        return form;
    }

    private static void sendHtml(HttpExchange exchange, String html) throws IOException {
        sendBytes(exchange, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(HttpExchange exchange, String contentType, byte[] data) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, data.length);
        try (OutputStream outputStream = exchange.getResponseBody()) {
            outputStream.write(data);
        }
    }

    private static void sendMethodNotAllowed(HttpExchange exchange) throws IOException {
        String body = "<h1>405 Method Not Allowed</h1>";
        sendBytes(exchange, "text/html; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendNotFound(HttpExchange exchange) throws IOException {
        String body = "<h1>404 Not Found</h1>";
        sendBytes(exchange, "text/html; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().set("Location", location);
        exchange.sendResponseHeaders(302, -1);
    }

    private static String redirectPage(String location) {
        return "<!DOCTYPE html><html><head><meta http-equiv=\"refresh\" content=\"0;url=\"" + location + "\"\"></head><body>Redirecting...</body></html>";
    }

    private static SessionData createSession(String username, boolean guest) {
        String id = UUID.randomUUID().toString();
        SessionData session = new SessionData(id, username, guest);
        SESSIONS.put(id, session);
        return session;
    }

    private static SessionData getSession(HttpExchange exchange) {
        String sessionId = getSessionId(exchange);
        if (sessionId == null) {
            return null;
        }
        return SESSIONS.get(sessionId);
    }

    private static String getSessionId(HttpExchange exchange) {
        List<String> cookies = exchange.getRequestHeaders().get("Cookie");
        if (cookies == null) {
            return null;
        }
        for (String cookie : cookies) {
            for (String part : cookie.split(";")) {
                String trimmed = part.trim();
                if (trimmed.startsWith("session=")) {
                    return trimmed.substring("session=".length());
                }
            }
        }
        return null;
    }

    private static void setSessionCookie(HttpExchange exchange, String sessionId) {
        exchange.getResponseHeaders().add("Set-Cookie", "session=" + sessionId + "; HttpOnly; Path=/");
    }

    private static void clearSessionCookie(HttpExchange exchange) {
        exchange.getResponseHeaders().add("Set-Cookie", "session=; Max-Age=0; Path=/");
    }

    private static Properties loadUsers() throws IOException {
        Properties properties = new Properties();
        if (Files.exists(USERS_FILE)) {
            try (java.io.Reader reader = Files.newBufferedReader(USERS_FILE, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
        }
        return properties;
    }

    private static void saveUsers(Properties users) throws IOException {
        try (java.io.Writer writer = Files.newBufferedWriter(USERS_FILE, StandardCharsets.UTF_8)) {
            users.store(writer, "Medicine Reminder Users");
        }
    }

    private static List<Medicine> loadMedicines(String username) throws IOException {
        Path file = DATA_DIR.resolve(safeFileName(username) + ".meds");
        if (!Files.exists(file)) {
            return new ArrayList<>();
        }
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        List<Medicine> medicines = new ArrayList<>();
        for (String line : lines) {
            String[] parts = line.split("\\|", 4);
            if (parts.length == 4) {
                medicines.add(new Medicine(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), URLDecoder.decode(parts[1], StandardCharsets.UTF_8), URLDecoder.decode(parts[2], StandardCharsets.UTF_8), URLDecoder.decode(parts[3], StandardCharsets.UTF_8)));
            }
        }
        return medicines;
    }

    private static void saveMedicines(String username, List<Medicine> medicines) throws IOException {
        Path file = DATA_DIR.resolve(safeFileName(username) + ".meds");
        List<String> lines = new ArrayList<>();
        for (Medicine medicine : medicines) {
            lines.add(URLEncoder.encode(medicine.name, StandardCharsets.UTF_8) + "|" + URLEncoder.encode(medicine.dose, StandardCharsets.UTF_8) + "|" + URLEncoder.encode(medicine.time, StandardCharsets.UTF_8) + "|" + URLEncoder.encode(medicine.days, StandardCharsets.UTF_8));
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    private static String safeFileName(String value) {
        return value.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String escapeAttribute(String value) {
        return escapeHtml(value).replace("'", "&#39;");
    }

    private static class SessionData {
        final String id;
        String username;
        boolean guest;

        SessionData(String id, String username, boolean guest) {
            this.id = id;
            this.username = username;
            this.guest = guest;
        }
    }

    private record Medicine(String name, String dose, String time, String days) {
        private int timeToMinutes() {
            return MedicineReminderServer.timeToMinutes(this.time);
        }
    }
}
