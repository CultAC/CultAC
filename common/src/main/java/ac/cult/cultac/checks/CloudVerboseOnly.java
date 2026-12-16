package ac.cult.cultac.checks;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A check on trial: its handlers run for every player, and a flag reaches only the cloud upload, with its verbose.
 * Remove the annotation to enable the check. A test of what the check does once enabled ends the trial of its own
 * instance with {@code Check#endTrial}.
 *
 * <p>A flag counts no violation, fires no flag event, and runs no punishment, alert or stored flag. {@code flag}
 * returns false, as it does for an exempt player, so nothing a caller does on a flag follows, and the check's
 * {@code shouldModifyPackets}, {@code mayModifyPackets}, {@code shouldSetback} and setback calls refuse. This holds
 * whatever punishments.yml, {@code skip-unheld-checks} and {@code experimental-checks} say; a player exempt from the
 * check, a disabled player and a network check switch still silence it.
 *
 * <p>The check must act on a player only through those gates: a packet it cancels or a setback it sends without
 * asking them still happens. A flag added to a prediction result is not covered, since it weighs on the movement
 * verdict before any gate here is asked.
 *
 * <p>The verbose is uploaded for every flag the upload has room for, so it must hold no text a player wrote.
 */
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface CloudVerboseOnly {}
