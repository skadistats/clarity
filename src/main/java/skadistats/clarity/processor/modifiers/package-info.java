/**
 * Modifiers (buffs and debuffs) of Dota 2 and Deadlock.
 *
 * <p>{@link skadistats.clarity.processor.modifiers.Modifiers} keeps the active modifiers, built from the
 * {@code "ActiveModifiers"} string table. {@link skadistats.clarity.processor.modifiers.OnModifierAdded},
 * {@link skadistats.clarity.processor.modifiers.OnModifierChanged},
 * {@link skadistats.clarity.processor.modifiers.OnModifierRenewed} and
 * {@link skadistats.clarity.processor.modifiers.OnModifierRemoved} report their lifecycle;
 * {@link skadistats.clarity.processor.modifiers.Modifier} describes one modifier.
 */
package skadistats.clarity.processor.modifiers;
