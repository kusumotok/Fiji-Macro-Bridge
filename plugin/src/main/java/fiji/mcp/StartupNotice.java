package fiji.mcp;

import org.json.JSONObject;

import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.Timer;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.EventQueue;
import java.awt.Window;
import java.awt.event.WindowEvent;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only handle the optional update prompt during a launch_fiji startup check. */
final class StartupNotice {
    private static final String TITLE = "There are updates available";
    private static final String QUESTION = "Do you want to start the Updater now?";
    private static final String NOTE = "Fiji updates available. Startup prompt dismissed without updating.";
    private final long started = System.nanoTime();
    private final AtomicBoolean pending = new AtomicBoolean();
    private final Timer timer = new Timer(200, event -> scan());
    private volatile boolean enabled;
    private volatile boolean finished;

    private boolean duringStartup() {
        return !finished && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(10);
    }

    String check() throws Exception {
        if (duringStartup()) {
            // A readiness probe must not queue behind a busy EDT when there
            // is no updater prompt. Only dispatch to AWT for an actual candidate.
            enabled = true;
            timer.start();
            for (Window window : Window.getWindows()) {
                if (window instanceof JDialog && window.isShowing() && handle((JDialog) window)) break;
            }
        }
        return pending.getAndSet(false) ? NOTE : "";
    }

    void stop() {
        finished = true;
        timer.stop();
    }

    JSONObject annotate(JSONObject result) {
        if (!pending.getAndSet(false)) return result;
        // A notification belongs to the request, not the replayable job result.
        return new JSONObject(result, JSONObject.getNames(result)).put("note", NOTE);
    }

    private void scan() {
        if (!duringStartup()) {
            stop();
            return;
        }
        for (Window window : Window.getWindows()) {
            if (window instanceof JDialog && dismiss((JDialog) window)) return;
        }
    }

    // The prompt may appear between timer ticks, including during macro execution.
    boolean handle(Dialog dialog) throws Exception {
        if (!(dialog instanceof JDialog) || !TITLE.equals(dialog.getTitle())) return false;
        if (enabled && duringStartup()) {
            EventQueue.invokeAndWait(() -> dismiss((JDialog) dialog));
        }
        return !dialog.isShowing();
    }

    private boolean dismiss(JDialog dialog) {
        if (!duringStartup() || !dialog.isShowing() || !dialog.isModal()
                || !TITLE.equals(dialog.getTitle()) || !matches(dialog)) return false;
        // OK defaults to starting the Updater. Closing cancels the SciJava command
        // without selecting "Never" or changing the reminder schedule.
        dialog.dispatchEvent(new WindowEvent(dialog, WindowEvent.WINDOW_CLOSING));
        if (dialog.isShowing()) return false;
        pending.set(true);
        stop();
        return true;
    }

    private static boolean matches(Container root) {
        boolean question = false;
        boolean choices = false;
        ArrayDeque<Component> remaining = new ArrayDeque<>();
        remaining.add(root);
        while (!remaining.isEmpty()) {
            Component child = remaining.removeFirst();
            if (child instanceof JLabel && QUESTION.equals(((JLabel) child).getText())) question = true;
            if (child instanceof JComboBox) {
                JComboBox<?> box = (JComboBox<?>) child;
                if (choices) return false;
                choices = box.getItemCount() == 3 && "Yes, please".equals(box.getItemAt(0))
                        && "Never".equals(box.getItemAt(1)) && "Remind me later".equals(box.getItemAt(2));
                if (!choices) return false;
            }
            if (child instanceof Container) {
                Collections.addAll(remaining, ((Container) child).getComponents());
            }
        }
        return question && choices;
    }
}
