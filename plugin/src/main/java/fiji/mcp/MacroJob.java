package fiji.mcp;

import org.json.JSONObject;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** One execution. Waiting clients never own the macro thread or consume its result. */
final class MacroJob {
    interface Body {
        JSONObject run(MacroJob job) throws Exception;
    }

    final String id = UUID.randomUUID().toString();
    final String parentId;
    private final long started = System.nanoTime();
    private final FutureTask<JSONObject> task;
    private volatile MacroPause pause;
    private volatile MacroLog log;

    MacroJob(String parentId, Body body) {
        this.parentId = parentId;
        task = new FutureTask<JSONObject>(() -> {
            try {
                log = new MacroLog();
                JSONObject result = log.snapshot(body.run(this));
                if (!result.has("state")) {
                    result.put("state", "done");
                }
                return identify(result);
            } finally {
                pause = null; // Do not retain a disposed dialog in the history.
                log = null;
            }
        }) {
            @Override
            protected void done() {
                synchronized (MacroJob.this) {
                    MacroJob.this.notifyAll();
                }
            }
        };
    }

    void start() {
        // IJ.error()/Macro.abort() recognize ImageJ macro threads by this suffix.
        Thread worker = new Thread(task, "fiji-macro-bridge-Macro$");
        worker.setDaemon(true);
        worker.start();
    }

    boolean done() {
        return task.isDone();
    }

    private JSONObject identify(JSONObject result) {
        return result.put("job_id", id).put("parent_job_id", parentId);
    }

    synchronized void announce(MacroPause next) {
        if (!done() && next.dialog.isShowing()) {
            pause = next;
            notifyAll();
        }
    }

    MacroPause currentPause() {
        MacroPause p = pause;
        return p != null && !p.closed && p.dialog.isShowing() ? p : null;
    }

    MacroPause requirePause(String pauseId) {
        MacroPause p = currentPause();
        if (p == null || !p.id.equals(pauseId)) {
            throw new IllegalArgumentException("Unknown or expired pause_id. Check wait_macro again.");
        }
        return p;
    }

    JSONObject await(int waitMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs);
        JSONObject pending = null;
        synchronized (this) {
            while (!done()) {
                MacroPause p = currentPause();
                long remaining = deadline - System.nanoTime();
                if (p != null || remaining <= 0) {
                    JSONObject state = p == null ? new JSONObject().put("state", "running") : p.describe();
                    pending = identify(state.put("elapsed_s", TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)));
                    break;
                }
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
        }
        MacroLog current = log;
        if (pending != null && !done()) {
            if (current != null) current.snapshot(pending);
            // A new macro may have started while the shared log was read.
            if (!done()) return pending;
        }
        try {
            return task.get();
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            throw new Exception("Macro " + id + " failed: " + cause.getMessage(), cause);
        }
    }
}
