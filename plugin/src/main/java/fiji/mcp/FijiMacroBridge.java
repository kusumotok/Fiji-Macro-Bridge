package fiji.mcp;

import ij.IJ;
import ij.ImagePlus;
import ij.Macro;
import ij.WindowManager;
import ij.gui.MultiLineLabel;
import ij.gui.WaitForUserDialog;
import ij.macro.Interpreter;
import ij.measure.ResultsTable;
import ij.plugin.PlugIn;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.Socket;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.EventQueue;
import java.awt.Label;
import java.awt.TextComponent;
import java.awt.Window;
import java.awt.event.WindowEvent;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.text.JTextComponent;

public class FijiMacroBridge implements PlugIn {
    private static final int DEFAULT_PORT = 5048;
    private static final int CLIENT_SOCKET_TIMEOUT_MS = 30000;
    private static final int MAX_WAIT_MS = 50000;
    private static final int HISTORY_SIZE = 8;
    private static final ThreadPoolExecutor clients = new ThreadPoolExecutor(
            0, 16, 30, TimeUnit.SECONDS, new SynchronousQueue<Runnable>(), task -> {
                Thread thread = new Thread(task, "fiji-bridge-client");
                thread.setDaemon(true);
                return thread;
            });

    // Guard admission only. Never wait for ImageJ or a job while holding this lock.
    private static final Object admission = new Object();
    private static final LinkedHashMap<String, MacroJob> history = new LinkedHashMap<>();
    private static MacroJob latest;
    private static MacroJob helper;
    private static boolean reading;

    private static volatile ServerSocket serverSocket;
    private static volatile boolean running = false;
    private static volatile Thread serverThread;
    private static volatile StartupNotice startup;

    @Override
    public void run(String arg) {
        if (running) {
            stopServer();
            return;
        }

        int port = DEFAULT_PORT;
        String portArg = arg;
        // IJM run("Fiji Macro Bridge", "...") supplies macro options, not PlugIn.run's arg.
        if (portArg == null || portArg.trim().isEmpty()) {
            portArg = Macro.getOptions();
        }
        if (portArg == null || portArg.trim().isEmpty()) {
            portArg = System.getenv("FIJI_PORT");
        }
        if (portArg != null && !portArg.trim().isEmpty()) {
            try {
                port = Integer.parseInt(portArg.trim());
            } catch (NumberFormatException e) {
                IJ.log("Invalid port argument: '" + portArg + "', using default " + DEFAULT_PORT);
            }
        }
        startServer(port);
    }

    private void startServer(int port) {
        try {
            final ServerSocket listener = new ServerSocket(port, 50, java.net.InetAddress.getByName("127.0.0.1"));
            serverSocket = listener;
            startup = new StartupNotice();
            running = true;
            IJ.log("=== Fiji Macro Bridge ===");
            IJ.log("Started on port " + port);
            IJ.log("Waiting for connections...");

            serverThread = new Thread(() -> {
                while (!listener.isClosed()) {
                    try {
                        Socket clientSocket = listener.accept();
                        try {
                            clients.execute(() -> handleClient(clientSocket));
                        } catch (RejectedExecutionException overloaded) {
                            clientSocket.close();
                        }
                    } catch (IOException e) {
                        if (running) {
                            IJ.log("Connection error: " + e.getMessage());
                        }
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();
        } catch (IOException e) {
            IJ.error("Fiji Macro Bridge", "Failed to start server: " + e.getMessage());
        }
    }

    private void stopServer() {
        running = false;
        startup.stop();
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
            IJ.log("Fiji Macro Bridge stopped");
        } catch (IOException e) {
            IJ.log("Error stopping server: " + e.getMessage());
        }
    }

    private void handleClient(Socket clientSocket) {
        try (
                BufferedReader in = new BufferedReader(new InputStreamReader(clientSocket.getInputStream(), "UTF-8"));
                PrintWriter out = new PrintWriter(new OutputStreamWriter(clientSocket.getOutputStream(), "UTF-8"), true)
        ) {
            clientSocket.setSoTimeout(CLIENT_SOCKET_TIMEOUT_MS);
            String line = in.readLine();
            if (line != null) {
                JSONObject request = new JSONObject(line);
                JSONObject response = processCommand(request);
                out.println(response.toString());
            }
        } catch (Exception e) {
            IJ.log("Client error: " + e.getMessage());
        } finally {
            try {
                clientSocket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private JSONObject processCommand(JSONObject request) {
        JSONObject response = new JSONObject();
        try {
            String command = request.getString("command");
            JSONObject args = request.optJSONObject("args");
            if (args == null) {
                args = new JSONObject();
            }

            Object result = executeCommand(command, args);
            response.put("status", "success");
            response.put("result", result);
        } catch (Exception e) {
            response.put("status", "error");
            response.put("error", e.getMessage());

            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            response.put("stackTrace", sw.toString());
        }
        return response;
    }

    private Object executeCommand(String command, JSONObject args) throws Exception {
        if ("ping".equals(command)) {
            return "pong";
        }
        if ("startup_check".equals(command)) {
            return startup.check();
        }
        if ("run_macro".equals(command) || "wait_macro".equals(command) || "run_helper".equals(command)) {
            int waitMs = args.has("wait_ms") ? args.getBigDecimal("wait_ms").intValueExact() : MAX_WAIT_MS;
            if (waitMs < 0 || waitMs > MAX_WAIT_MS) {
                throw new IllegalArgumentException("wait_ms must be between 0 and " + MAX_WAIT_MS);
            }
            int from = args.has("log_from") ? args.getBigDecimal("log_from").intValueExact() : 0;
            if (from < 0) throw new IllegalArgumentException("log_from must be non-negative");
            MacroJob job = "wait_macro".equals(command) ? selectJob(args)
                    : startMacro(args, "run_helper".equals(command) || args.has("pause_id"));
            if (job == null) {
                return new JSONObject().put("state", "idle");
            }
            return startup.annotate(MacroLog.since(job.await(waitMs), from));
        }
        if (!"get_results".equals(command) && !"get_image_content".equals(command)) {
            throw new IllegalArgumentException("Unknown command: " + command);
        }
        MacroPause pause;
        synchronized (admission) {
            requireAvailable();
            pause = activePause();
            reading = true;
        }
        try {
            if (pause != null) {
                pause.beginOperation(null);
            }
            try {
                if ("get_results".equals(command)) return ResultsPage.read(args);
                ImagePlus selected = ImageView.select(args);
                if (pause != null && selected != WindowManager.getCurrentImage())
                    throw new IllegalArgumentException("Cannot read another image while macro is paused");
                return ImageView.render(selected, args);
            } finally {
                if (pause != null) {
                    pause.endOperation();
                }
            }
        } finally {
            synchronized (admission) {
                reading = false;
            }
        }
    }

    private MacroJob startMacro(JSONObject args, boolean asHelper) {
        String macro = args.getString("macro");
        synchronized (admission) {
            requireAvailable();
            MacroJob job;
            if (asHelper) {
                if (latest == null) {
                    throw new IllegalArgumentException("No paused macro");
                }
                MacroPause pause = latest.requirePause(args.getString("pause_id"));
                job = new MacroJob(latest.id, child -> {
                    pause.beginOperation(child.id);
                    try {
                        return runMacro(macro, child);
                    } finally {
                        pause.endOperation();
                    }
                });
                helper = job;
            } else {
                if (activePause() != null) {
                    throw new IllegalStateException("Macro paused. Request not executed. Check wait_macro for pause_id.");
                }
                job = new MacroJob(null, root -> runMacro(macro, root));
                latest = job;
                helper = null;
            }
            history.put(job.id, job);
            if (history.size() > HISTORY_SIZE) {
                // Keep the parent addressable even after many helpers at one pause.
                Iterator<String> keys = history.keySet().iterator();
                while (keys.hasNext()) {
                    if (!keys.next().equals(latest.id)) {
                        keys.remove();
                        break;
                    }
                }
            }
            job.start();
            return job;
        }
    }

    private MacroJob selectJob(JSONObject args) throws Exception {
        boolean resume = args.has("resume") && args.getBoolean("resume");
        boolean cancel = args.has("cancel") && args.getBoolean("cancel");
        if (resume && cancel) {
            throw new IllegalArgumentException("Choose either resume or cancel");
        }
        MacroJob job;
        MacroPause target = null;
        synchronized (admission) {
            job = args.has("job_id") ? history.get(args.getString("job_id")) : latest;
            if (job == null && (args.has("job_id") || resume || cancel || args.has("pause_id"))) {
                throw new IllegalArgumentException("Unknown or expired job_id");
            }
            if (resume || cancel) {
                requireAvailable();
                target = job.requirePause(args.getString("pause_id"));
            } else if (args.has("pause_id")) {
                job.requirePause(args.getString("pause_id"));
            }
        }
        if (target != null) {
            target.respond(cancel);
        }
        return job;
    }

    // Called under admission. A waiting parent is still active, but can lend
    // the UI to a single explicitly scoped helper or read operation.
    private MacroPause activePause() {
        if (latest == null || latest.done()) {
            return null;
        }
        MacroPause pause = latest.currentPause();
        if (pause == null) {
            throw new IllegalStateException("Request not executed. Macro running. Use wait_macro with job_id="
                    + latest.id);
        }
        return pause;
    }

    private void requireAvailable() {
        if (reading) {
            throw new IllegalStateException("Fiji read in progress. Request not executed. Retry later.");
        }
        if (helper != null && !helper.done()) {
            throw new IllegalStateException("Request not executed. Helper running. Use wait_macro with job_id="
                    + helper.id);
        }
    }



    private JSONObject runMacro(String macro, MacroJob job) throws Exception {
        // A dialog already on screen cannot have been created by this macro.
        // In particular, a user may be editing a selection while paused.
        for (Window window : Window.getWindows()) {
            if (window instanceof Dialog && window.isShowing() && ((Dialog) window).isModal()) {
                if (startup.handle((Dialog) window)) continue;
                throw new IllegalStateException("Fiji already has a modal dialog open. Macro not executed.");
            }
        }
        int[] idsBefore = WindowManager.getIDList();
        int[] imageIdsBefore = idsBefore != null ? idsBefore : new int[0];

        // Errors must not be ignored: with ignoreErrors the interpreter only records the
        // message and keeps executing. Instead it shows a "Macro Error" dialog, which the
        // monitor captures and dismisses, and then aborts with "Macro canceled".
        Interpreter previous = Interpreter.getInstance();
        boolean startedInBatch = Interpreter.isBatchMode();
        Interpreter interpreter = new Interpreter();
        MacroDialogMonitor monitor = new MacroDialogMonitor(interpreter, job);
        monitor.start();
        String macroResult = null;
        try {
            RuntimeException abort = null;
            try {
                macroResult = interpreter.run(macro, null);
            } catch (RuntimeException e) {
                abort = e;
            }
            String dialogMessage = monitor.stopAndGetMessage();

            if (dialogMessage != null) {
                throw new Exception(dialogMessage);
            }
            if (monitor.wasCanceled()) {
                return new JSONObject().put("state", "canceled");
            }
            if (interpreter.wasError() || interpreter.getErrorMessage() != null) {
                throw new Exception(formatInterpreterError(interpreter));
            }
            if (abort != null) {
                throw abort;
            }
            if ("[aborted]".equals(macroResult)) {
                throw new Exception("Macro aborted");
            }
        } finally {
            monitor.stop();
            restoreAfterAbort(interpreter, previous, startedInBatch);
        }

        if (macroResult == null) {
            macroResult = "";
        }

        int[] idsAfter = WindowManager.getIDList();
        int[] imageIdsAfter = idsAfter != null ? idsAfter : new int[0];

        Set<Integer> beforeSet = new HashSet<Integer>();
        for (int id : imageIdsBefore) {
            beforeSet.add(id);
        }

        JSONArray newImages = new JSONArray();
        for (int id : imageIdsAfter) {
            if (beforeSet.contains(id)) {
                continue;
            }
            ImagePlus image = WindowManager.getImage(id);
            if (image == null) {
                continue;
            }
            JSONObject entry = new JSONObject();
            entry.put("id", id);
            entry.put("title", image.getTitle());
            newImages.put(entry);
        }

        JSONObject response = new JSONObject();
        response.put("result", macroResult);
        ImagePlus active = WindowManager.getCurrentImage();
        if (active != null) {
            response.put("active", new JSONObject().put("id", active.getID()).put("title", active.getTitle()));
        }
        response.put("new_images_opened", newImages);
        response.put("results_table_rows", getResultsTableRowCount());
        return response;
    }

    // Interpreter.run(String, String) restores the previous interpreter only
    // on normal return. IJ1 Cancel throws, and a helper error can clear it.
    private void restoreAfterAbort(Interpreter interpreter, Interpreter previous, boolean startedInBatch)
            throws Exception {
        Interpreter current = Interpreter.getInstance();
        if (current != null && current != interpreter) {
            return;
        }
        if (current != previous) {
            Method setInstance = Interpreter.class.getDeclaredMethod("setInstance", Interpreter.class);
            setInstance.setAccessible(true);
            setInstance.invoke(null, previous);
        }
        if (!startedInBatch && Interpreter.isBatchMode()) {
            Method setBatchMode = Interpreter.class.getDeclaredMethod("setBatchMode", boolean.class);
            setBatchMode.setAccessible(true);
            setBatchMode.invoke(null, false);
            WindowManager.setTempCurrentImage(null);
        }
    }

    private int getResultsTableRowCount() {
        ResultsTable rt = ResultsTable.getResultsTable();
        return rt != null ? rt.size() : 0;
    }

    private String formatInterpreterError(Interpreter interpreter) {
        String message = interpreter.getErrorMessage();
        int lineNumber = interpreter.getLineNumber();
        if (message == null || message.trim().isEmpty()) {
            message = "Macro execution failed";
        }
        if (lineNumber > 0) {
            return message + " (line " + lineNumber + ")";
        }
        return message;
    }

    private static class MacroDialogMonitor {
        private static final long POLL_INTERVAL_MS = 100L;

        private final AtomicBoolean running = new AtomicBoolean(false);
        private final AtomicReference<String> message = new AtomicReference<String>(null);
        private final Interpreter interpreter;
        private final MacroJob job;
        private final Thread worker = Thread.currentThread();
        private volatile WaitForUserDialog prompt;
        private Thread thread;

        MacroDialogMonitor(Interpreter interpreter, MacroJob job) {
            this.interpreter = interpreter;
            this.job = job;
        }

        boolean wasCanceled() {
            return prompt != null && prompt.escPressed();
        }

        void start() {
            running.set(true);
            thread = new Thread(() -> {
                // Keep scanning after the first dialog: a dismissed dialog can be followed by
                // another one, and any of them left open would block the macro thread.
                while (running.get()) {
                    try {
                        scanAndDismissDialogs();
                        Thread.sleep(POLL_INTERVAL_MS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        return;
                    } catch (Exception ignored) {
                    }
                }
            }, "fiji-macro-dialog-monitor");
            thread.setDaemon(true);
            thread.start();
        }

        void stop() {
            running.set(false);
            if (thread != null) {
                thread.interrupt();
            }
        }

        String stopAndGetMessage() throws InterruptedException {
            stop();
            if (thread != null) {
                thread.join(500);
            }
            return message.get();
        }

        private void scanAndDismissDialogs() throws Exception {
            // While the parent is paused, modal windows belong to the user
            // or a helper. The parent's monitor must leave them alone.
            if (prompt != null && prompt.isShowing()) {
                return;
            }
            final Window[] windows = Window.getWindows();
            for (final Window window : windows) {
                if (!(window instanceof Dialog) || !window.isShowing()) {
                    continue;
                }

                final Dialog dialog = (Dialog) window;
                if (dialog instanceof WaitForUserDialog) {
                    WaitForUserDialog candidate = (WaitForUserDialog) dialog;
                    if (MacroPause.belongsTo(worker, candidate)) {
                        if (job.parentId != null) {
                            // A Java plugin can open this dialog without going
                            // through IJM's duplicate waitForUser guard. Never
                            // publish a second pause or abort the parent's dialog.
                            EventQueue.invokeAndWait(() -> {
                                if (!candidate.isShowing() || !MacroPause.belongsTo(worker, candidate)) return;
                                message.compareAndSet(null, "Nested helper waitForUser is not supported: "
                                        + candidate.getTitle());
                                stopInterpreter();
                                candidate.actionPerformed(new java.awt.event.ActionEvent(candidate,
                                        java.awt.event.ActionEvent.ACTION_PERFORMED, "Cancel"));
                            });
                            return;
                        }
                        prompt = candidate;
                        job.announce(new MacroPause(candidate, promptText(candidate)));
                        return;
                    }
                    continue;
                }
                if (!isBlockingDialog(dialog)) {
                    continue;
                }
                if (startup.handle(dialog)) continue;

                message.compareAndSet(null, collectDialogText(dialog));
                // Flag the macro as done before the dialog returns, so it cannot run the next
                // statement with the dialog's defaults.
                stopInterpreter();
                dismiss(dialog);
                // abortMacro() closes IJ's global waitForUserDialog, which
                // belongs to the parent if a helper hits a modal error.
                if (job.parentId == null) {
                    interpreter.abortMacro();
                }
                return;
            }
        }

        // Interpreter.shutdown() only sets the done flags; abortMacro() would first wait up to
        // 2s for the macro, which is still blocked by the open dialog.
        private void stopInterpreter() {
            try {
                Method shutdown = Interpreter.class.getDeclaredMethod("shutdown");
                shutdown.setAccessible(true);
                shutdown.invoke(interpreter);
            } catch (Exception ignored) {
            }
        }

        // Closing the window is treated as Cancel by ImageJ dialogs (GenericDialog,
        // YesNoCancelDialog), which aborts the macro the native way; dispose if it stays open.
        private void dismiss(final Dialog dialog) throws Exception {
            EventQueue.invokeAndWait(new Runnable() {
                @Override
                public void run() {
                    dialog.dispatchEvent(new WindowEvent(dialog, WindowEvent.WINDOW_CLOSING));
                }
            });
            Thread.sleep(POLL_INTERVAL_MS);
            if (dialog.isShowing()) {
                EventQueue.invokeAndWait(new Runnable() {
                    @Override
                    public void run() {
                        dialog.dispose();
                    }
                });
            }
        }

        // Untitled dialogs count too: getBoolean/getString use the macro name as title,
        // which is empty for macros sent through the bridge.
        private boolean isBlockingDialog(Dialog dialog) {
            return dialog.isModal();
        }

        private String collectDialogText(Dialog dialog) {
            Set<String> lines = new LinkedHashSet<String>();
            addLine(lines, dialog.getTitle());
            collectComponentText(dialog, lines);
            lines.remove("OK");
            lines.remove("Show \"Debug\" Window");
            lines.remove("Cancel");
            lines.remove("Yes");
            lines.remove("No");
            if (lines.isEmpty()) {
                return "Modal dialog interrupted macro execution";
            }
            return joinLines(lines);
        }

        private String promptText(WaitForUserDialog dialog) {
            // Prompt content is user data. Preserve repeated lines and button-like text.
            for (Component child : dialog.getComponents()) {
                if (child instanceof MultiLineLabel) {
                    return String.join("\n", labelLines((MultiLineLabel) child));
                }
            }
            Set<String> lines = new LinkedHashSet<>();
            collectComponentText(dialog, lines);
            return joinLines(lines);
        }

        private void collectComponentText(Component component, Set<String> lines) {
            if (component instanceof Label) {
                addLine(lines, ((Label) component).getText());
            } else if (component instanceof TextComponent) {
                addLine(lines, ((TextComponent) component).getText());
            } else if (component instanceof JLabel) {
                addLine(lines, ((JLabel) component).getText());
            } else if (component instanceof JTextComponent) {
                addLine(lines, ((JTextComponent) component).getText());
            } else if (component instanceof AbstractButton) {
                addLine(lines, ((AbstractButton) component).getText());
            } else if (component instanceof MultiLineLabel) {
                for (String line : labelLines((MultiLineLabel) component)) {
                    addLine(lines, line);
                }
            }

            if (component instanceof Container) {
                Component[] children = ((Container) component).getComponents();
                for (Component child : children) {
                    collectComponentText(child, lines);
                }
            }
        }

        // ImageJ dialogs (GenericDialog.addMessage, MessageDialog) draw their body text with
        // MultiLineLabel, a Canvas that exposes no getter for its text.
        private String[] labelLines(MultiLineLabel label) {
            try {
                Field field = MultiLineLabel.class.getDeclaredField("lines");
                field.setAccessible(true);
                Object value = field.get(label);
                if (value instanceof String[]) {
                    return (String[]) value;
                }
            } catch (Exception ignored) {
            }
            return new String[0];
        }

        private void addLine(Set<String> lines, String text) {
            if (text == null) {
                return;
            }
            String normalized = text.replace('\r', '\n').trim();
            if (normalized.isEmpty()) {
                return;
            }
            for (String line : normalized.split("\n+")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    lines.add(trimmed);
                }
            }
        }

        private String joinLines(Set<String> lines) {
            StringBuilder builder = new StringBuilder();
            for (String line : lines) {
                if (builder.length() > 0) {
                    builder.append('\n');
                }
                builder.append(line);
            }
            return builder.toString();
        }
    }

}
