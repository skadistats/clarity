package skadistats.clarity.event;

import org.testng.annotations.Test;

import java.lang.invoke.MethodHandles;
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

    @Test
    public void reusesGeneratedLambdaClassAcrossBinds() throws Throwable {
        Method samMethod = SampleListener.class.getMethod("handle", int.class);
        Method targetMethod = Target.class.getDeclaredMethod("onEvent", int.class);
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(Target.class, MethodHandles.lookup());
        var directHandle = lookup.unreflect(targetMethod);

        Target firstTarget = new Target("a");
        Target secondTarget = new Target("b");

        SampleListener first = (SampleListener) LmfBinder.bind(
                lookup, SampleListener.class, samMethod, directHandle, new Object[] { firstTarget });
        SampleListener second = (SampleListener) LmfBinder.bind(
                lookup, SampleListener.class, samMethod, directHandle, new Object[] { secondTarget });

        assertSame(first.getClass(), second.getClass(), "repeated binds should reuse the generated lambda class");
        assertEquals(first.handle(1), "a:1");
        assertEquals(second.handle(2), "b:2");
    }

    @Test
    public void separatesDifferentTargetMethods() throws Throwable {
        Method samMethod = SampleListener.class.getMethod("handle", int.class);
        Method firstMethod = Target.class.getDeclaredMethod("onEvent", int.class);
        Method secondMethod = Target.class.getDeclaredMethod("otherEvent", int.class);
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(Target.class, MethodHandles.lookup());

        Target target = new Target("x");
        SampleListener first = (SampleListener) LmfBinder.bind(
                lookup, SampleListener.class, samMethod, lookup.unreflect(firstMethod), new Object[] { target });
        SampleListener second = (SampleListener) LmfBinder.bind(
                lookup, SampleListener.class, samMethod, lookup.unreflect(secondMethod), new Object[] { target });

        assertNotSame(first.getClass(), second.getClass());
        assertEquals(first.handle(7), "x:7");
        assertEquals(second.handle(7), "x!7");
    }

}
