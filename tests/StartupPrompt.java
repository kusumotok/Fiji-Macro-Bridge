import net.imagej.legacy.IJ1Helper;
import org.scijava.command.CommandModule;
import org.scijava.command.CommandService;
import javax.swing.JDialog;
import javax.swing.JLabel;
import java.awt.EventQueue;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Trigger Fiji's actual UI command without checking update sites or applying updates. */
public class StartupPrompt {
    private static final String TITLE = "There are updates available";
    private static final Path HOME = Paths.get(System.getProperty("user.home"));

    private static void waitFor(String signal) throws Exception {
        for (int i = 0; i < 500; i++) {
            if (Files.exists(HOME.resolve(signal))) return;
            Thread.sleep(20);
        }
        throw new IllegalStateException("Missing signal " + signal);
    }

    public static String arm(String mode) {
        Thread test = new Thread(() -> {
            try {
                if ("late".equals(mode)) {
                    JDialog other = new JDialog((java.awt.Frame) null, TITLE, true);
                    other.add(new JLabel("Unrelated question"));
                    other.pack();
                    EventQueue.invokeLater(() -> other.setVisible(true));
                    while (!other.isShowing()) Thread.sleep(20);
                    Files.createFile(HOME.resolve("other"));
                    waitFor("release-other");
                    if (!other.isShowing()) throw new IllegalStateException("Wrong dialog dismissed");
                    EventQueue.invokeAndWait(other::dispose);
                    Files.createFile(HOME.resolve("ready"));
                    waitFor("trigger");
                } else {
                    Thread.sleep(500);
                }
                CommandService service = IJ1Helper.getLegacyContext().service(CommandService.class);
                Future<CommandModule> result = service.run("net.imagej.updater.PromptUserToUpdate", true);
                if ("early".equals(mode)) {
                    for (int i = 0; i < 200 && !Files.exists(HOME.resolve("prompt")); i++) {
                        for (Window w : Window.getWindows()) {
                            if (w.isShowing() && w instanceof JDialog && TITLE.equals(((JDialog) w).getTitle())) {
                                Files.createFile(HOME.resolve("prompt"));
                                break;
                            }
                        }
                        Thread.sleep(20);
                    }
                }
                if (!result.get(12, TimeUnit.SECONDS).isCanceled()) throw new IllegalStateException("Not canceled");
                Files.createFile(HOME.resolve("canceled"));
            } catch (Exception error) {
                try {
                    Files.write(HOME.resolve("error"), error.toString().getBytes("UTF-8"));
                } catch (Exception io) {
                    throw new RuntimeException(io);
                }
            }
        });
        test.setDaemon(true);
        test.start();
        return "armed";
    }
}
