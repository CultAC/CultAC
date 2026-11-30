package ac.cult.cultac.checks;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Other logic reads this check's state or acts on its decisions, or the check cannot tell its state again from the
 * packets after a gap, so its handlers run while no punishment group holds it. Unheld, it still counts its flags toward
 * its own setbacks; nothing it flags reaches a flag consumer.
 */
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RunsUnheld {}
