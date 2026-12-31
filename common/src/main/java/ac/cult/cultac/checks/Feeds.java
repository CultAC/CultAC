package ac.cult.cultac.checks;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * This check hands some of what its handlers read to the {@link #value() checks} named here, which have no handlers of
 * their own. It runs while a punishment group holds any of them; while no group holds it, it records nothing itself.
 */
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Feeds {
    Class<? extends Check>[] value();
}
