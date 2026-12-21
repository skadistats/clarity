package skadistats.clarity.processor.stringtables;

import skadistats.clarity.event.EventBase;
import skadistats.clarity.event.GenerateEvent;
import skadistats.clarity.event.UsagePointMarker;
import skadistats.clarity.event.UsagePointType;
import skadistats.clarity.model.StringTable;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Fires when a string table has fewer entries than before, which only happens when a seek sets it back to an
 * earlier state: the entries at indices {@code entryCount} and above no longer exist. Raised once per affected
 * table, before {@link OnStringTableEntry} is raised for the remaining entries. A table that does not exist any
 * more after the seek is reported with an {@code entryCount} of 0.
 *
 * <p>Handler signature: {@code void onX([Context ctx,] StringTable table, int entryCount)}.
 *
 * <p>{@code value()}: name of the string table (exact match), or {@code "*"} for all tables. Required. Only tables
 * that are requested this way (or by {@code @UsesStringTable} or {@link OnStringTableEntry}) are tracked.
 *
 * @see Listener handler signature
 * @see Filter optional filter for handlers
 * @see Event event interface
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(value = { ElementType.TYPE, ElementType.METHOD })
@UsagePointMarker(value = UsagePointType.EVENT_LISTENER)
@GenerateEvent
public @interface OnStringTableTruncated {
    /** Name of the string table, or {@code "*"} for all tables. */
    String value();

    /** Handler signature for {@link OnStringTableTruncated}; implemented by the runtime. */
    interface Listener {
        void invoke(StringTable table, int entryCount);
    }

    /** Optional filter for {@link OnStringTableTruncated} handlers. */
    interface Filter {
        boolean test(StringTable table, int entryCount);
    }

    /** Event interface for {@link OnStringTableTruncated}; implemented by the runtime. */
    interface Event extends EventBase {
        void raise(StringTable table, int entryCount);
    }
}
