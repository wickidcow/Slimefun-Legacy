package city.norain.slimefun4.utils;

import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.logging.Level;

public class SlimefunRejectedExecutionHandler implements RejectedExecutionHandler {
    @Override
    public void rejectedExecution(Runnable r, ThreadPoolExecutor executor) {
        var name = executor instanceof SlimefunPoolExecutor
                ? ((SlimefunPoolExecutor) executor).getName()
                : executor.getClass().getSimpleName();

        // A stopped executor must not create work outside its shutdown boundary.
        if (executor.isShutdown()) {
            throw new RejectedExecutionException("Cannot submit work after " + name + " has shut down");
        }

        try {
            var plugin = Slimefun.instance();
            if (plugin == null) {
                throw new RejectedExecutionException("Fallback service is unavailable for " + name);
            }
            var fallback = Slimefun.getThreadService();
            plugin.getLogger()
                    .log(Level.WARNING, "A task was rejected from " + name + ", attempting fallback execution.");
            if (fallback == null || !fallback.tryNewThread(plugin, "Fallback-Service", r)) {
                throw new RejectedExecutionException("Fallback service refused work rejected from " + name);
            }
        } catch (RejectedExecutionException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            // Resolve/log before submission so a disappearing plugin cannot leave the original caller with a false
            // acceptance. There is no potentially throwing action after successful fallback admission.
            throw new RejectedExecutionException("Cannot admit fallback work rejected from " + name, failure);
        }
    }
}
