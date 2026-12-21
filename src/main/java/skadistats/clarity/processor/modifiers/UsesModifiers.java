package skadistats.clarity.processor.modifiers;

import skadistats.clarity.event.UsagePointMarker;
import skadistats.clarity.event.UsagePointType;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares that the annotated processor class or method needs {@link Modifiers}, which tracks the
 * {@code "ActiveModifiers"} string table. Available on Dota 2 (both engines) and Deadlock; on other engines
 * setup fails because no provider exists.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(value = { ElementType.TYPE, ElementType.METHOD })
@UsagePointMarker(value = UsagePointType.FEATURE)
public @interface UsesModifiers {
}
