package consulo.msbuild.daemon.impl.step;

import consulo.util.lang.function.ThrowingConsumer;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.function.Predicate;

/**
 * @author VISTALL
 * @since 2023-04-24
 */
public class DaemonStepQueue {
    private Queue<DaemonStep> mySteps = new ArrayDeque<>();

    public void join(DaemonStep step) {
        mySteps.add(step);
    }

    public <E extends Exception> void eat(@Nonnull ThrowingConsumer<DaemonStep, E> consumer) throws E {
        while (!mySteps.isEmpty()) {
            DaemonStep step = mySteps.remove();

            consumer.acceptWithException(step);
        }
    }

    @Nullable
    public DaemonStep find(Predicate<DaemonStep> predicate) {
        for (DaemonStep step : mySteps) {
            if (predicate.test(step)) {
                return step;
            }
        }

        return null;
    }
}
