package genomeia.modloader.gui;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.TableModel;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Standalone manager GUI for the Genomeia mod loader (not launched by the game).
 * Run: java -cp genomeia-modloader.jar genomeia.modloader.gui.ModLoaderGui
 * (--genomeia-gui-self-test runs the non-UI logic tests and exits.)
 */
public final class ModLoaderGui {

    static final String VERSION = "1.0";
    static final String LOADER_MAIN_CLASS = "genomeia.modloader.BootstrapMain";
    static final String ORIGINAL_MAIN_CLASS = "io.github.some_example_name.lwjgl3.Lwjgl3Launcher";
    static final String LOADER_JAR_NAME = "genomeia-modloader.jar";
    private static final String DEFAULT_GAME_DIR = "C:\\Users\\abdul\\Downloads\\genomeia-windows";

    // ------------------------------------------------------------------ model

    record ModMeta(boolean enabled, String name, String id, String version, Path file) {}

    private static final Pattern JSON_FIELD = Pattern.compile("\"%s\"\\s*:\\s*\"([^\"]*)\"");

    static List<ModMeta> scanMods(Path modsDir) throws IOException {
        List<ModMeta> out = new ArrayList<>();
        if (modsDir == null || !Files.isDirectory(modsDir)) return out;
        try (Stream<Path> stream = Files.list(modsDir)) {
            List<Path> files = stream
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase();
                        return n.endsWith(".jar") || n.endsWith(".jar.disabled");
                    })
                    .filter(p -> !p.getFileName().toString().equalsIgnoreCase(LOADER_JAR_NAME))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
            for (Path file : files) out.add(inspectMod(file));
        }
        return out;
    }

    static ModMeta inspectMod(Path file) {
        String fileName = file.getFileName().toString();
        boolean enabled = !fileName.toLowerCase().endsWith(".disabled");
        String base = fileName;
        if (base.toLowerCase().endsWith(".disabled")) base = base.substring(0, base.length() - ".disabled".length());
        if (base.toLowerCase().endsWith(".jar")) base = base.substring(0, base.length() - 4);
        String name = base, id = base, version = "?";
        try (JarFile jar = new JarFile(file.toFile())) {
            String json = readEntry(jar, "genomeia.mod.json");
            if (json != null) {
                name = valueOr(jsonField(json, "name"), name);
                id = valueOr(jsonField(json, "id"), id);
                version = valueOr(jsonField(json, "version"), version);
            } else {
                String services = readEntry(jar, "META-INF/services/genomeia.modloader.api.GenomeiaMod");
                if (services != null) {
                    for (String line : services.split("\\R")) {
                        String trimmed = line.trim();
                        if (!trimmed.isEmpty() && !trimmed.startsWith("#")) { id = trimmed; break; }
                    }
                }
            }
        } catch (Exception ignored) {
            // Unreadable jar: still list it by file name so the user can remove it.
        }
        return new ModMeta(enabled, name, id, version, file);
    }

    /** Renames <name>.jar <-> <name>.jar.disabled. Disabled mods are skipped by the loader. */
    static Path setEnabled(Path file, boolean enabled) throws IOException {
        String fileName = file.getFileName().toString();
        Path target;
        if (enabled) {
            String stripped = fileName.toLowerCase().endsWith(".disabled")
                    ? fileName.substring(0, fileName.length() - ".disabled".length()) : fileName;
            target = file.resolveSibling(stripped);
        } else {
            target = file.resolveSibling(fileName + ".disabled");
        }
        if (!target.equals(file)) {
            if (Files.exists(target)) throw new IOException("target already exists: " + target.getFileName());
            Files.move(file, target);
        }
        return target;
    }

    static boolean isGameDir(Path dir) {
        return dir != null && Files.isRegularFile(dir.resolve("app").resolve("Genomeia.json"));
    }

    static boolean isInstalled(Path gameDir) {
        try {
            String json = Files.readString(gameDir.resolve("app").resolve("Genomeia.json"), StandardCharsets.UTF_8);
            return json.contains(LOADER_MAIN_CLASS) && json.contains(LOADER_JAR_NAME);
        } catch (Exception e) {
            return false;
        }
    }

    static Path findGameJar(Path gameDir) {
        try (Stream<Path> stream = Files.list(gameDir)) {
            return stream.filter(p -> p.getFileName().toString().matches("Genomeia.*\\.jar"))
                    .sorted().findFirst().orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    static void installInto(Path gameDir, Path loaderJar, Path exampleModsDir) throws IOException {
        Path jsonPath = gameDir.resolve("app").resolve("Genomeia.json");
        if (!Files.isRegularFile(jsonPath)) throw new IOException("missing " + jsonPath);
        Path backup = jsonPath.resolveSibling("Genomeia.json.genomeia-modloader.bak");
        if (!Files.exists(backup)) Files.copy(jsonPath, backup);

        Files.copy(loaderJar, gameDir.resolve(LOADER_JAR_NAME), StandardCopyOption.REPLACE_EXISTING);

        Path modsDir = gameDir.resolve("mods");
        Files.createDirectories(modsDir);
        if (exampleModsDir != null && Files.isDirectory(exampleModsDir)) {
            try (Stream<Path> stream = Files.list(exampleModsDir)) {
                for (Path jar : stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar")).toList()) {
                    Path target = modsDir.resolve(jar.getFileName().toString());
                    if (!Files.exists(target)) Files.copy(jar, target);
                }
            }
        }

        String json = Files.readString(jsonPath, StandardCharsets.UTF_8);
        if (!json.contains("\"" + LOADER_JAR_NAME + "\"")) {
            json = json.replaceFirst("(?s)(\"classPath\"\\s*:\\s*\\[)", "$1\"" + LOADER_JAR_NAME + "\",");
        }
        json = json.replaceFirst("\"mainClass\"\\s*:\\s*\"[^\"]*\"", "\"mainClass\":\"" + LOADER_MAIN_CLASS + "\"");
        // Files.writeString with UTF-8 writes no BOM (unlike PowerShell 5.1) - the launcher needs that.
        Files.writeString(jsonPath, json, StandardCharsets.UTF_8);
    }

    static void uninstallFrom(Path gameDir, Path ownJar) throws IOException {
        Path jsonPath = gameDir.resolve("app").resolve("Genomeia.json");
        Path backup = jsonPath.resolveSibling("Genomeia.json.genomeia-modloader.bak");
        if (Files.exists(backup)) {
            Files.copy(backup, jsonPath, StandardCopyOption.REPLACE_EXISTING);
        } else if (Files.exists(jsonPath)) {
            String json = Files.readString(jsonPath, StandardCharsets.UTF_8);
            json = json.replace("\"" + LOADER_JAR_NAME + "\",", "").replace(",\"" + LOADER_JAR_NAME + "\"", "")
                    .replace("\"" + LOADER_JAR_NAME + "\"", "");
            json = json.replaceFirst("\"mainClass\"\\s*:\\s*\"[^\"]*\"", "\"mainClass\":\"" + ORIGINAL_MAIN_CLASS + "\"");
            Files.writeString(jsonPath, json, StandardCharsets.UTF_8);
        }
        Path loaderInGame = gameDir.resolve(LOADER_JAR_NAME);
        boolean isOwnJar = ownJar != null && Files.exists(loaderInGame) && Files.exists(ownJar)
                && Files.isSameFile(loaderInGame, ownJar);
        if (!isOwnJar) Files.deleteIfExists(loaderInGame);
    }

    private static String readEntry(JarFile jar, String name) throws IOException {
        JarEntry entry = jar.getJarEntry(name);
        if (entry == null) return null;
        try (InputStream in = jar.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String jsonField(String json, String field) {
        Matcher m = Pattern.compile(String.format(JSON_FIELD.pattern(), Pattern.quote(field))).matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private static String valueOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    static Path ownJar() {
        try {
            var location = ModLoaderGui.class.getProtectionDomain().getCodeSource().getLocation();
            if (location == null) return null;
            Path path = Path.of(location.toURI());
            return Files.isRegularFile(path) ? path : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ self-test

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void runSelfTest() throws Exception {
        Path tmp = Files.createTempDirectory("genomeia-gui-selftest");
        Path mods = tmp.resolve("mods");
        Files.createDirectories(mods);
        Path dummy = mods.resolve("dummy-mod.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(dummy))) {
            jar.putNextEntry(new JarEntry("genomeia.mod.json"));
            jar.write("{\"id\":\"dummy\",\"name\":\"Dummy Mod\",\"version\":\"2.5\",\"entrypoint\":\"x.Y\"}".getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
            jar.putNextEntry(new JarEntry("x/Y.class"));
            jar.write(new byte[]{1, 2, 3});
            jar.closeEntry();
        }
        List<ModMeta> scanned = scanMods(mods);
        check(scanned.size() == 1 && scanned.get(0).enabled() && "Dummy Mod".equals(scanned.get(0).name())
                && "2.5".equals(scanned.get(0).version()), "scan/parse: " + scanned);
        Path disabled = setEnabled(dummy, false);
        check(disabled.getFileName().toString().equals("dummy-mod.jar.disabled") && !scanMods(mods).get(0).enabled(), "disable");
        setEnabled(disabled, true);
        check(scanMods(mods).get(0).enabled(), "re-enable");

        Path game = tmp.resolve("game");
        Files.createDirectories(game.resolve("app"));
        String original = "{\"classPath\":[\"Genomeia-0.2.4.jar\"],\"mainClass\":\"" + ORIGINAL_MAIN_CLASS
                + "\",\"runOnFirstThread\":true,\"useZgcIfSupportedOs\":true,\"useMainAsContextClassLoader\":false,\"vmArgs\":[]}";
        Path jsonPath = game.resolve("app").resolve("Genomeia.json");
        Files.writeString(jsonPath, original, StandardCharsets.UTF_8);
        Files.writeString(game.resolve("Genomeia-0.2.4.jar"), "", StandardCharsets.UTF_8);
        Path loaderJar = tmp.resolve(LOADER_JAR_NAME);
        Files.writeString(loaderJar, "fake loader", StandardCharsets.UTF_8);

        installInto(game, loaderJar, mods);
        check(isInstalled(game), "installed flag");
        check(Files.exists(game.resolve(LOADER_JAR_NAME)), "loader copied");
        check(Files.exists(game.resolve("mods").resolve("dummy-mod.jar")), "example mod copied");
        byte[] jsonBytes = Files.readAllBytes(jsonPath);
        check(jsonBytes.length > 0 && jsonBytes[0] == '{', "json has no BOM");
        check(Files.exists(jsonPath.resolveSibling("Genomeia.json.genomeia-modloader.bak")), "backup exists");

        uninstallFrom(game, null);
        check(!isInstalled(game), "uninstalled flag");
        check(Files.readString(jsonPath, StandardCharsets.UTF_8).equals(original), "json restored");
        check(!Files.exists(game.resolve(LOADER_JAR_NAME)), "loader removed");
        System.out.println("GENOMEIA GUI SELF-TEST PASS");
    }

    // ------------------------------------------------------------------ GUI

    private final Path configFile;
    private JTextField gameDirField;
    private JTextField modsDirField;
    private JLabel installStatusLabel;
    private JLabel gameStatusLabel;
    private JLabel statusBar;
    private JTable modsTable;
    private DefaultTableModel modsModel;
    private List<ModMeta> currentMods = List.of();
    private boolean refreshingTable;
    private JTextArea logArea;
    private JCheckBox autoRefreshLog;
    private JButton installButton;
    private JButton uninstallButton;

    private ModLoaderGui(Path configFile) {
        this.configFile = configFile;
    }

    public static void main(String[] args) {
        for (String arg : args) {
            if ("--genomeia-gui-self-test".equals(arg)) {
                try {
                    runSelfTest();
                } catch (Throwable t) {
                    System.err.println("SELF-TEST FAILED: " + t);
                    t.printStackTrace();
                    System.exit(1);
                }
                return;
            }
        }
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        SwingUtilities.invokeLater(() -> new ModLoaderGui(defaultConfigFile()).buildAndShow());
    }

    private static Path defaultConfigFile() {
        Path own = ownJar();
        if (own != null && own.getParent() != null) {
            return own.getParent().resolve("genomeia-modloader-gui.properties");
        }
        return Path.of(System.getProperty("user.home"), ".genomeia-modloader", "genomeia-modloader-gui.properties");
    }

    private Properties loadConfig() {
        Properties props = new Properties();
        try {
            if (configFile != null && Files.isRegularFile(configFile)) {
                try (InputStream in = Files.newInputStream(configFile)) {
                    props.load(in);
                }
            }
        } catch (Exception ignored) {
        }
        return props;
    }

    private void saveConfig() {
        if (configFile == null) return;
        try {
            if (configFile.getParent() != null) Files.createDirectories(configFile.getParent());
            Properties props = new Properties();
            props.setProperty("gameDir", gameDirField.getText().trim());
            props.setProperty("modsDir", modsDirField.getText().trim());
            try (var out = Files.newOutputStream(configFile)) {
                props.store(out, "Genomeia Mod Loader GUI");
            }
        } catch (Exception ignored) {
        }
    }

    private Path gameDir() { return Path.of(gameDirField.getText().trim()); }
    private Path modsDir() { return Path.of(modsDirField.getText().trim()); }

    private void buildAndShow() {
        Properties config = loadConfig();
        String initialGameDir = firstNonBlank(
                System.getProperty("genomeia.gameDir"),
                config.getProperty("gameDir"),
                isGameDir(Path.of(DEFAULT_GAME_DIR)) ? DEFAULT_GAME_DIR : null,
                System.getProperty("user.dir", "."));
        String initialModsDir = firstNonBlank(
                System.getProperty("genomeia.modsDir"),
                config.getProperty("modsDir"),
                Path.of(initialGameDir).resolve("mods").toString());

        JFrame frame = new JFrame("Genomeia Mod Loader GUI v" + VERSION);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { saveConfig(); }
        });
        Container content = frame.getContentPane();
        content.setLayout(new BorderLayout(8, 8));
        ((JComponent) content).setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        // Top: install / launch panel
        JPanel topPanel = new JPanel(new GridBagLayout());
        topPanel.setBorder(BorderFactory.createTitledBorder("Installation & Launch"));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(3, 4, 3, 4);
        gbc.anchor = GridBagConstraints.WEST;

        gameDirField = new JTextField(initialGameDir, 42);
        modsDirField = new JTextField(initialModsDir, 42);
        installStatusLabel = new JLabel("Loader: ?");
        gameStatusLabel = new JLabel("Game: ?");

        gbc.gridx = 0; gbc.gridy = 0; topPanel.add(new JLabel("Game folder:"), gbc);
        gbc.gridx = 1; topPanel.add(gameDirField, gbc);
        gbc.gridx = 2; topPanel.add(browseButton(gameDirField, true), gbc);
        gbc.gridx = 0; gbc.gridy = 1; topPanel.add(new JLabel("Mods folder:"), gbc);
        gbc.gridx = 1; topPanel.add(modsDirField, gbc);
        gbc.gridx = 2; topPanel.add(browseButton(modsDirField, true), gbc);
        gbc.gridx = 0; gbc.gridy = 2; topPanel.add(installStatusLabel, gbc);
        gbc.gridx = 1; topPanel.add(gameStatusLabel, gbc);

        JPanel buttonRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        installButton = new JButton("Install Loader");
        installButton.addActionListener(e -> doInstall());
        uninstallButton = new JButton("Uninstall Loader");
        uninstallButton.addActionListener(e -> doUninstall());
        JButton launchButton = new JButton("Launch Game (modded)");
        launchButton.setFont(launchButton.getFont().deriveFont(Font.BOLD));
        launchButton.addActionListener(e -> doLaunchGame());
        JButton refreshButtonTop = new JButton("Refresh");
        refreshButtonTop.addActionListener(e -> refreshAll());
        buttonRow.add(installButton);
        buttonRow.add(uninstallButton);
        buttonRow.add(launchButton);
        buttonRow.add(refreshButtonTop);
        gbc.gridx = 0; gbc.gridy = 3; gbc.gridwidth = 3; topPanel.add(buttonRow, gbc);
        content.add(topPanel, BorderLayout.NORTH);

        // Center: mods table
        JPanel modsPanel = new JPanel(new BorderLayout(6, 6));
        modsPanel.setBorder(BorderFactory.createTitledBorder("Mods (untick to disable)"));
        modsModel = new DefaultTableModel(new String[]{"Enabled", "Name", "ID", "Version", "File"}, 0) {
            @Override public Class<?> getColumnClass(int column) {
                return column == 0 ? Boolean.class : String.class;
            }
            @Override public boolean isCellEditable(int row, int column) { return column == 0; }
        };
        modsTable = new JTable(modsModel);
        modsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        modsTable.getColumnModel().getColumn(0).setMaxWidth(70);
        modsTable.getTableHeader().setReorderingAllowed(false);
        modsModel.addTableModelListener(e -> {
            if (refreshingTable || e.getColumn() != 0 || e.getType() != javax.swing.event.TableModelEvent.UPDATE) return;
            int row = e.getFirstRow();
            if (row < 0 || row >= currentMods.size()) return;
            boolean enabled = Boolean.TRUE.equals(modsModel.getValueAt(row, 0));
            ModMeta mod = currentMods.get(row);
            try {
                setEnabled(mod.file(), enabled);
                setStatus((enabled ? "Enabled " : "Disabled ") + mod.name());
            } catch (IOException ex) {
                showError("Could not toggle " + mod.name() + ": " + ex.getMessage());
            }
            refreshMods();
        });
        modsPanel.add(new JScrollPane(modsTable), BorderLayout.CENTER);

        JPanel modsButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        JButton addMod = new JButton("Add Mod...");
        addMod.addActionListener(e -> doAddMod());
        JButton removeMod = new JButton("Remove Selected Mod");
        removeMod.addActionListener(e -> doRemoveMod());
        JButton openMods = new JButton("Open Mods Folder");
        openMods.addActionListener(e -> openFolder(modsDir()));
        JButton openGame = new JButton("Open Game Folder");
        openGame.addActionListener(e -> openFolder(gameDir()));
        modsButtons.add(addMod); modsButtons.add(removeMod); modsButtons.add(openMods); modsButtons.add(openGame);
        modsPanel.add(modsButtons, BorderLayout.SOUTH);

        // Bottom: log
        JPanel logPanel = new JPanel(new BorderLayout(6, 4));
        logPanel.setBorder(BorderFactory.createTitledBorder("Loader Log (mods\\genomeia-modloader.log)"));
        logArea = new JTextArea(9, 100);
        logArea.setEditable(false);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        logPanel.add(new JScrollPane(logArea), BorderLayout.CENTER);
        JPanel logButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        JButton refreshLog = new JButton("Refresh Log");
        refreshLog.addActionListener(e -> refreshLog());
        autoRefreshLog = new JCheckBox("Auto-refresh", true);
        logButtons.add(refreshLog); logButtons.add(autoRefreshLog);
        logPanel.add(logButtons, BorderLayout.SOUTH);

        // Log panel must live inside the center region: PAGE_END (south) is taken by the status bar.
        JPanel centerPanel = new JPanel(new BorderLayout(8, 8));
        centerPanel.add(modsPanel, BorderLayout.CENTER);
        centerPanel.add(logPanel, BorderLayout.SOUTH);
        content.add(centerPanel, BorderLayout.CENTER);

        statusBar = new JLabel("Ready.");
        content.add(statusBar, BorderLayout.PAGE_END);

        Timer timer = new Timer(2500, e -> { if (autoRefreshLog.isSelected()) refreshLog(); });
        timer.start();

        frame.pack();
        frame.setMinimumSize(new Dimension(880, 600));
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        refreshAll();
    }

    private JButton browseButton(JTextField target, boolean directoriesOnly) {
        JButton button = new JButton("Browse...");
        button.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setFileSelectionMode(directoriesOnly ? JFileChooser.DIRECTORIES_ONLY : JFileChooser.FILES_ONLY);
            Path current = Path.of(target.getText().trim());
            if (Files.exists(current)) chooser.setSelectedFile(current.toFile());
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                target.setText(chooser.getSelectedFile().toPath().toString());
                saveConfig();
                refreshAll();
            }
        });
        return button;
    }

    private void refreshAll() {
        saveConfig();
        refreshStatus();
        refreshMods();
        refreshLog();
    }

    private void refreshStatus() {
        Path game = gameDir();
        Path mods = modsDir();
        boolean gameOk = isGameDir(game);
        boolean installed = gameOk && isInstalled(game);
        boolean loaderInGame = Files.isRegularFile(game.resolve(LOADER_JAR_NAME));
        installStatusLabel.setText("Loader: " + (installed ? "Installed - Genomeia.exe launches modded"
                : loaderInGame ? "loader jar present but Genomeia.json not pointing at it"
                : "Not installed") + (gameOk ? "" : "  (game folder not found!)"));
        installButton.setEnabled(gameOk && !installed);
        uninstallButton.setEnabled(gameOk && (installed || loaderInGame));
        gameStatusLabel.setText("Game: " + (isGameRunning() ? "running" : "not running")
                + " | Mods folder: " + (Files.isDirectory(mods) ? "exists" : "missing"));
    }

    private boolean isGameRunning() {
        try {
            return ProcessHandle.allProcesses().anyMatch(p ->
                    p.info().commandLine().map(c -> c.contains("Genomeia.exe")).orElse(false));
        } catch (Exception e) {
            return false;
        }
    }

    private void refreshMods() {
        refreshingTable = true;
        try {
            currentMods = scanMods(modsDir());
        } catch (IOException e) {
            currentMods = List.of();
            setStatus("Could not read mods folder: " + e.getMessage());
        }
        modsModel.setRowCount(0);
        for (ModMeta mod : currentMods) {
            modsModel.addRow(new Object[]{mod.enabled(), mod.name(), mod.id(), mod.version(),
                    mod.file().getFileName().toString()});
        }
        refreshingTable = false;
    }

    private void refreshLog() {
        Path logFile = modsDir().resolve("genomeia-modloader.log");
        try {
            if (!Files.isRegularFile(logFile)) {
                logArea.setText("(no log yet - launch the game with the loader installed)");
                return;
            }
            List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - 300);
            logArea.setText(String.join("\n", lines.subList(from, lines.size())));
            logArea.setCaretPosition(logArea.getDocument().getLength());
        } catch (IOException e) {
            logArea.setText("(could not read log: " + e.getMessage() + ")");
        }
    }

    private void doInstall() {
        Path game = gameDir();
        if (!isGameDir(game)) { showError("Game folder not found:\n" + game); return; }
        Path loaderJar = ownJar();
        if (loaderJar == null) {
            Path inGame = game.resolve(LOADER_JAR_NAME);
            if (Files.isRegularFile(inGame)) loaderJar = inGame;
            else { showError("Could not find the loader jar (genomeia-modloader.jar).\nLaunch the GUI from the built jar."); return; }
        }
        Path examples = firstExisting(loaderJar.getParent().resolve("mods"), loaderJar.getParent().resolve("dist").resolve("mods"));
        try {
            installInto(game, loaderJar, examples);
            setStatus("Loader installed. Relaunch the game to load mods.");
        } catch (IOException e) {
            showError("Install failed: " + e.getMessage());
        }
        refreshAll();
    }

    private void doUninstall() {
        Path game = gameDir();
        int choice = JOptionPane.showConfirmDialog(null,
                "Uninstall the loader from:\n" + game + "\n\nThis restores the original Genomeia.json and removes genomeia-modloader.jar. Your mods folder is kept.",
                "Uninstall Loader", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) return;
        try {
            uninstallFrom(game, ownJar());
            setStatus("Loader uninstalled (mods kept).");
        } catch (IOException e) {
            showError("Uninstall failed: " + e.getMessage());
        }
        refreshAll();
    }

    private void doLaunchGame() {
        Path game = gameDir();
        Path mods = modsDir();
        try {
            Files.createDirectories(mods);
            if (isInstalled(game)) {
                Path exe = game.resolve("Genomeia.exe");
                if (!Files.isRegularFile(exe)) { showError("Genomeia.exe not found in:\n" + game); return; }
                new ProcessBuilder(exe.toString()).directory(game.toFile()).start();
                setStatus("Launched Genomeia.exe (modded).");
            } else {
                Path loaderJar = ownJar();
                if (loaderJar == null) loaderJar = game.resolve(LOADER_JAR_NAME);
                if (loaderJar == null || !Files.isRegularFile(loaderJar)) {
                    showError("Loader jar not found. Run the GUI from genomeia-modloader.jar, or install the loader first.");
                    return;
                }
                Path gameJar = findGameJar(game);
                if (gameJar == null) { showError("No Genomeia*.jar found in:\n" + game); return; }
                String javaExe = Path.of(System.getProperty("java.home"), "bin",
                        System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java").toString();
                Path launchLog = mods.resolve("launch-out.log");
                new ProcessBuilder(javaExe,
                        "-Dgenomeia.gameDir=" + game,
                        "-Dgenomeia.modsDir=" + mods,
                        "-cp", loaderJar + File.pathSeparator + gameJar,
                        LOADER_MAIN_CLASS)
                        .directory(game.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.appendTo(launchLog.toFile()))
                        .start();
                setStatus("Launched game through loader (portable). Output: " + launchLog.getFileName());
            }
        } catch (IOException e) {
            showError("Launch failed: " + e.getMessage());
        }
        refreshStatus();
    }

    private void doAddMod() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("Mod jars (*.jar)", "jar"));
        if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return;
        Path source = chooser.getSelectedFile().toPath();
        try {
            Files.createDirectories(modsDir());
            Path target = modsDir().resolve(source.getFileName().toString());
            if (Files.exists(target) && JOptionPane.showConfirmDialog(null,
                    "A mod file named " + target.getFileName() + " already exists. Replace it?",
                    "Mod exists", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            setStatus("Added mod: " + target.getFileName());
        } catch (IOException e) {
            showError("Could not add mod: " + e.getMessage());
        }
        refreshMods();
    }

    private void doRemoveMod() {
        int row = modsTable.getSelectedRow();
        if (row < 0 || row >= currentMods.size()) { showError("Select a mod row first."); return; }
        ModMeta mod = currentMods.get(row);
        int choice = JOptionPane.showConfirmDialog(null, "Remove mod file:\n" + mod.file() + "?",
                "Remove Mod", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (choice != JOptionPane.OK_OPTION) return;
        try {
            Files.deleteIfExists(mod.file());
            setStatus("Removed " + mod.file().getFileName());
        } catch (IOException e) {
            showError("Could not remove mod: " + e.getMessage());
        }
        refreshMods();
    }

    private void openFolder(Path dir) {
        try {
            Files.createDirectories(dir);
            Desktop.getDesktop().open(dir.toFile());
        } catch (Exception e) {
            showError("Could not open folder:\n" + dir);
        }
    }

    private void setStatus(String message) {
        statusBar.setText(message);
    }

    private void showError(String message) {
        JOptionPane.showMessageDialog(null, message, "Genomeia Mod Loader", JOptionPane.ERROR_MESSAGE);
        setStatus(message.replace("\n", " "));
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return "";
    }

    private static Path firstExisting(Path... candidates) {
        for (Path candidate : candidates) if (candidate != null && Files.isDirectory(candidate)) return candidate;
        return null;
    }
}
