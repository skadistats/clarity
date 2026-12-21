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
 * Fires when the slot of an active modifier is rewritten with an ACTIVE entry of the same serial number in which
 * a field other than the renewal time differs. A pure renewal raises {@link OnModifierRenewed}, an identical rewrite raises no event.
 *
 * <p>Handler signature: {@code void onX([Context ctx,] Modifier previous, Modifier current)}.
 *
 * @see Listener handler signature
 * @see Event event interface
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(value = { ElementType.TYPE, ElementType.METHOD })
@UsagePointMarker(value = UsagePointType.EVENT_LISTENER)
@GenerateEvent
public @interface OnModifierChanged {

    /** Handler signature for {@link OnModifierChanged}; implemented by the runtime. */
    interface Listener {
        void invoke(Modifier previous, Modifier current);
    }

    /** Event interface for {@link OnModifierChanged}; implemented by the runtime. */
    interface Event extends EventBase {
        void raise(Modifier previous, Modifier current);
    }
}
