package skadistats.clarity.event;

import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Creates instances of an annotation's {@code Listener} interface from a handler method
 * using {@link LambdaMetafactory}.
 * <p>
 * {@link LambdaMetafactory} defines a new class on every call, which lives as long as the class
 * loader of the processor. The factories are therefore cached: a handler gets one class per
 * listener interface, no matter how many runs it is bound to.
 * <p>
 * Used by {@link AbstractInvocationPoint#bind(Context)}.
 *
 * @see AbstractInvocationPoint
 * @see EventListener
 */
public class LmfBinder {

    private record FactoryKey(Class<?> processorClass, Method handler, Method samMethod) {}

    private static final Map<FactoryKey, MethodHandle> FACTORIES = new ConcurrentHashMap<>();

    /**
     * Creates an instance of {@code samClass} that captures the given arguments
     * (processor instance, optional Context) and delegates to the handler method.
     *
     * @param processorClass the class of the processor
     * @param handler        the handler method of the processor
     * @param samClass       the interface to implement (e.g. {@code OnEntityUpdated.Listener})
     * @param samMethod      its single abstract method
     * @param capturedArgs   the arguments to capture (processor instance, optional Context)
     * @return an instance of samClass whose method delegates to the handler
     */
    public static Object bind(Class<?> processorClass, Method handler, Class<?> samClass, Method samMethod,
                              Object[] capturedArgs) throws Throwable {
        var key = new FactoryKey(processorClass, handler, samMethod);
        var factory = FACTORIES.get(key);
        if (factory == null) {
            factory = createFactory(processorClass, handler, samClass, samMethod, capturedArgs.length);
            FACTORIES.put(key, factory);
        }
        return factory.invokeWithArguments(capturedArgs);
    }

    private static MethodHandle createFactory(Class<?> processorClass, Method handler, Class<?> samClass,
                                              Method samMethod, int capturedCount) throws Throwable {
        var lookup = MethodHandles.privateLookupIn(processorClass, MethodHandles.lookup());
        var directHandle = lookup.unreflect(handler);
        var handleType = directHandle.type();

        // instantiatedMethodType = the implementation's non-captured parameter types.
        // When the user method has more specific types than the SAM (e.g. a specific
        // message class vs GeneratedMessage), LMF generates the necessary downcast.
        var instantiatedMethodType = handleType.dropParameterTypes(0, capturedCount);

        return LambdaMetafactory.metafactory(
                lookup,
                samMethod.getName(),
                handleType.dropParameterTypes(capturedCount, handleType.parameterCount()).changeReturnType(samClass),
                MethodType.methodType(samMethod.getReturnType(), samMethod.getParameterTypes()),
                directHandle,
                instantiatedMethodType
        ).getTarget();
    }

}
