package skadistats.clarity.processor.modifiers;

import skadistats.clarity.event.EventBase;
import skadistats.clarity.event.GenerateEvent;
import skadistats.clarity.event.UsagePointMarker;
import skadistats.clarity.event.UsagePointType;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Fires when a modifier becomes active, that is, when an ACTIVE entry is written to a slot that held no modifier
 * or a different one. When the slot held another modifier, {@link OnModifierRemoved} is raised for it first.
 *
 * <p>Handler signature: {@code void onX([Context ctx,] Modifier modifier)}.
 *
 * @see Listener handler signature
 * @see Event event interface
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(value = { ElementType.TYPE, ElementType.METHOD })
@UsagePointMarker(value = UsagePointType.EVENT_LISTENER)
@GenerateEvent
public @interface OnModifierAdded {

    /** Handler signature for {@link OnModifierAdded}; implemented by the runtime. */
    interface Listener {
        void invoke(Modifier modifier);
    }

    /** Event interface for {@link OnModifierAdded}; implemented by the runtime. */
    interface Event extends EventBase {
        void raise(Modifier modifier);
    }
}
