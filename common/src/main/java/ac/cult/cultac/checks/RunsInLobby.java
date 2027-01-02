package ac.cult.cultac.checks;

import ac.cult.cultac.network.LobbyMode;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The check flags and withholds packets where a server's companion turned CultAC's checks off too: its evidence needs
 * none of the model that {@link LobbyMode} may stop, unless {@link #readsModel}. Any other check records nothing there.
 */
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RunsInLobby {
    /** The check reads the model, so it stops in a lobby and runs where only the server's checks are off. */
    boolean readsModel() default false;
}
