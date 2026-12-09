package rikka.shizuku.server.util;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import kirizuku.log.Log;
import kirizuku.log.ServerEvent;
import kirizuku.log.ServerWhat;

/** Hidden methods whose signatures differ across releases: every known shape is tried in turn. */
final class ShapedCalls {

    private ShapedCalls() {}

    /** On the public interface: ART refuses to invoke a method found on the package-private binder proxy. */
    static List<Method> overloads(Class<?> owner, String name) {
        List<Method> found = new ArrayList<>();
        for (Method method : owner.getMethods()) {
            if (name.equals(method.getName())) found.add(method);
        }
        return found;
    }

    /** [ran] apart from [result]: a call that ran and returned null is an answer. */
    static final class Invocation {
        boolean ran;
        Object result;
    }

    /**
     * Runs the first of [candidates] that fits. Only IllegalArgumentException (a shape mismatch) moves on: an
     * InvocationTargetException is the platform refusing a call it understood.
     */
    static Invocation invokeFirst(Method method, Object target, Object[]... candidates) {
        Invocation outcome = new Invocation();

        for (Object[] args : candidates) {
            if (method.getParameterTypes().length != args.length) continue;

            try {
                outcome.result = method.invoke(target, args);
                outcome.ran = true;
                return outcome;
            } catch (IllegalArgumentException ex) {
                // A shape this method does not take: the next candidate is for it.
            } catch (InvocationTargetException ex) {
                Throwable cause = ex.getCause();
                Log.event(ServerEvent.of(ServerWhat.PLATFORM_CALL_REFUSED).withError(cause != null ? cause : ex));
                return outcome;
            } catch (Throwable tr) {
                Log.event(ServerEvent.of(ServerWhat.PLATFORM_CALL_FAILED).withError(tr));
                return outcome;
            }
        }

        return outcome;
    }
}
