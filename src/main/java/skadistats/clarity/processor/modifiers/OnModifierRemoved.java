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
 * Fires when a modifier stops being active: its slot received a REMOVED entry, another modifier, no data, or
 * the table was truncated. The modifier is the last known ACTIVE state.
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
public @interface OnModifierRemoved {

    /** Handler signature for {@link OnModifierRemoved}; implemented by the runtime. */
    interface Listener {
        void invoke(Modifier modifier);
    }

    /** Event interface for {@link OnModifierRemoved}; implemented by the runtime. */
    interface Event extends EventBase {
        void raise(Modifier modifier);
    }
}
