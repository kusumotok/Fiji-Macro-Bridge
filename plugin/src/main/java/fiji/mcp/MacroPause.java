package fiji.mcp;

import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.WaitForUserDialog;
import ij.macro.Interpreter;
import org.json.JSONObject;

import java.awt.EventQueue;
import java.awt.event.ActionEvent;
import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.InvocationTargetException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** An individual waitForUser prompt, distinct even when the next prompt has identical text. */
final class MacroPause {
    final String id = UUID.randomUUID().toString();
    final WaitForUserDialog dialog;
    private final String title;
    private final String message;
    private final boolean batch;
    private final int imageId;
    private final String imageTitle;
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile String helperId;
    volatile boolean closed;

    MacroPause(WaitForUserDialog dialog, String message) {
        this.dialog = dialog;
        this.title = dialog.getTitle();
        this.message = message;
        batch = Interpreter.isBatchMode();
        ImagePlus image = batch ? null : WindowManager.getCurrentImage();
        imageId = image == null ? 0 : image.getID();
        imageTitle = image == null ? null : image.getTitle();
    }

    // IJ1 waits on the dialog object itself. A title, class, or global Interpreter
    // alone cannot distinguish this macro from a user's unrelated waiting macro.
    static boolean belongsTo(Thread worker, WaitForUserDialog dialog) {
        ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(worker.getId());
        if (info == null || info.getThreadState() != Thread.State.WAITING) {
            return false;
        }
        LockInfo lock = info.getLockInfo();
        return lock != null && lock.getClassName().equals(dialog.getClass().getName())
                && lock.getIdentityHashCode() == System.identityHashCode(dialog);
    }

    JSONObject describe() {
        JSONObject state = new JSONObject().put("state", "waiting_for_user").put("pause_id", id)
                .put("title", title).put("message", message).put("batch_mode", batch)
                .put("helper_job_id", helperId);
        if (imageTitle != null) {
            state.put("image_at_pause", new JSONObject().put("id", imageId).put("title", imageTitle));
        }
        return state;
    }

    private static void onUi(Runnable action) throws Exception {
        try {
            EventQueue.invokeAndWait(action);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            throw new IllegalStateException(cause.getMessage(), cause);
        }
    }

    private void reserve() {
        if (!busy.compareAndSet(false, true)) {
            throw new IllegalStateException("Pause is busy. Finish the current operation before continuing.");
        }
    }

    private void checkOpen() {
        if (closed || !dialog.isShowing() || !dialog.isEnabled()) {
            throw new IllegalStateException("Prompt is no longer available. Check wait_macro again.");
        }
    }

    void respond(boolean cancel) throws Exception {
        reserve();
        try {
            onUi(() -> {
                checkOpen();
                closed = true;
                // Let IJ set escPressed before notifying the waiting thread on Cancel.
                dialog.actionPerformed(new ActionEvent(dialog, ActionEvent.ACTION_PERFORMED,
                        cancel ? "Cancel" : "OK"));
            });
        } finally {
            busy.set(false);
        }
    }

    // Reserve the pause on the EDT, serialized with a human clicking OK or Cancel.
    // Keep the EDT free while the helper or image export runs on its own thread.
    void beginOperation(String helper) throws Exception {
        reserve();
        try {
            onUi(() -> {
                checkOpen();
                if (batch || Interpreter.isBatchMode()) {
                    throw new IllegalStateException("Batch-mode images are thread-local. Operation not executed.");
                }
                ImagePlus image = WindowManager.getCurrentImage();
                if ((image == null ? 0 : image.getID()) != imageId) {
                    throw new IllegalStateException("Active image changed. Restore the image at pause before retrying.");
                }
                dialog.setEnabled(false);
                helperId = helper;
            });
        } catch (Exception e) {
            busy.set(false);
            throw e;
        }
    }

    void endOperation() throws Exception {
        try {
            onUi(() -> {
                helperId = null;
                if (dialog.isShowing()) {
                    dialog.setEnabled(true);
                }
            });
        } finally {
            busy.set(false);
        }
    }
}
