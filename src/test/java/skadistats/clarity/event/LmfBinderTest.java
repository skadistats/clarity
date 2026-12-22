package skadistats.clarity.event;

import org.testng.annotations.Test;

import java.lang.reflect.Method;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotSame;
import static org.testng.Assert.assertSame;

public class LmfBinderTest {

    @FunctionalInterface
    public interface SampleListener {
        String handle(int value);
    }

    static class Target {
        final String prefix;

        Target(String prefix) {
            this.prefix = prefix;
        }

        String onEvent(int value) {
            return prefix + ":" + value;
        }

        String otherEvent(int value) {
            return prefix + "!" + value;
        }
    }

    private static SampleListener bind(Object target, String handler) throws Throwable {
        Method samMethod = SampleListener.class.getMethod("handle", int.class);
        Method handlerMethod = target.getClass().getDeclaredMethod(handler, int.class);
        return (SampleListener) LmfBinder.bind(
                target.getClass(), handlerMethod, SampleListener.class, samMethod, new Object[] { target });
    }

    @Test
    public void reusesGeneratedLambdaClassAcrossBinds() throws Throwable {
        var first = bind(new Target("a"), "onEvent");
        var second = bind(new Target("b"), "onEvent");

        assertSame(first.getClass(), second.getClass(), "repeated binds should reuse the generated lambda class");
        assertEquals(first.handle(1), "a:1");
        assertEquals(second.handle(2), "b:2");
    }

    @Test
    public void separatesDifferentTargetMethods() throws Throwable {
        var target = new Target("x");
        var first = bind(target, "onEvent");
        var second = bind(target, "otherEvent");

        assertNotSame(first.getClass(), second.getClass());
        assertEquals(first.handle(7), "x:7");
        assertEquals(second.handle(7), "x!7");
    }

}
