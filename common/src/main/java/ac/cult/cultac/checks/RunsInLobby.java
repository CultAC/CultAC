package ac.cult.cultac.checks;

import ac.cult.cultac.network.LobbyMode;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The check flags and withholds packets where a server's companion turned CultAC's checks off too: its evidence needs
 * none of the model that {@link LobbyMode} may stop. Any other check records nothing there.
 */
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RunsInLobby {}
