package com.railflow.train.service;

import com.railflow.train.domain.*;
import com.railflow.train.dto.TrainDtos.*;

final class Mappers {
    private Mappers() {
    }

    static StationDto station(Station s) {
        return new StationDto(s.getId(), s.getCode(), s.getName(), s.getCity());
    }

    static TrainDto train(Train t) {
        return new TrainDto(t.getId(), t.getNumber(), t.getName(), t.getTrainType(), t.getDepartureTime(),
                t.isActive(),
                t.getCoaches().stream().map(c -> new CoachInfo(c.getCoachCode(), c.getCoachType(), c.getSeatCount())).toList(),
                t.getStops().stream().map(s -> new StopDto(s.getStopSequence(), station(s.getStation()),
                        s.getArrivalOffsetMin(), s.getDepartureOffsetMin(), s.getDistanceKm())).toList());
    }

    static RunDto run(TrainRun r) {
        return new RunDto(r.getId(), r.getTrain().getNumber(), r.getTrain().getName(), r.getRunDate(), r.getStatus(),
                r.getDelayMinutes());
    }
}
