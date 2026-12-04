package pe.edu.upc.predictivemaintain.subscription.support;

import pe.edu.upc.predictivemaintain.subscription.application.commandservices.CapacityReservationCommandService;
import pe.edu.upc.predictivemaintain.subscription.domain.model.commands.ReleaseCapacityCommand;
import pe.edu.upc.predictivemaintain.subscription.domain.model.commands.ReserveCapacityCommand;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Remembers which capacity slots were reserved and released. */
public class RecordingCapacityReservationCommandService implements CapacityReservationCommandService {

    public final List<ReserveCapacityCommand> reservations = new ArrayList<>();
    public final List<ReleaseCapacityCommand> releases = new ArrayList<>();

    @Override
    public UUID handle(ReserveCapacityCommand command) {
        reservations.add(command);
        return UUID.randomUUID();
    }

    @Override
    public void handle(ReleaseCapacityCommand command) {
        releases.add(command);
    }
}
