package ac.cult.cultac.checks;

import ac.cult.cultac.utils.latency.UntrackedDisplays;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The check judges a rider's movement by where its vehicle seats it or by what that vehicle is. It takes no flag,
 * setback or packet from a player while {@link UntrackedDisplays#carrySelfUntracked()} holds.
 */
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ReadsRide {}
