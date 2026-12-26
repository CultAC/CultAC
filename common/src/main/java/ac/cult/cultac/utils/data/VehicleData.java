package ac.cult.cultac.utils.data;

public class VehicleData {
    public boolean wasVehicleSwitch = false;
    public SprintingState camelSprintingState = SprintingState.STOPPED;
    /** The client's clock at the end of its last tick. */
    public long tickClock = Long.MIN_VALUE;
}
