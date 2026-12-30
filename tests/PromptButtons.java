import ij.gui.WaitForUserDialog;
import ij.macro.Interpreter;
import java.awt.Button;
import java.awt.Component;
import java.awt.Container;
import java.awt.EventQueue;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

// Test-only jar in a private Fiji copy. Simulate user actions through the real AWT buttons.
public class PromptButtons {
    // A visually identical prompt that does not belong to the bridge worker.
    public static String unrelated() {
        WaitForUserDialog other = new WaitForUserDialog("Foreign", "Do not touch");
        Thread viewer = new Thread(other::show);
        viewer.setDaemon(true);
        viewer.start();
        Thread closer = new Thread(() -> {
            try {
                Thread.sleep(900);
                EventQueue.invokeAndWait(other::close);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        closer.setDaemon(true);
        closer.start();
        return "started";
    }

    // Bypass IJM Functions.waitForUser's own duplicate-call guard. Plugins
    // can instantiate a WaitForUserDialog directly on the helper macro thread.
    public static String nestedHelper() {
        WaitForUserDialog dialog = new WaitForUserDialog("Nested Java helper", "Should be canceled");
        dialog.show();
        return dialog.escPressed() ? "canceled" : "continued";
    }


    private static Button find(Container container, String label) {
        for (Component component : container.getComponents()) {
            if (component instanceof Button && label.equals(((Button) component).getLabel().trim())) {
                return (Button) component;
            }
            if (component instanceof Container) {
                Button button = find((Container) component, label);
                if (button != null) return button;
            }
        }
        return null;
    }

    public static String arm(String action) {
        Thread thread = new Thread(() -> {
            Path signal = Paths.get(System.getProperty("user.home"), action + ".click");
            try {
                for (int i = 0; i < 400 && !Files.exists(signal); i++) Thread.sleep(25);
                if (!Files.exists(signal)) return;
                EventQueue.invokeAndWait(() -> {
                    for (Window window : Window.getWindows()) {
                        if (!(window instanceof WaitForUserDialog) || !window.isShowing()) continue;
                        WaitForUserDialog dialog = (WaitForUserDialog) window;
                        if (!"Button test".equals(dialog.getTitle()) || !dialog.isEnabled()) continue;
                        Button button = find(dialog, action);
                        if (button != null) {
                            button.dispatchEvent(new ActionEvent(button, ActionEvent.ACTION_PERFORMED, action));
                        }
                    }
                });
                for (int i = 0; i < 80 && Interpreter.getInstance() != null; i++) Thread.sleep(25);
                if (Interpreter.getInstance() == null && !Interpreter.isBatchMode()) {
                    Files.createFile(signal.resolveSibling(action + ".clean"));
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        thread.setDaemon(true);
        thread.start();
        return action;
    }
}
