import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * Builds the test version ("MetaNotes Test") and opens it on the virtual phone or on a phone connected by USB.
 * One plain Java file without libraries, so it runs the same on Windows, Linux and macOS; `run` (Linux, macOS) and
 * `run.cmd` (Windows) only look for Java and start it.
 *
 *   run emulator [name of the virtual phone]
 *   run phone [serial number, if several are connected]
 *   run signing-key    makes the key that signs releases (once), for .github/workflows/release.yml
 *
 * Installing updates the app that is there and keeps its data.
 */
public class Run {
    static final String APP = "app.metanotes.test";
    static final String ACTIVITY = "app.metanotes.MainActivity";
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    static final Path HOME = Path.of(System.getProperty("user.home"));
    static final Path JAVA = Path.of(System.getProperty("java.home"));

    static Path root;
    static Path sdk;

    /** A problem to tell the user in plain words, without a stack trace. */
    static class Problem extends RuntimeException {
        Problem(String message) { super(message); }
    }

    public static void main(String[] args) throws Exception {
        try {
            root = Path.of(args[0]).toRealPath();
            String what = args.length > 1 ? args[1] : "";
            String name = args.length > 2 ? args[2] : null;
            switch (what) {
                case "emulator":
                    prepare();
                    build();
                    install(emulator(name));
                    break;
                case "phone":
                    prepare();
                    String phone = phone(name); // before the build: a missing phone shows at once
                    build();
                    install(phone);
                    break;
                case "signing-key":
                    signingKey();
                    break;
                default:
                    System.out.println("run emulator      build the test version and open it on the virtual phone (started if needed)");
                    System.out.println("run phone         build the test version, install it on the phone connected by USB, and open it");
                    System.out.println("run signing-key   make the key that signs releases (once)");
                    if (!what.isEmpty()) System.exit(1);
            }
        } catch (Problem p) {
            System.err.println("\n" + p.getMessage());
            System.exit(1);
        }
    }

    // ---- Finding things ----

    static void prepare() throws IOException {
        if (Runtime.version().feature() < 21 || !Files.exists(JAVA.resolve(exe("bin/javac")))) {
            throw new Problem("The build needs a JDK 21 or later; this is Java " + Runtime.version().feature() + " in " + JAVA
                + ". Install Android Studio or a newer JDK, or set JAVA_HOME.");
        }
        List<String> places = new ArrayList<>();
        Path local = root.resolve("local.properties"); // written by Android Studio
        if (Files.exists(local)) {
            Properties p = new Properties();
            try (var in = Files.newInputStream(local)) { p.load(in); }
            places.add(p.getProperty("sdk.dir"));
        }
        places.add(System.getenv("ANDROID_HOME"));
        if (WINDOWS) places.add(System.getenv("LOCALAPPDATA") + "\\Android\\Sdk");
        places.add(HOME.resolve("Android/Sdk").toString());
        places.add(HOME.resolve("Library/Android/sdk").toString());
        for (String place : places) {
            if (place != null && Files.exists(Path.of(place, exe("platform-tools/adb")))) {
                sdk = Path.of(place);
                return;
            }
        }
        throw new Problem("The Android SDK was not found. Open the project once in Android Studio, or set ANDROID_HOME.");
    }

    static String exe(String path) { return WINDOWS ? path + ".exe" : path; }

    // ---- Phones ----

    /** The connected devices: serial number → state ("device": ready; "unauthorized": waits for a tap on the phone). */
    static List<String[]> devices() throws Exception {
        return adb("devices").lines().skip(1).map(l -> l.trim().split("\\s+")).filter(d -> d.length >= 2).collect(Collectors.toList());
    }

    static String phone(String name) throws Exception {
        List<String[]> phones = devices().stream().filter(d -> !d[0].startsWith("emulator-")).collect(Collectors.toList());
        List<String> ready = phones.stream().filter(d -> d[1].equals("device")).map(d -> d[0]).collect(Collectors.toList());
        if (name != null) {
            if (ready.contains(name)) return name;
            throw new Problem("No phone " + name + " is ready. Connected: " + (ready.isEmpty() ? "none" : String.join(", ", ready)));
        }
        if (ready.size() == 1) return ready.get(0);
        if (ready.size() > 1) throw new Problem("More than one phone is connected. Name one, for example: run phone " + ready.get(0));
        if (phones.stream().anyMatch(d -> d[1].equals("unauthorized"))) {
            throw new Problem("The phone asks whether to trust this computer: unlock it, tap Allow, and run this again.");
        }
        if (phones.stream().anyMatch(d -> d[1].equals("no"))) { // "no permissions", Linux only
            throw new Problem("Linux doesn't let you use the phone yet. On Ubuntu or Debian: sudo apt install android-sdk-platform-tools-common, then plug it in again.");
        }
        throw new Problem("No phone found. Connect it by USB and turn on USB debugging: Settings, About phone, tap Build number 7 times; "
            + "then Developer options, USB debugging.");
    }

    static String runningEmulator() throws Exception {
        return devices().stream().filter(d -> d[0].startsWith("emulator-") && d[1].equals("device")).map(d -> d[0]).findFirst().orElse(null);
    }

    static String emulator(String name) throws Exception {
        Process started = null;
        File log = null;
        if (runningEmulator() == null) {
            Path program = sdk.resolve(exe("emulator/emulator"));
            List<String> phones = !Files.exists(program) ? List.of()
                : read(program.toString(), "-list-avds").lines().map(String::trim).filter(l -> l.matches("[\\w.\\-]+")).collect(Collectors.toList());
            if (phones.isEmpty()) throw new Problem("There is no virtual phone yet. Make one in Android Studio: Tools, Device Manager.");
            String phone = name != null ? name : phones.get(0);
            if (!phones.contains(phone)) throw new Problem("There is no virtual phone called " + phone + ". There is: " + String.join(", ", phones));
            System.out.println("Starting the virtual phone " + phone + "...");
            log = File.createTempFile("metanotes-emulator", ".log");
            // Keeps running after this program ends.
            started = new ProcessBuilder(program.toString(), "-avd", phone)
                .redirectInput(ProcessBuilder.Redirect.from(new File(WINDOWS ? "NUL" : "/dev/null")))
                .redirectErrorStream(true).redirectOutput(log).start();
        }
        long until = System.currentTimeMillis() + 5 * 60_000;
        while (System.currentTimeMillis() < until) {
            String serial = runningEmulator();
            if (serial != null && adb("-s", serial, "shell", "getprop", "sys.boot_completed").trim().equals("1")) return serial;
            if (started != null && !started.isAlive() && started.exitValue() != 0) {
                throw new Problem("The virtual phone stopped while starting:\n" + Files.readString(log.toPath()).trim());
            }
            Thread.sleep(2_000);
        }
        throw new Problem("The virtual phone did not start within 5 minutes." + (log == null ? "" : " What it said: " + log));
    }

    // ---- The app ----

    static void build() throws Exception {
        System.out.println("Building the app...");
        ProcessBuilder b = new ProcessBuilder(WINDOWS
            ? List.of("cmd", "/c", root.resolve("gradlew.bat").toString(), ":app:assembleDebug", "--console=plain", "-q")
            : List.of("sh", root.resolve("gradlew").toString(), ":app:assembleDebug", "--console=plain", "-q"));
        Map<String, String> env = b.environment();
        env.put("JAVA_HOME", JAVA.toString());
        env.put("ANDROID_HOME", sdk.toString());
        if (b.directory(root.toFile()).inheritIO().start().waitFor() != 0) throw new Problem("The build failed; the reason is above.");
    }

    static void install(String serial) throws Exception {
        System.out.println("Installing on " + serial + "...");
        String apk = root.resolve("app/build/outputs/apk/debug/app-debug.apk").toString();
        String answer = adb("-s", serial, "install", "-r", apk);
        if (!answer.contains("Success")) {
            System.err.println(answer.trim());
            throw new Problem("The app could not be installed." + (!answer.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") ? ""
                : " The phone has a MetaNotes Test built on another computer. Uninstall that one first (its data on the phone goes: sync before)."));
        }
        String opened = adb("-s", serial, "shell", "am", "start", "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", APP + "/" + ACTIVITY);
        if (opened.contains("Error")) throw new Problem("Installed, but the app could not be opened. Open it on the phone.");
        System.out.println("MetaNotes Test is open.");
    }

    // ---- The signing key ----

    /** Made outside the project, so it can't be committed. keytool asks for the password itself: it passes nowhere else. */
    static void signingKey() throws Exception {
        Path dir = HOME.resolve("MetaNotes signing key");
        Path key = dir.resolve("metanotes-release.p12");
        Path text = dir.resolve("SIGNING_KEY.txt");
        if (Files.exists(key)) {
            System.out.println("The key exists already; it is kept as it is.");
        } else {
            Files.createDirectories(dir);
            if (!WINDOWS) Files.setPosixFilePermissions(dir, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            System.out.println("Choose a password for the key (at least 6 characters; nothing shows while you type).");
            int code = new ProcessBuilder(JAVA.resolve(exe("bin/keytool")).toString(), "-genkeypair", "-storetype", "PKCS12",
                "-keystore", key.toString(), "-alias", "metanotes", "-keyalg", "RSA", "-keysize", "4096", "-validity", "18250",
                "-dname", "CN=MetaNotes").inheritIO().start().waitFor();
            if (code != 0 || !Files.exists(key)) throw new Problem("No key was made.");
        }
        Files.writeString(text, Base64.getEncoder().encodeToString(Files.readAllBytes(key)));
        System.out.println("\nThe key is " + key);
        System.out.println("Back up that file and its password: without them no later version can update the app on a phone.\n");
        System.out.println("On GitHub, in the repository: Settings, Secrets and variables, Actions, New repository secret. Make two:");
        System.out.println("  SIGNING_KEY        everything in " + text);
        System.out.println("  SIGNING_PASSWORD   the password you chose");
        System.out.println("Then delete " + text.getFileName() + ".");
    }

    // ---- Programs ----

    static String adb(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(sdk.resolve(exe("platform-tools/adb")).toString()));
        command.addAll(List.of(args));
        return read(command.toArray(new String[0]));
    }

    /** Runs a program and returns what it printed. */
    static String read(String... command) throws Exception {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes());
        p.waitFor();
        return out;
    }
}
